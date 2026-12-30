package com.just4apps.tickets

import com.just4apps.tickets.data.Author
import com.just4apps.tickets.data.GitClient
import com.just4apps.tickets.data.GitObject
import com.just4apps.tickets.data.GitPack
import com.just4apps.tickets.data.Packet
import com.just4apps.tickets.data.PacketWriter
import com.just4apps.tickets.data.TreeEntry
import com.just4apps.tickets.model.text
import com.just4apps.tickets.repo.GitTree
import com.just4apps.tickets.repo.RepoKind
import com.just4apps.tickets.repo.RepoPaths
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.Headers.Companion.headersOf
import okhttp3.Headers.Companion.toHeaders
import okio.Buffer
import java.time.Instant
import java.util.Base64

/** A GitHub server in memory, with the parts of its API and of the Git protocol that the app uses. The token of each user is "token-" and the user name. */
class FakeGitHub : Dispatcher() {
    class Commit(val sha: String, val parent: String?, val tree: String, val message: String)

    private val server = MockWebServer()
    val users = mutableListOf("alice", "bob")
    val organizations = mutableSetOf<String>()
    val repos = mutableSetOf<String>()
    val privateRepos = mutableSetOf<String>()
    val hiddenRepos = mutableSetOf<String>()

    /** Old names of repositories, with the new ones */
    val renamedRepos = mutableMapOf<String, String>()
    private val ids = mutableMapOf<String, Int>()

    /** The access of a user to a repository, if it's not [Access.WRITE] */
    val access = mutableMapOf<Pair<String, String>, Access>()
    var refusesPublicRepos = false

    enum class Access { NONE, READ, WRITE }

    /** One repository. It only exists for the app if it's in [repos]. */
    inner class Stored(val name: String) {
        @Volatile var head: String? = null

        /** What the app is told instead of [head], and how many times */
        var outdated: Pair<String?, Int>? = null

        /** A commit that the API doesn't know yet, and how many times */
        var unknown: Pair<String, Int>? = null

        val files: Map<String, String>
            get() = synchronized(this@FakeGitHub) { head?.let(::filesOf).orEmpty().mapValues { String(objects.getValue(it.value).content) } }

        /** Commits directly, as somebody using Git without the app would */
        fun push(author: String, message: String, changes: Map<String, String?>) = synchronized(this@FakeGitHub) {
            val changed = changes.mapValues { (_, text) -> text?.let { add(GitObject.blob(it)) } }
            val all = (head?.let(::filesOf).orEmpty() + changed).mapNotNull { (path, sha) -> sha?.let { TreeEntry(path, TreeEntry.FILE_MODE, it) } }
            val tree = GitTree.of(all)
            tree.changedSince(null).forEach(::add)
            head = add(GitObject.commit(tree.sha, head, Author(author, 1), Instant.now().epochSecond, message))
        }
    }

    private val stored = mutableMapOf<String, Stored>()

    @Synchronized
    fun stored(name: String) = stored.getOrPut(name) { Stored(name) }

    val settings = stored(SETTINGS)
    val tickets = stored(TICKETS)
    val commits = java.util.concurrent.ConcurrentHashMap<String, Commit>()
    private val objects = mutableMapOf<String, GitObject>()
    private val folders = mutableMapOf<String, Map<String, String>>()

    /** Runs before each request is answered, for example to let several of them wait */
    @Volatile var beforeAnswer: (() -> Unit)? = null

    /** Runs before the branch is moved, for example to let somebody else save first */
    var beforeMove: (() -> Unit)? = null

    /** How many times each repository still reports the old commit after the app pushed a new one */
    var lateAnswers = 0

    /** The same for the API, which doesn't know the new commit yet although Git already reports it */
    var lateApiAnswers = 0

    /** Moves the branch but loses the answer */
    var loseNextAnswer = false

    /** Moves the branch, and then the connection is gone until [offline] is reset */
    var goOfflineAfterMove = false
    @Volatile var offline = false

