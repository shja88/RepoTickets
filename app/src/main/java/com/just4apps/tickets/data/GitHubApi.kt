package com.just4apps.tickets.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import com.just4apps.tickets.model.asText
import com.just4apps.tickets.model.field
import com.just4apps.tickets.model.text

class ApiException(val code: Int, message: String, val rateLimited: Boolean = false) : Exception("GitHub $code: $message") {
    val reason = message
}

data class Repo(val owner: String, val name: String, val branch: String, val canWrite: Boolean, val archived: Boolean)

data class CommitInfo(
    val sha: String,
    val parent: String?,
    /** GitHub user name, or null if GitHub can't match the commit to a user */
    val login: String?,
    val authorName: String,
    val date: String,
    val message: String,
)

/** The parts of the GitHub REST API the app needs */
class GitHubApi(private val token: String, baseUrl: String = DEFAULT_URL) {
    private val base: HttpUrl = baseUrl.toHttpUrl()

    suspend fun login(): String = get("user").text("login")

    suspend fun repo(owner: String, name: String): Repo? = orNull(404) { get("repos/$owner/$name").toRepo() }

    suspend fun isOrganization(owner: String): Boolean? =
        orNull(404) { get("users/$owner").text("type") == "Organization" }

    /** Creates a private repository without any commits. [organization] is null for the user's own account. */
    suspend fun createRepo(organization: String?, name: String): Repo {
        val body = buildJsonObject {
            put("name", name)
            put("private", true)
            put("description", "Tickets managed by the Repo Tickets app")
        }
        return send("POST", if (organization == null) "user/repos" else "orgs/$organization/repos", body).toRepo()
    }

    /** The newest commit of the branch, or null if the repository has none */
    suspend fun head(repo: Repo): String? =
        orNull(404, 409) { (get("${repo.path}/git/ref/heads/${repo.branch}").field("object") as JsonObject).text("sha") }

    /** The only way to write to a repository without commits */
    suspend fun createFirstFile(repo: Repo, path: String, content: String, message: String) {
        send("PUT", "${repo.path}/contents/$path", buildJsonObject {
            put("message", message)
            put("content", Base64.getEncoder().encodeToString(content.toByteArray()))
        })
    }

    /** All files of a commit, as path to blob ID */
    suspend fun files(repo: Repo, commit: String): Map<String, String> {
        val tree = get("${repo.path}/git/trees/$commit", "recursive" to "1")
        if (tree.flag("truncated")) throw ApiException(200, "The repository has too many files")
        return tree.list("tree").filter { it.text("type") == "blob" }.associate { it.text("path") to it.text("sha") }
    }

    suspend fun blob(repo: Repo, sha: String): String =
        String(Base64.getMimeDecoder().decode(get("${repo.path}/git/blobs/$sha").text("content")))

