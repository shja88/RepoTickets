package com.just4apps.tickets.data

import com.just4apps.tickets.R
import com.just4apps.tickets.model.Paths
import com.just4apps.tickets.model.UserError

class Connection(val repo: Repo, val login: String, val created: Boolean)

/** Checks the token and the repository, and creates the repository if it's missing */
object RepoConnector {
    private const val MARKER_CONTENT = "{\n    \"app\": \"git-tickets\",\n    \"version\": 1\n}\n"
    private val url = Regex(
        "(?:(?:https?://)?(?:www\\.)?github\\.com/|(?:ssh://)?git@github\\.com[:/])([A-Za-z0-9_-]+)/([A-Za-z0-9._-]+?)(?:\\.git)?/?",
        RegexOption.IGNORE_CASE,
    )

    /** Returns the owner and the name, or null if it's not the address of a github.com repository */
    fun parseUrl(text: String): Pair<String, String>? {
        val (owner, name) = url.matchEntire(text.trim())?.destructured ?: return null
        return if (name == "." || name == "..") null else owner to name
    }

    suspend fun connect(api: GitHubApi, address: String): Connection {
        val (owner, name) = parseUrl(address) ?: throw UserError(R.string.error_url)
        val login = api.login()
        val existing = api.repo(owner, name)
        val repo = existing ?: create(api, owner, name, login)
        if (repo.archived) throw UserError(R.string.error_repo_archived)
        if (!repo.canWrite) throw UserError(R.string.error_repo_read_only)
        if (!isOurs(api, repo)) {
            try {
                api.createFirstFile(repo, Paths.MARKER, MARKER_CONTENT, "Set up Repo Tickets")
            } catch (e: ApiException) {
                // another user may have set it up at the same moment
                if (e.code !in setOf(409, 422) || !isOurs(api, repo)) throw e
            }
        }
        return Connection(repo, login, created = existing == null)
    }

    /** Returns false for an empty repository, and refuses one with other content */
    private suspend fun isOurs(api: GitHubApi, repo: Repo): Boolean {
        val head = api.head(repo) ?: return false
        val files = api.files(repo, head)
        if (files.isEmpty()) return false
        if (Paths.MARKER !in files) throw UserError(R.string.error_repo_not_ours)
        return true
    }

    private suspend fun create(api: GitHubApi, owner: String, name: String, login: String): Repo {
        val organization = if (owner.equals(login, ignoreCase = true)) null else when (api.isOrganization(owner)) {
            true -> owner
            false -> throw UserError(R.string.error_repo_other_user, "$owner/$name", owner)
            null -> throw UserError(R.string.error_owner_missing, owner)
        }
        return try {
            api.createRepo(organization, name)
        } catch (e: ApiException) {
            when {
                e.rateLimited -> throw e
                // GitHub reports a repository the token can't access as missing
                e.code == 422 -> throw UserError(R.string.error_repo_no_access, "$owner/$name")
                e.code == 403 || e.code == 404 -> throw UserError(R.string.error_repo_create, "$owner/$name")
                else -> throw e
            }
        }
    }
}