    /** If set, every request is refused because of the limit, with these headers */
    @Volatile var limit: Map<String, String>? = null

    /** How many objects were sent the last time somebody loaded something */
    @Volatile var sentObjects = 0
    val requests = mutableListOf<String>()

    fun start(): String {
        server.dispatcher = this
        server.start()
        return server.url("/").toString()
    }

    fun stop() = server.close()

    @Synchronized
    fun rename(old: String, new: String) {
        stored[new] = stored(old)
        ids[new] = idOf(old)
        for (names in listOf(repos, privateRepos)) if (names.remove(old)) names += new
        renamedRepos[old] = new
    }

    private fun idOf(repo: String) = ids.getOrPut(repo) { ids.size + 1 }

    /** The files of both repositories. The paths in the folder with the projects are never the same. */
    val files: Map<String, String> get() = settings.files + tickets.files

    /** Commits each file to the repository where it belongs */
    fun push(author: String, message: String, changes: Map<String, String?>) {
        for ((kind, some) in changes.entries.groupBy { RepoPaths.kindOf(it.key) }) {
            (if (kind == RepoKind.SETTINGS) settings else tickets).push(author, message, some.associate { it.key to it.value })
        }
    }

    /** Creates both repositories as the app does */
    fun setUp() {
        for ((repo, kind) in listOf(settings to RepoKind.SETTINGS, tickets to RepoKind.TICKETS)) {
            repos += repo.name
            privateRepos += repo.name
            repo.push("alice", "Set up", contentOf(kind))
        }
    }

    fun contentOf(kind: RepoKind) = mapOf(RepoPaths.MARKER to RepoPaths.marker(kind, SETTINGS.takeIf { kind == RepoKind.TICKETS }), RepoPaths.GIT_ATTRIBUTES to RepoPaths.GIT_ATTRIBUTES_CONTENT) +
        if (kind == RepoKind.SETTINGS) mapOf(RepoPaths.TICKETS_REPOSITORY to "https://github.com/$TICKETS\n") else emptyMap()

    private fun add(item: GitObject): String {
        objects[item.sha] = item
        if (item.type == GitObject.Type.COMMIT) {
            val lines = String(item.content).lines()
            val parent = lines.firstOrNull { it.startsWith("parent ") }?.removePrefix("parent ")
            commits[item.sha] = Commit(item.sha, parent, item.treeOfCommit(), lines.drop(lines.indexOf("") + 1).joinToString("\n").trim())
        }
        return item.sha
    }

    /** Paths and IDs of all files in a commit. Fails if somebody pushed an incomplete one. */
    private fun filesOf(commit: String): Map<String, String> = filesIn(commits.getValue(commit).tree)

    private fun filesIn(tree: String): Map<String, String> = folders.getOrPut(tree) {
        buildMap {
            for (entry in objects.getValue(tree).entries()) {
                if (entry.isFolder) filesIn(entry.sha).forEach { (path, sha) -> put("${entry.path}/$path", sha) }
                else put(entry.path, entry.sha.also(objects::getValue))
            }
        }
    }

    /** Everything a commit consists of, without its history */
    private fun partsOf(commit: Commit): Set<String> {
        fun folder(sha: String): List<String> = listOf(sha) + objects.getValue(sha).entries().flatMap { if (it.isFolder) folder(it.sha) else listOf(it.sha) }
        return setOf(commit.sha) + folder(commit.tree)
    }

    private fun history(from: String?) = generateSequence(from?.let(commits::get)) { it.parent?.let(commits::get) }

