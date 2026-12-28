package com.just4apps.tickets.data

import com.just4apps.tickets.R
import com.just4apps.tickets.model.UserError

/** Finds and creates repositories. Doesn't look at what is in them. */
object RepoConnector {
    private val url = Regex(
        "(?:(?:https?://)?(?:www\\.)?github\\.com/|(?:ssh://)?git@github\\.com[:/])([A-Za-z0-9_-]+)/([A-Za-z0-9._-]+?)(?:\\.git)?/?",
        RegexOption.IGNORE_CASE,
    )
    private val repoName = Regex("[A-Za-z0-9._-]{1,100}")

    /** Returns the owner and the name, or null if it's not the address of a github.com repository */
    fun parseUrl(text: String): Pair<String, String>? {
        val (owner, name) = url.matchEntire(text.trim())?.destructured ?: return null
        return if (name == "." || name == "..") null else owner to name
    }

    fun toUrl(repo: Repo) = "https://github.com/${repo.fullName}"

    /** GitHub cuts off ".git" */
    fun isRepoName(text: String) = repoName.matches(text) && text != "." && text != ".." && !text.endsWith(".git", ignoreCase = true)

    /** Whether the [owner] is an organization. Throws if the user can't create repositories there. */
    suspend fun isOrganization(api: GitHubApi, owner: String, name: String, login: String): Boolean {
        if (owner.equals(login, ignoreCase = true)) return false
        return when (api.isOrganization(owner)) {
            true -> true
            false -> throw UserError(R.string.error_repo_other_user, "$owner/$name", owner)
            null -> throw UserError(R.string.error_owner_missing, owner)
        }
    }

    /** Never creates a private repository if a public one is refused */
    suspend fun create(api: GitHubApi, owner: String, name: String, isOrganization: Boolean, isPublic: Boolean, description: String): Repo = try {
        api.createRepo(owner.takeIf { isOrganization }, name, isPublic, description)
    } catch (e: ApiException) {
        val fullName = "$owner/$name"
        when {
            e.rateLimited -> throw e
            isPublic && e.code in setOf(403, 404, 422) -> throw UserError(R.string.error_repo_create_public, fullName, e.reason)
            // GitHub reports a repository the token can't access as missing
            e.code == 422 -> throw UserError(R.string.error_repo_no_access, fullName)
            e.code == 403 || e.code == 404 -> throw UserError(R.string.error_repo_create, fullName)
            else -> throw e
        }
    }
}
