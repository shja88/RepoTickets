package com.just4apps.tickets.repo

import com.just4apps.tickets.R
import com.just4apps.tickets.data.ApiException
import com.just4apps.tickets.data.Author
import com.just4apps.tickets.data.GitClient
import com.just4apps.tickets.data.GitObject
import com.just4apps.tickets.data.Repo
import com.just4apps.tickets.model.UiText
import com.just4apps.tickets.model.UserError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** Everything in one of the two repositories as of one commit */
class Snapshot(val commit: String, val tree: GitTree, val contents: Map<String, HashedFile>) {
    val projects: Folder by lazy { Folder.of(RepoPaths.PROJECTS, tree.folders[RepoPaths.PROJECTS] ?: GitTree.EMPTY, contents) }
}

/** Both repositories together */
class Version(val settings: Snapshot, val tickets: Snapshot) {
    val projects: List<Project> by lazy { Project.all(settings.projects, tickets.projects) }

    operator fun get(kind: RepoKind) = when (kind) {
        RepoKind.SETTINGS -> settings
        RepoKind.TICKETS -> tickets
    }

    private fun find(path: String): String? = this[RepoPaths.kindOf(path)].tree.find(path)
    fun exists(path: String): Boolean = find(path) != null
    fun project(key: String): Project? = projects.firstOrNull { it.key == key }
    fun ticket(id: String): Ticket? = project(RepoPaths.projectOf(id))?.tickets?.get(id)

    /** The Git ID of a file's content. A missing file and one with an empty value mean the same, so they have the same ID. */
    fun blob(path: String): String = find(path) ?: EMPTY_BLOB
    fun file(path: String): HashedFile? = find(path)?.let(this[RepoPaths.kindOf(path)].contents::get)

    /** Throws if a file isn't as it was in [base] anymore, and also not what the user wants to save. See [Change.base]. */
    fun requireNoConflicts(values: Map<String, String>, base: Map<String, String>) {
        val conflicts = values.filterTo(mutableMapOf()) { (path, value) ->
            val now = blob(path)
            base[path]?.let { it != now } == true && blobOf(value) != now
        }.keys
        if (conflicts.isNotEmpty()) throw ConflictError(conflicts, this)
    }

    companion object {
        fun blobOf(value: String): String = GitObject.blobSha(HashedFile.encode(value).toByteArray())
        val EMPTY_BLOB = blobOf("")
    }
}

/** What to save in one commit, so all files have to be in the same repository */
class Change(
    /** Maps paths to values without the hash line */
    val values: Map<String, String>,
    val message: String,
    /**
     * [Version.blob] of the files as the user saw them. If one of them is different now, that's a conflict. A file that
     * isn't here is never one, so leave out only what was worked out from the newest version.
     */
    val base: Map<String, String> = emptyMap(),
)

/** Nothing was saved, because somebody else changed some of the same files first */
class ConflictError(val paths: Set<String>, val newest: Version) : UserError(R.string.save_conflict)

/** The connection was lost while saving, so it's not known whether it worked. Trying again is safe. */
class UnknownOutcomeError : UserError(R.string.save_unknown)

/** GitHub refused to change the settings repository, so nothing was saved */
class NotAdminError : UserError(R.string.error_not_admin)

/**
 * Reads and writes the two repositories, see "Saving" and "Loading" in DESIGN.md.
 *
 * Git only accepts a commit if nobody else changed the branch since the version it is based on. If somebody did, the
 * change is worked out and checked again on top of the newer version.
 */
class Repository(git: GitClient, settings: Repo, tickets: Repo, private val author: Author, private val saveLimit: Duration = 60.seconds) {
    private val mutex = Mutex()
    private val settings = Store(git, settings, RepoKind.SETTINGS)
    private val tickets = Store(git, tickets, RepoKind.TICKETS)
    private val state = MutableStateFlow<Version?>(null)
    val version: StateFlow<Version?> = state

    /**
     * Files with a wrong hash whose warning the user has seen, and the [Version.blob] they had then. The next save of the
     * same ticket or project gives them a right hash, unless they were changed again or are too large.
     */
    private val warned = ConcurrentHashMap<String, String>()

    /** The user has seen the warning for these files, as they are in [seen]. Comments keep it until their author changes them. */
    fun damageShown(paths: List<String>, seen: Version) {
        if (seen !== state.value) return // the screen shows the newer version in a moment
        for (path in paths) if ("/${RepoPaths.COMMENTS}/" !in path) warned[path] = seen.blob(path)
    }

