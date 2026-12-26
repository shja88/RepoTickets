package com.just4apps.tickets

import com.just4apps.tickets.data.GitHubApi
import com.just4apps.tickets.model.asText
import com.just4apps.tickets.model.field
import com.just4apps.tickets.model.text
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okio.Buffer
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A GitHub server in memory, with the parts the app uses. The token of each user is "token-" and the user name. */
class FakeGitHub : Dispatcher() {
    class Commit(val sha: String, val parent: String?, val tree: String, val author: String, val message: String, val date: String)

    private val server = MockWebServer()
    val users = mutableListOf("alice", "bob")
    val repos = mutableSetOf<String>()
    val privateRepos = mutableSetOf<String>()
    val hiddenRepos = mutableSetOf<String>()
    var head: String? = null
    val commits = mutableMapOf<String, Commit>()
    private val trees = mutableMapOf<String, Map<String, String>>()
    private val blobs = mutableMapOf<String, String>()
    private var counter = 0

    /** Runs before the branch is moved, for example to let somebody else save first */
    var beforeMove: (() -> Unit)? = null

    /** Moves the branch but loses the answer */
    var loseNextAnswer = false

    /** Moves the branch, and then the connection is gone until [offline] is reset */
    var goOfflineAfterMove = false
    @Volatile var offline = false
    val requests = mutableListOf<String>()

    fun start(): String {
        server.dispatcher = this
        server.start()
        return server.url("/").toString()
    }

    fun stop() = server.close()

    val files: Map<String, String>
        @Synchronized get() = head?.let { trees.getValue(commits.getValue(it).tree) }.orEmpty().mapValues { blobs.getValue(it.value) }

    /** Commits directly, as somebody using Git without the app would */
    @Synchronized
    fun push(author: String, message: String, changes: Map<String, String?>) {
        val tree = addTree(head?.let { commits.getValue(it).tree }, changes)
        head = addCommit(author, message, tree, head)
    }

    private fun addTree(base: String?, changes: Map<String, String?>): String {
        val files = base?.let { trees.getValue(it) }.orEmpty().toMutableMap()
        for ((path, content) in changes) {
            if (content == null) files -= path
            else files[path] = GitHubApi.blobSha(content.toByteArray()).also { blobs[it] = content }
        }
        return "tree${counter++}".also { trees[it] = files }
    }

    private fun addCommit(author: String, message: String, tree: String, parent: String?): String {
        val sha = "commit${counter++}"
        commits[sha] = Commit(sha, parent, tree, author, message, Instant.now().toString())
        return sha
    }

    private fun history(from: String?) = generateSequence(from?.let(commits::get)) { it.parent?.let(commits::get) }

    override fun dispatch(request: RecordedRequest): MockResponse {
        val method = request.method
        val path = request.url.encodedPath.removePrefix("/")
        if (method == "PATCH") beforeMove?.let { beforeMove = null; it() }
        return synchronized(this) {
            if (offline) return@synchronized noConnection()
            requests += "$method $path"
            val user = request.headers["Authorization"]?.removePrefix("Bearer token-")
            if (user == null || user !in users) return@synchronized error(401, "Bad credentials")
            val body = request.body?.utf8()?.takeIf { it.isNotEmpty() }?.let { Json.parseToJsonElement(it) as JsonObject }
            answer(method, path, request, user, body)
        }
    }

