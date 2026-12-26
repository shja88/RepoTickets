package com.just4apps.tickets.data

import com.just4apps.tickets.R
import com.just4apps.tickets.model.Paths
import com.just4apps.tickets.model.Snapshot
import com.just4apps.tickets.model.UserError
import com.just4apps.tickets.model.parseDoc
import com.just4apps.tickets.model.toFileText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import kotlin.random.Random

/** Files to write in one commit. A null document deletes its file. */
class Change(val docs: Map<String, JsonObject?>, val message: String) {
    companion object {
        /** Everything is saved already */
        val NONE = Change(emptyMap(), "")
    }
}

/** The connection was lost while saving, so it's not known whether it worked. Trying again is safe. */
class UnknownOutcomeError : UserError(R.string.save_unknown)

/**
 * Reads and writes the repository.
 *
 * All users write to the same branch, and GitHub only accepts a commit if nobody else changed the branch since
 * the version it is based on. If somebody did, the change is worked out again on top of the newer version.
 * So the first one to save always wins, and nothing is ever overwritten without being looked at.
 */
class RepoStore(val api: GitHubApi, val repo: Repo) {
    private val mutex = Mutex()
    private val state = MutableStateFlow<Snapshot?>(null)
    val snapshot: StateFlow<Snapshot?> = state

    /** GitHub may briefly return the branch as it was before our own save */
    private var replaced: Pair<String, Long>? = null

    suspend fun refresh(): Snapshot = mutex.withLock {
        val head = newestHead()
        state.value?.takeIf { it.commit == head } ?: load(head).also { state.value = it }
    }

    /**
     * Saves the change that [prepare] returns for the newest data, as one commit: either all of it is saved or nothing.
     * [prepare] runs again when somebody else saved first. It throws to cancel, for example because of a conflict.
     */
    suspend fun save(prepare: (Snapshot) -> Change): Snapshot = mutex.withLock {
        repeat(MAX_ATTEMPTS) { attempt ->
            if (attempt > 0) delay(Random.nextLong(200, 500L * (attempt + 1)))
            val head = newestHead()
            val before = state.value?.takeIf { it.commit == head } ?: load(head).also { state.value = it }
            val change = prepare(before)
            if (change.docs.isEmpty()) return@withLock before
            val texts = change.docs.mapValues { it.value?.toFileText() }
            val commit = api.commit(repo, head, texts, change.message)
            if (publish(commit, head, attempt)) {
                val files = before.files.toMutableMap()
                val docs = before.docs.toMutableMap()
                for ((path, doc) in change.docs) {
                    if (doc == null) {
                        files -= path
                        docs -= path
                    } else {
                        files[path] = GitHubApi.blobSha(texts.getValue(path)!!.toByteArray())
                        docs[path] = doc
                    }
                }
                replaced = head to now()
                return@withLock Snapshot(commit, files, docs, before.unreadable).also { state.value = it }
            }
        }
        throw UserError(R.string.error_busy)
    }

    /** Returns false if somebody else saved first */
    private suspend fun publish(commit: String, parent: String, attempt: Int): Boolean {
        try {
            api.moveBranch(repo, commit)
            return true
        } catch (e: ApiException) {
            if (e.code < 500 && e.code != 409 && e.code != 422) throw e
            return landed(commit, parent) ?: if (attempt >= 2) throw e else false
        } catch (e: IOException) {
            // the answer got lost, but the save itself may have worked
            return landed(commit, parent) ?: throw e
        }
    }

    /** Whether the commit is in the branch, or null if the branch didn't change at all */
    private suspend fun landed(commit: String, parent: String): Boolean? = try {
        when (val head = head()) {
            commit -> true
            parent -> null
            else -> api.contains(repo, commit, head)
        }
    } catch (_: IOException) {
        throw UnknownOutcomeError()
    } catch (_: ApiException) {
        throw UnknownOutcomeError()
    }

    /** Ignores an answer from before our own last save, which would look like somebody undid it */
    private suspend fun newestHead(): String {
        val head = head()
        val outdated = replaced?.let { (commit, time) -> commit == head && now() - time < 30_000 } == true
        return state.value?.commit?.takeIf { outdated } ?: head
    }

    private suspend fun head() = api.head(repo) ?: throw UserError(R.string.error_repo_gone)

    private suspend fun load(commit: String): Snapshot {
        val files = api.files(repo, commit)
        if (Paths.MARKER !in files) throw UserError(R.string.error_repo_not_ours)
        val known = state.value
        val data = files.filterKeys(Paths::isData)
        val changed = data.filter { (path, sha) -> known?.files?.get(path) != sha }
        val texts = if (changed.size > MAX_SINGLE_DOWNLOADS) api.allBlobs(repo, commit) else emptyMap()
        val unreadable = mutableListOf<String>()
        val contents = coroutineScope {
            changed.map { (path, sha) -> async { path to (texts[sha] ?: api.blob(repo, sha)) } }.awaitAll()
        }
        // the caller may be on the main thread, and there can be thousands of files
        return withContext(Dispatchers.Default) {
            val docs = contents.mapNotNull { (path, text) ->
                runCatching { path to parseDoc(text) }.getOrElse { unreadable += path; null }
            }.toMap()
            val unchanged = known?.docs.orEmpty().filterKeys { it in data && it !in changed }
            val stillUnreadable = known?.unreadable.orEmpty().filter { it in data && it !in changed }
            Snapshot(commit, files, unchanged + docs, unreadable + stillUnreadable).also { it.tickets }
        }
    }

    private fun now() = System.nanoTime() / 1_000_000

    private companion object {
        const val MAX_ATTEMPTS = 10
        const val MAX_SINGLE_DOWNLOADS = 15
    }
}