    /** The contents of all files of a commit by blob ID, in one download */
    suspend fun allBlobs(repo: Repo, commit: String): Map<String, String> =
        execute("GET", url("${repo.path}/zipball/$commit"), null) { response ->
            buildMap {
                ZipInputStream(response.body.byteStream()).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        if (entry.isDirectory) continue
                        val bytes = zip.readBytes()
                        put(blobSha(bytes), String(bytes))
                    }
                }
            }
        }

    /** Creates a commit without publishing it. A null content deletes the file. */
    suspend fun commit(repo: Repo, parent: String, changes: Map<String, String?>, message: String): String {
        val parentTree = (get("${repo.path}/git/commits/$parent").field("tree") as JsonObject).text("sha")
        val tree = send("POST", "${repo.path}/git/trees", buildJsonObject {
            put("base_tree", parentTree)
            put("tree", buildJsonArray {
                for ((path, content) in changes) add(buildJsonObject {
                    put("path", path)
                    put("mode", "100644")
                    put("type", "blob")
                    if (content == null) put("sha", JsonNull) else put("content", content)
                })
            })
        }).text("sha")
        return send("POST", "${repo.path}/git/commits", buildJsonObject {
            put("message", message)
            put("tree", tree)
            put("parents", buildJsonArray { add(JsonPrimitive(parent)) })
        }).text("sha")
    }

    /** Publishes a commit. GitHub refuses if the branch moved since the parent of the commit. */
    suspend fun moveBranch(repo: Repo, commit: String) {
        send("PATCH", "${repo.path}/git/refs/heads/${repo.branch}", buildJsonObject {
            put("sha", commit)
            put("force", false)
        })
    }

    suspend fun contains(repo: Repo, commit: String, head: String): Boolean =
        get("${repo.path}/compare/$commit...$head").text("status") in setOf("ahead", "identical")

    /** The commits after [from], oldest first, or null if [from] is not in the history */
    suspend fun commitsSince(repo: Repo, from: String, head: String): List<CommitInfo>? {
        val comparison = orNull(404) { get("${repo.path}/compare/$from...$head", "per_page" to "100") } ?: return null
        if (comparison.text("status") !in setOf("ahead", "identical")) return null
        return comparison.list("commits").map { it.toCommit() }
    }

    /** The commits that changed a file, newest first */
    suspend fun history(repo: Repo, path: String, page: Int): List<CommitInfo> =
        getList("${repo.path}/commits", "sha" to repo.branch, "path" to path, "per_page" to "$PAGE", "page" to "$page")
            .map { it.toCommit() }

    suspend fun collaborators(repo: Repo): List<String> = buildList {
        var page = 1
        do {
            val users = getList("${repo.path}/collaborators", "per_page" to "$PAGE", "page" to "${page++}")
            addAll(users.map { it.text("login") })
        } while (users.size == PAGE)
    }.sortedBy { it.lowercase() }

    private val Repo.path get() = "repos/$owner/$name"

    private fun JsonObject.toRepo() = Repo(
        owner = (field("owner") as JsonObject).text("login"),
        name = text("name"),
        branch = text("default_branch").ifEmpty { "main" },
        canWrite = (field("permissions") as? JsonObject)?.flag("push") ?: true,
        archived = flag("archived"),
    )

    private fun JsonObject.toCommit(): CommitInfo {
        val commit = field("commit") as JsonObject
        val author = commit.field("author") as? JsonObject
        return CommitInfo(
            sha = text("sha"),
            parent = list("parents").firstOrNull()?.text("sha"),
            login = (field("author") as? JsonObject)?.text("login")?.ifEmpty { null },
            authorName = author?.text("name").orEmpty(),
            date = author?.text("date").orEmpty(),
            message = commit.text("message"),
        )
    }

    private fun JsonObject.flag(name: String) = (field(name) as? JsonPrimitive)?.booleanOrNull == true
    private fun JsonElement.objects() = (this as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
    private fun JsonObject.list(name: String) = field(name).objects()

    private suspend fun <T> orNull(vararg codes: Int, block: suspend () -> T): T? = try {
        block()
    } catch (e: ApiException) {
        if (e.code in codes) null else throw e
    }

    private fun url(path: String, vararg query: Pair<String, String>): HttpUrl =
        base.newBuilder().addPathSegments(path).apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }.build()

    private suspend fun get(path: String, vararg query: Pair<String, String>) =
        execute("GET", url(path, *query), null) { Json.parseToJsonElement(it.body.string()) as JsonObject }

    private suspend fun getList(path: String, vararg query: Pair<String, String>) =
        execute("GET", url(path, *query), null) { Json.parseToJsonElement(it.body.string()).objects() }

    private suspend fun send(method: String, path: String, body: JsonObject) =
        execute(method, url(path), body) { Json.parseToJsonElement(it.body.string()) as JsonObject }

    private suspend fun <T> execute(method: String, url: HttpUrl, body: JsonObject?, read: (Response) -> T): T =
        withContext(Dispatchers.IO) {
            // the token is not sent on when GitHub redirects a download to another host, OkHttp takes care of that
            val request = Request.Builder().url(url)
                .method(method, body?.toString()?.toRequestBody("application/json".toMediaType()))
                .header("Authorization", "Bearer $token")
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", "RepoTickets")
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw response.toException()
                try {
                    read(response)
                } catch (e: IllegalArgumentException) {
                    // not JSON, such as the sign-in page of a public Wi-Fi network
                    throw IOException("Unexpected response", e)
                }
            }
        }

    private fun Response.toException(): ApiException {
        val text = body.string()
        val message = runCatching { (Json.parseToJsonElement(text) as JsonObject).describeError() }.getOrNull()
        val limited = code == 429 || code == 403 &&
            (header("x-ratelimit-remaining") == "0" || header("retry-after") != null || message?.contains("rate limit", true) == true)
        return ApiException(code, message?.ifEmpty { null } ?: "HTTP $code", limited)
    }

    private fun JsonObject.describeError(): String {
        val details = field("errors").objects().map { it.text("message") }.filter { it.isNotEmpty() }
        return (listOf(field("message").asText()) + details).joinToString(": ")
    }

    companion object {
        const val DEFAULT_URL = "https://api.github.com/"
        const val PAGE = 100

        private val client = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()

        /** The ID Git gives to a file with this content */
        fun blobSha(content: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-1")
            digest.update("blob ${content.size}\u0000".toByteArray())
            return digest.digest(content).joinToString("") { "%02x".format(it) }
        }
    }
}
