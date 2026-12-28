package com.just4apps.tickets.repo

import com.just4apps.tickets.R
import com.just4apps.tickets.data.ApiException
import com.just4apps.tickets.data.Author
import com.just4apps.tickets.data.GitClient
import com.just4apps.tickets.data.GitHubApi
import com.just4apps.tickets.data.GitObject
import com.just4apps.tickets.data.Repo
import com.just4apps.tickets.data.RepoConnector
import com.just4apps.tickets.model.UserError
import kotlinx.coroutines.delay
import java.time.Instant

/** What is at the address that the user entered */
sealed interface Found

/** The settings repository, and the tickets repository that it names */
class Connection(val user: Author, val settings: Repo, val tickets: Repo) : Found

/** The settings repository is missing or empty, so the user has to decide how to set it up. [existing] is null if it's missing. */
class NeedsSetup(val user: Author, val owner: String, val name: String, val isOrganization: Boolean, val existing: Repo?) : Found {
    val suggestedTicketsName get() = "$name-tickets"
}

/** Connects to the two repositories, and creates them. See "Connecting" and "Creating the repositories" in DESIGN.md. */
class Connector(private val api: GitHubApi, private val git: GitClient) {

    /** Looks at the settings repository without changing anything */
    suspend fun find(address: String): Found {
        val (owner, name) = RepoConnector.parseUrl(address) ?: throw UserError(R.string.error_url)
        return find(owner, name, api.user())
    }

    private suspend fun find(owner: String, name: String, user: Author): Found {
        val settings = api.repo(owner, name)
            ?: return NeedsSetup(user, owner, name, RepoConnector.isOrganization(api, owner, name, user.login), null)
        if (settings.archived) throw UserError(R.string.error_repo_archived, settings.fullName)
        val files = topFiles(settings)
        when (kindOf(settings, files)) {
            RepoKind.SETTINGS -> {}
            RepoKind.TICKETS -> throw UserError(R.string.error_is_tickets_repo)
            null -> {
                // the tickets repository gets the same owner, so the user must be able to create it there
                val isOrganization = !settings.owner.equals(user.login, ignoreCase = true)
                if (!settings.canWrite || isOrganization && api.isOrganization(settings.owner) != true) {
                    throw UserError(R.string.error_repo_empty, settings.fullName)
                }
                return NeedsSetup(user, settings.owner, settings.name, isOrganization, settings)
            }
        }
        val address = files[RepoPaths.TICKETS_REPOSITORY]?.let { api.blob(settings, it) }.orEmpty()
        val (ticketsOwner, ticketsName) = RepoConnector.parseUrl(address) ?: throw UserError(R.string.error_repo_not_ours)
        val tickets = api.repo(ticketsOwner, ticketsName) ?: throw UserError(R.string.error_tickets_no_access, "$ticketsOwner/$ticketsName")
        if (tickets.isPublic) throw UserError(R.string.error_tickets_are_public, tickets.fullName)
        if (tickets.archived) throw UserError(R.string.error_repo_archived, tickets.fullName)
        if (!tickets.canWrite) throw UserError(R.string.error_tickets_no_access, tickets.fullName)
        if (kindOf(tickets, topFiles(tickets)) != RepoKind.TICKETS) throw UserError(R.string.error_tickets_not_ours, tickets.fullName)
        return Connection(user, settings, tickets)
    }