    suspend fun refresh(): Version = mutex.withLock { newest() }

    /**
     * Saves what [prepare] returns for the newest version, as one commit: either all of it is saved or nothing.
     * [prepare] runs again when somebody else saved first. It throws to cancel.
     */
    suspend fun save(prepare: (Version) -> Change): Version {
        // from when GitHub may have published the commit until that's known
        var publishing = false
        val saved = withTimeoutOrNull(saveLimit) {
            mutex.withLock {
                repeat(MAX_ATTEMPTS) { attempt ->
                    if (attempt > 0) delay(Random.nextLong(200, 500L * (attempt + 1)))
                    val before = newest()
                    val change = prepare(before)
                    val texts = writes(change, before)
                    if (texts.isEmpty()) return@withLock before
                    val store = if (texts.keys.map(RepoPaths::kindOf).distinct().single() == RepoKind.SETTINGS) settings else tickets
                    val old = before[store.kind]
                    val blobs = texts.mapValues { GitObject.blob(it.value) }
                    val tree = old.tree.with(blobs.mapValues { it.value.sha })
                    val commit = GitObject.commit(tree.sha, old.commit, author, Instant.now().epochSecond, change.message)
                    publishing = true
                    if (store.publish(commit, tree.changedSince(old.tree) + blobs.values, old.commit, attempt)) {
                        // everything in it is known, so it doesn't have to be loaded
                        val contents = old.contents + texts.map { (path, text) -> blobs.getValue(path).sha to HashedFile.decode(text) }
                        store.show(Snapshot(commit.sha, tree, contents))
                        return@withLock show()
                    }
                    publishing = false
                }
                throw UserError(R.string.error_busy)
            }
        }
        return saved ?: throw if (publishing) UnknownOutcomeError() else UserError(R.string.error_offline)
    }

    /** The files that have to be written, with their hash lines */
    private fun writes(change: Change, newest: Version): Map<String, String> {
        newest.requireNoConflicts(change.values, change.base)
        val subjects = change.values.keys.map(RepoPaths::subjectOf).toSet()
        val texts = change.values.mapValues { HashedFile.encode(it.value) }
        fun tooLarge(text: String) = text.toByteArray().size > HashedFile.MAX_BYTES
        val problem = UiText(R.string.error_too_long)
        texts.filterValues(::tooLarge).keys.let { if (it.isNotEmpty()) throw InvalidError(it.associateWith { problem }, problem) }
        val corrections = warned
            .filter { (path, blob) -> RepoPaths.subjectOf(path) in subjects && path !in change.values && newest.blob(path) == blob }
            .keys.mapNotNull { path -> newest.file(path)?.takeIf { !it.valid && !it.tooLarge }?.let { path to HashedFile.encode(it.value) } }
            .filter { !tooLarge(it.second) }
        return (texts + corrections)
            .filter { (path, text) -> GitObject.blobSha(text.toByteArray()) != newest.blob(path) }
    }

    /** The tickets first, so the settings are never older than the tickets that use them */
    private suspend fun newest(): Version {
        tickets.refresh()
        settings.refresh()
        // the caller may be on the main thread, where reading the files would take too long
        return withContext(Dispatchers.Default) { show() }
    }

    /** Puts together what the two stores have now */
    private fun show(): Version {
        val (newSettings, newTickets) = requireNotNull(settings.snapshot) to requireNotNull(tickets.snapshot)
        state.value?.let { if (it.settings === newSettings && it.tickets === newTickets) return it }
        val new = Version(newSettings, newTickets)
        new.projects
        state.value = new
        // if the same damage comes back later, the user has to see its warning again
        warned.entries.removeAll { (path, blob) -> new.blob(path) != blob }
        return new
    }

    private companion object {
        const val MAX_ATTEMPTS = 10
    }
}

/** One of the two repositories. Only used by one coroutine at a time. */
private class Store(private val git: GitClient, private val repo: Repo, val kind: RepoKind) {
    var snapshot: Snapshot? = null
        private set

    /** Commits that are known to be outdated. GitHub may still return them as the newest one for a moment. */
    private val outdated = mutableMapOf<String, TimeMark>()

