package com.just4apps.tickets.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.util.Base64
import com.just4apps.tickets.model.field
import com.just4apps.tickets.model.text

/** [id] never changes, unlike the names. It's 0 if the user connected before the app stored it. */
data class Repo(
    val owner: String, val name: String, val branch: String, val canWrite: Boolean, val archived: Boolean, val isPublic: Boolean = false, val id: Long = 0,
) {
    val fullName get() = "$owner/$name"
}

/** A GitHub user as the author of commits. [id] is 0 if the user connected before the app stored it. */
data class Author(val login: String, val id: Long) {
    /** GitHub gives every user this address, and shows the commits as theirs. The real one would be visible to everybody. */
    val email get() = (if (id == 0L) login else "$id+$login") + "@users.noreply.github.com"
}

/** What the app needs from the GitHub REST API. The files are read and written with [GitClient]. */
class GitHubApi(token: String, baseUrl: String = DEFAULT_URL) {
    private val base: HttpUrl = baseUrl.toHttpUrl()

    private val requests = Requests("Bearer $token")

    suspend fun user(): Author = get("user").let { Author(it.text("login"), it.text("id").toLong()) }

    suspend fun repo(owner: String, name: String): Repo? = orNull(404) { get("repos/$owner/$name").toRepo() }

    suspend fun isOrganization(owner: String): Boolean? =
        orNull(404) { get("users/$owner").text("type") == "Organization" }

    /** Creates a repository without any commits. [organization] is null for the user's own account. */
    suspend fun createRepo(organization: String?, name: String, isPublic: Boolean, description: String): Repo {
        val body = buildJsonObject {
            put("name", name)
            put("private", !isPublic)
            put("description", description)
        }
        return send("POST", if (organization == null) "user/repos" else "orgs/$organization/repos", body).toRepo()
    }

    suspend fun blob(repo: Repo, sha: String): String =
        String(Base64.getMimeDecoder().decode(get("${repo.path}/git/blobs/$sha").text("content")))

    /** The entries of the top folder of a commit */
    suspend fun topFolder(repo: Repo, commit: String): List<TreeEntry> =
        get("${repo.path}/git/trees/$commit").list("tree").map { TreeEntry(it.text("path"), it.text("mode").trimStart('0'), it.text("sha")) }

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
        isPublic = field("private") is JsonPrimitive && !flag("private"),
        id = text("id").toLongOrNull() ?: 0,
    )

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

    private suspend fun <T> execute(method: String, url: HttpUrl, body: JsonObject?, read: (Response) -> T): T = requests.execute(
        Request.Builder().url(url)
            .method(method, body?.toString()?.toRequestBody("application/json".toMediaType()))
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28"),
        read,
    )

    companion object {
        const val DEFAULT_URL = "https://api.github.com/"
        const val PAGE = 100
    }
}