    override fun dispatch(request: RecordedRequest): MockResponse {
        val method = request.method
        val path = request.url.encodedPath.removePrefix("/")
        beforeAnswer?.invoke()
        if (path.endsWith("/git-receive-pack")) beforeMove?.let { beforeMove = null; it() }
        return synchronized(this) {
            if (offline) return@synchronized noConnection()
            requests += "$method $path"
            limit?.let { return@synchronized MockResponse(403, it.toHeaders(), "{\"message\": \"API rate limit exceeded\"}") }
            val authorization = request.headers["Authorization"].orEmpty()
            val token = if (".git/" in path) String(Base64.getDecoder().decode(authorization.removePrefix("Basic "))).removePrefix("x-access-token:")
            else authorization.removePrefix("Bearer ")
            val user = token.removePrefix("token-")
            if (user !in users) return@synchronized error(401, "Bad credentials")
            if (".git/" in path) return@synchronized git(user, path, request.body!!.toByteArray())
            val body = request.body?.utf8()?.takeIf { it.isNotEmpty() }?.let { Json.parseToJsonElement(it) as JsonObject }
            answer(method, path, request, user, body)
        }
    }

    private fun answer(method: String, path: String, request: RecordedRequest, user: String, body: JsonObject?): MockResponse {
        if (path == "user") return json(buildJsonObject { put("login", user); put("id", users.indexOf(user) + 1) })
        if (method == "POST" && (path == "user/repos" || path.startsWith("orgs/"))) {
            val owner = if (path == "user/repos") user else path.split('/')[1]
            val name = "$owner/${body!!.text("name")}"
            if (name in repos || name in hiddenRepos) return error(422, "Repository creation failed.")
            if (refusesPublicRepos && body.text("private") == "false") return error(422, "Visibility can't be public.")
            repos += name
            if (body.text("private") == "true") privateRepos += name
            return json(repo(user, name), 201)
        }
        if (path.startsWith("users/")) {
            if (path.substringAfter('/') in organizations) return json(buildJsonObject { put("type", "Organization") })
            return if (path.substringAfter('/') in users) json(buildJsonObject { put("type", "User") }) else error(404, "Not Found")
        }
        val parts = path.split("/", limit = 4)
        val name = parts.drop(1).take(2).joinToString("/")
        renamedRepos[name]?.let { return MockResponse(301, headersOf("Location", "/" + path.replaceFirst(name, it))) }
        if (parts[0] != "repos" || name !in repos || accessOf(user, name) == Access.NONE) return error(404, "Not Found")
        val rest = parts.getOrElse(3) { "" }
        val id = rest.substringAfterLast('/')
        val head = stored(name).head
        stored(name).unknown?.takeIf { (commit, _) -> rest == "git/trees/$commit" }?.let { (commit, left) ->
            stored(name).unknown = (commit to left - 1).takeIf { left > 1 }
            return error(404, "Not Found")
        }
        return when {
            rest == "" -> json(repo(user, name))
            rest == "collaborators" -> json(JsonArray(users.map { buildJsonObject { put("login", it) } }))
            head == null -> error(409, "Git Repository is empty.")
            rest.startsWith("git/trees/") -> json(buildJsonObject {
                put("tree", JsonArray(objects.getValue(commits.getValue(id).tree).entries().map {
                    buildJsonObject { put("path", it.path); put("mode", it.mode.padStart(6, '0')); put("sha", it.sha) }
                }))
            })
            rest.startsWith("git/blobs/") -> json(buildJsonObject { put("content", Base64.getMimeEncoder().encodeToString(objects.getValue(id).content)) })
            else -> error(404, "Not Found")
        }
    }

    private fun accessOf(user: String, repo: String) = access[user to repo] ?: Access.WRITE

    private fun repo(user: String, name: String) = buildJsonObject {
        put("id", idOf(name))
        put("name", name.substringAfter('/'))
        put("owner", buildJsonObject { put("login", name.substringBefore('/')) })
        put("default_branch", "main")
        put("permissions", buildJsonObject { put("push", accessOf(user, name) == Access.WRITE) })
        put("private", name in privateRepos)
    }

    // The Git protocol