    /** Returns false if somebody else saved first */
    suspend fun publish(commit: GitObject, others: List<GitObject>, parent: String, attempt: Int): Boolean {
        try {
            git.push(repo, parent, commit, others)
            return true
        } catch (e: ApiException) {
            if (e.code == 403 && !e.rateLimited) throw if (kind == RepoKind.SETTINGS) NotAdminError() else UserError(R.string.error_repo_read_only)
            if (e.code < 500 && e.code != 409 && e.code != 422) throw e
            return landed(commit.sha, parent) ?: if (attempt >= 2) throw e else false
        } catch (e: IOException) {
            // the answer got lost, but the save itself may have worked
            return landed(commit.sha, parent) ?: throw e
        }
    }

    /** Whether the commit is in the branch, or null if the branch didn't change at all */
    private suspend fun landed(commit: String, parent: String): Boolean? = try {
        when (val head = head()) {
            commit -> true
            parent -> null
            else -> commit in git.commitsSince(repo, head, parent)
        }
    } catch (_: IOException) {
        throw UnknownOutcomeError()
    } catch (_: ApiException) {
        throw UnknownOutcomeError()
    }

    fun show(new: Snapshot) {
        snapshot?.let { if (it.commit != new.commit) outdated[it.commit] = TimeSource.Monotonic.markNow() }
        outdated -= new.commit
        snapshot = new
    }

    suspend fun refresh() {
        val head = head()
        val known = snapshot
        outdated.values.removeAll { it.elapsedNow() > LAG }
        if (known == null || head != known.commit && head !in outdated) show(load(head))
    }

    private suspend fun head() = git.head(repo) ?: throw UserError(R.string.error_repo_gone)

    /** Loads only what changed since the version that is known */
    private suspend fun load(commit: String): Snapshot = withContext(Dispatchers.Default) {
        val known = snapshot
        known?.let { read(commit, git.fetch(repo, commit, it.commit, knownObjects(it)), it) { null } }
            // The first time. Also if something is missing, for example because a file was copied from another folder.
            ?: read(commit, git.fetch(repo, commit, null) { null }, null) { HashedFile.TOO_LARGE }
            ?: throw IOException("Incomplete answer")
    }

    /** Finds the objects of a snapshot by ID. A file whose hash was wrong isn't kept as it was, so it isn't found. */
    private fun knownObjects(known: Snapshot): (String) -> GitObject? {
        val trees by lazy { known.tree.andBelow().associateBy { it.sha } }
        return { sha ->
            (trees[sha]?.toObject() ?: known.contents[sha]?.let { GitObject.blob(HashedFile.encode(it.value)) })?.takeIf { it.sha == sha }
        }
    }

    /**
     * Puts a snapshot together from what was [loaded] and what is already [known]. [missing] says what to use for a file that
     * is in neither. If that's null, or if a folder is missing, this returns null. Files that the app doesn't use don't count.
     */
    private fun read(commit: String, loaded: Map<String, GitObject>, known: Snapshot?, missing: () -> HashedFile?): Snapshot? {
        // Git doesn't send a folder again if it's only in another place now
        val knownFolders by lazy { known?.tree?.folders?.values.orEmpty().flatMap { it.andBelow() }.associateBy { it.sha } }

        fun folder(sha: String, before: GitTree?, isTop: Boolean): GitTree? {
            if (before?.sha == sha) return before
            val entries = (loaded[sha] ?: return knownFolders[sha]).entries()
            val (folders, files) = entries.partition { it.isFolder && (!isTop || it.path == RepoPaths.PROJECTS) }
            return GitTree(
                files.associateBy { it.path },
                folders.associate { it.path to (folder(it.sha, before?.folders?.get(it.path), isTop = false) ?: return null) },
                sha,
            )
        }

        val tree = folder((loaded[commit] ?: return null).treeOfCommit(), known?.tree, isTop = true) ?: return null
        val marker = tree.files[RepoPaths.MARKER]?.takeIf { !it.isFolder } ?: throw UserError(R.string.error_repo_not_ours)
        val used = tree.folders[RepoPaths.PROJECTS]?.contentIds(RepoPaths.PROJECTS) { RepoPaths.isUsed(it, kind) }.orEmpty()
        val contents = (used + marker.sha).associateWith { sha ->
            known?.contents?.get(sha) ?: loaded[sha]?.let { HashedFile.decode(String(it.content)) } ?: missing() ?: return null
        }
        if (RepoPaths.kindOfMarker(contents.getValue(marker.sha).value) != kind) throw UserError(R.string.error_repo_not_ours)
        return Snapshot(commit, tree, contents)
    }

    private companion object {
        val LAG = 30.seconds
    }
}