    private fun answer(method: String, path: String, request: RecordedRequest, user: String, body: JsonObject?): MockResponse {
        if (path == "user") return json(buildJsonObject { put("login", user) })
        if (method == "POST" && path == "user/repos") {
            val name = "$user/${body!!.text("name")}"
            if (name in repos || name in hiddenRepos) return error(422, "Repository creation failed.")
            repos += name
            if (body.text("private") == "true") privateRepos += name
            return json(repo(name), 201)
        }
        if (path.startsWith("users/")) {
            return if (path.substringAfter('/') in users) json(buildJsonObject { put("type", "User") }) else error(404, "Not Found")
        }
        val parts = path.split("/", limit = 4)
        val name = parts.drop(1).take(2).joinToString("/")
        if (parts[0] != "repos" || name !in repos) return error(404, "Not Found")
        val rest = parts.getOrElse(3) { "" }
        val id = rest.substringAfterLast('/')
        return when {
            rest == "" -> json(repo(name))
            rest == "collaborators" -> json(JsonArray(users.map { buildJsonObject { put("login", it) } }))
            method == "PUT" && rest.startsWith("contents/") -> {
                val file = rest.removePrefix("contents/")
                if (file in files) return error(422, "\"sha\" wasn't supplied.")
                push(user, body!!.text("message"), mapOf(file to String(Base64.getDecoder().decode(body.text("content")))))
                json(JsonObject(emptyMap()), 201)
            }
            head == null -> error(409, "Git Repository is empty.")
            rest == "git/ref/heads/main" -> json(buildJsonObject { put("object", buildJsonObject { put("sha", head) }) })
            rest.startsWith("git/commits/") -> json(buildJsonObject { put("tree", buildJsonObject { put("sha", commits.getValue(id).tree) }) })
            rest.startsWith("git/trees/") -> json(buildJsonObject {
                put("truncated", false)
                put("tree", JsonArray(trees.getValue(commits.getValue(id).tree).map { (file, sha) ->
                    buildJsonObject { put("path", file); put("type", "blob"); put("sha", sha) }
                }))
            })
            rest.startsWith("git/blobs/") -> json(buildJsonObject { put("content", Base64.getMimeEncoder().encodeToString(blobs.getValue(id).toByteArray())) })
            rest.startsWith("zipball/") -> MockResponse.Builder().body(Buffer().write(zip(id))).build()
            rest == "git/trees" -> {
                val changes = (body!!.field("tree") as JsonArray).associate {
                    it as JsonObject
                    it.text("path") to if ("sha" in it && it["sha"] == JsonNull) null else it.text("content")
                }
                json(buildJsonObject { put("sha", addTree(body.text("base_tree"), changes)) }, 201)
            }
            rest == "git/commits" -> {
                val parent = (body!!.field("parents") as JsonArray).first().asText()
                json(buildJsonObject { put("sha", addCommit(user, body.text("message"), body.text("tree"), parent)) }, 201)
            }
            rest == "git/refs/heads/main" -> {
                val commit = body!!.text("sha")
                if (history(commit).none { it.sha == head }) return error(422, "Update is not a fast forward")
                head = commit
                if (goOfflineAfterMove) {
                    goOfflineAfterMove = false
                    offline = true
                    return noConnection()
                }
                if (loseNextAnswer) {
                    loseNextAnswer = false
                    return MockResponse(code = 502)
                }
                json(JsonObject(emptyMap()))
            }
            rest.startsWith("compare/") -> {
                val (from, to) = id.split("...")
                val newer = history(to).takeWhile { it.sha != from }.toList()
                val known = history(to).any { it.sha == from }
                json(buildJsonObject {
                    put("status", if (!known) "diverged" else if (newer.isEmpty()) "identical" else "ahead")
                    put("commits", JsonArray(newer.reversed().map(::describe)))
                })
            }
            rest == "commits" -> {
                val file = request.url.queryParameter("path")
                fun version(commit: Commit?) = commit?.let { trees.getValue(it.tree)[file] }
                json(JsonArray(history(head).filter { version(it) != version(it.parent?.let(commits::get)) }.map(::describe).toList()))
            }
            else -> error(404, "Not Found")
        }
    }

    private fun describe(commit: Commit) = buildJsonObject {
        put("sha", commit.sha)
        put("author", buildJsonObject { put("login", commit.author) })
        put("parents", JsonArray(listOfNotNull(commit.parent).map { buildJsonObject { put("sha", it) } }))
        put("commit", buildJsonObject {
            put("message", commit.message)
            put("author", buildJsonObject { put("name", commit.author); put("date", commit.date) })
        })
    }

    private fun repo(name: String) = buildJsonObject {
        put("name", name.substringAfter('/'))
        put("owner", buildJsonObject { put("login", name.substringBefore('/')) })
        put("default_branch", "main")
        put("permissions", buildJsonObject { put("push", true) })
    }

    private fun zip(commit: String): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            trees.getValue(commits.getValue(commit).tree).forEach { (path, sha) ->
                zip.putNextEntry(ZipEntry("repo-$commit/$path"))
                zip.write(blobs.getValue(sha).toByteArray())
            }
        }
    }.toByteArray()

    private fun noConnection() = MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build()
    private fun json(body: JsonElement, code: Int = 200) = MockResponse(code = code, body = body.toString())
    private fun error(code: Int, message: String) = json(buildJsonObject { put("message", JsonPrimitive(message)) }, code)
}