    /**
     * Trying again after a failure goes on where the last attempt stopped. GitHub reports a repository without access as
     * missing. So the settings repository is created first, which fails if it exists, and nothing else was created then. Its
     * files are written last.
     */
    suspend fun create(setup: NeedsSetup, ticketsName: String, isPublic: Boolean): Connection {
        if (!RepoConnector.isRepoName(ticketsName)) throw UserError(R.string.error_repo_name)
        if (ticketsName.equals(setup.name, ignoreCase = true)) throw UserError(R.string.error_same_name)
        // an earlier attempt may have created it
        val existing = setup.existing ?: api.repo(setup.owner, setup.name)?.also {
            if (it.isPublic != isPublic) throw UserError(if (it.isPublic) R.string.error_settings_public else R.string.error_settings_private, it.fullName)
        }
        // or another admin finished it in the meantime
        if (existing != null) (find(setup.owner, setup.name, setup.user) as? Connection)?.let { return it }
        val settings = existing
            ?: RepoConnector.create(api, setup.owner, setup.name, setup.isOrganization, isPublic, "Settings of the Repo Tickets app")
        val tickets = ticketsRepo(setup, ticketsName)
        setUp(tickets, setup.user, mapOf(RepoPaths.MARKER to RepoPaths.marker(RepoKind.TICKETS)))
        setUp(
            settings, setup.user,
            mapOf(RepoPaths.MARKER to RepoPaths.marker(RepoKind.SETTINGS), RepoPaths.TICKETS_REPOSITORY to RepoConnector.toUrl(tickets) + "\n"),
        )
        // somebody else may have set it up at the same moment with another tickets repository, and then that one counts
        for (attempt in 1..ATTEMPTS) {
            (find(setup.owner, setup.name, setup.user) as? Connection)?.let { return it }
            // GitHub may need a moment until it shows what is new
            delay(300L * attempt)
        }
        throw UserError(R.string.error_offline)
    }

    private suspend fun ticketsRepo(setup: NeedsSetup, name: String): Repo {
        val existing = api.repo(setup.owner, name)
            ?: return RepoConnector.create(api, setup.owner, name, setup.isOrganization, isPublic = false, "Tickets managed by the Repo Tickets app")
        if (existing.archived) throw UserError(R.string.error_repo_archived, existing.fullName)
        if (!existing.canWrite) throw UserError(R.string.error_repo_read_only)
        if (existing.isPublic) throw UserError(R.string.error_tickets_public, existing.fullName)
        val files = topFiles(existing)
        val isFree = kindOf(existing, files).let { it == null || it == RepoKind.TICKETS && RepoPaths.PROJECTS !in files }
        if (!isFree) throw UserError(R.string.error_tickets_used, existing.fullName)
        return existing
    }

    // not with Git, which would download everything, and this may be a large repository of something else
    private suspend fun topFiles(repo: Repo): Map<String, String> =
        git.head(repo)?.let { api.topFolder(repo, it) }.orEmpty().associate { it.path to it.sha }

    /** What the repository is for, or null if it's still empty. Throws if it has other content. */
    private suspend fun kindOf(repo: Repo, files: Map<String, String>): RepoKind? {
        files[RepoPaths.MARKER]?.let { return RepoPaths.kindOfMarker(api.blob(repo, it)) }
        // an earlier version of the app wrote this file first, and may have been interrupted
        if (files.isNotEmpty() && files != mapOf(RepoPaths.GIT_ATTRIBUTES to GitObject.blob(RepoPaths.GIT_ATTRIBUTES_CONTENT).sha)) {
            throw UserError(R.string.error_repo_not_ours)
        }
        return null
    }

    /** Writes the files in one commit, if the repository is still empty */
    private suspend fun setUp(repo: Repo, user: Author, files: Map<String, String>) {
        val blobs = (files + (RepoPaths.GIT_ATTRIBUTES to RepoPaths.GIT_ATTRIBUTES_CONTENT)).mapValues { GitObject.blob(it.value) }
        for (attempt in 1..ATTEMPTS) {
            val head = git.head(repo)
            if (kindOf(repo, topFiles(repo)) != null) return
            val tree = GitTree.EMPTY.with(blobs.mapValues { it.value.sha })
            val commit = GitObject.commit(tree.sha, head, user, Instant.now().epochSecond, "Set up Repo Tickets")
            try {
                return git.push(repo, head, commit, tree.changedSince(null) + blobs.values)
            } catch (e: ApiException) {
                // another user may be setting it up at the same moment, so look again at what is there
                if (e.code !in setOf(409, 422) || attempt == ATTEMPTS) throw e
                delay(300L * attempt)
            }
        }
    }

    private companion object {
        const val ATTEMPTS = 5
    }
}