    private fun git(user: String, path: String, body: ByteArray): MockResponse {
        fun refuse(code: Int, message: String) = MockResponse(code, headersOf("Content-Type", "text/plain"), message)
        val name = path.substringBefore(".git/")
        if (name !in repos || accessOf(user, name) == Access.NONE) return refuse(404, "Repository not found.")
        val repo = stored(name)
        if (path.endsWith("/git-receive-pack")) return if (accessOf(user, name) == Access.WRITE) receive(repo, body) else refuse(403, "Permission to $name.git denied to $user.")
        val lines = Packet.readAll(Buffer().write(body)).mapNotNull { it.text }
        requests[requests.lastIndex] = requests.last() + " " + lines.first().removePrefix("command=")
        val answer = PacketWriter()
        if (lines.first() == "command=ls-refs") {
            val late = repo.outdated
            repo.outdated = late?.let { (old, left) -> (old to left - 1).takeIf { left > 1 } }
            (if (late != null) late.first else repo.head)?.let { answer.text("$it $BRANCH") }
            return git(answer.end())
        }
        val want = commits[lines.first { it.startsWith("want ") }.removePrefix("want ")] ?: return git(answer.text("ERR upload-pack: not our ref"))
        val known = lines.firstOrNull { it.startsWith("have ") }?.let { commits[it.removePrefix("have ")] }
        // without folders and files, but with the history
        val onlyCommits = "filter tree:0" in lines
        val old = history(known?.sha).toList()
        val all = if (onlyCommits) history(want.sha).filter { it !in old }.map { it.sha }.toSet() else partsOf(want) - known?.let(::partsOf).orEmpty()
        val limit = lines.firstOrNull { it.startsWith("filter blob:limit=") }?.substringAfter('=')?.toInt() ?: Int.MAX_VALUE
        val parts = all.filter { objects.getValue(it).run { type != GitObject.Type.BLOB || content.size < limit } }
        sentObjects = parts.size
        val pack = GitPack.write(parts.map(objects::getValue))
        if ("deepen 1" in lines) answer.text("shallow-info").text("shallow ${want.sha}").delimiter()
        answer.text("packfile").data(byteArrayOf(2) + "Some progress".toByteArray())
        for (start in pack.indices step 60_000) answer.data(byteArrayOf(1) + pack.copyOfRange(start, minOf(start + 60_000, pack.size)))
        return git(answer.end())
    }

    private fun receive(repo: Stored, body: ByteArray): MockResponse {
        val source = Buffer().write(body)
        val (from, to, branch) = Packet.read(source).text!!.substringBefore('\u0000').split(' ')
        Packet.read(source)
        GitPack.read(source) { null }.values.forEach(::add)
        filesOf(to)
        val answer = PacketWriter().text("unpack ok")
        if (branch != BRANCH || from != (repo.head ?: GitClient.NO_COMMIT)) return git(answer.text("ng $branch failed to update ref").end())
        if (lateAnswers > 0) repo.outdated = repo.head to lateAnswers
        if (lateApiAnswers > 0) repo.unknown = to to lateApiAnswers
        repo.head = to
        if (goOfflineAfterMove) {
            goOfflineAfterMove = false
            offline = true
            return noConnection()
        }
        if (loseNextAnswer) {
            loseNextAnswer = false
            return MockResponse(code = 502)
        }
        return git(answer.text("ok $branch").end())
    }

    private fun git(answer: PacketWriter) = MockResponse.Builder().body(Buffer().write(answer.toByteArray())).build()

    private fun noConnection() = MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build()
    private fun json(body: JsonElement, code: Int = 200) = MockResponse(code = code, body = body.toString())
    private fun error(code: Int, message: String) = json(buildJsonObject { put("message", JsonPrimitive(message)) }, code)

    companion object {
        const val SETTINGS = "alice/work"
        const val TICKETS = "alice/work-tickets"
        private const val BRANCH = "refs/heads/main"
    }
}
