package com.just4apps.tickets.repo

import com.just4apps.tickets.R
import com.just4apps.tickets.model.UserError
import java.time.Instant
import java.util.UUID

/**
 * A ticket that a user is creating. It is kept until that worked, so after a lost connection the next attempt
 * recognizes what is already there and doesn't create it twice.
 */
class NewTicket(val project: String, val type: TicketType, val created: Created, sent: List<Map<String, String>> = emptyList()) {
    /** The values of each attempt */
    internal val sent = sent.toMutableList()

    /**
     * Runs right before each attempt sends something. The draft has to be stored here, so that trying again is also safe
     * after Android closed the app.
     */
    var beforeSending: () -> Unit = {}
}

/** A comment that a user is writing, kept like [NewTicket] */
class NewComment(val ticket: String, internal var name: CommentName? = null, internal var sent: String? = null) {
    /** See [NewTicket.beforeSending] */
    var beforeSending: () -> Unit = {}
}

/** What users can do with the repositories. [user] is their GitHub name. */
class Tracker(val repository: Repository, val user: String) {

    fun newCreated() = Created(UUID.randomUUID().toString(), Instant.now().toString(), user)

    /**
     * Saves the form of a ticket. [values] and [base] map names of files in the ticket's folder to values, and to
     * [Version.blob] as it was when the form was opened. Throws a question if the user has to decide something first,
     * and then has to be called again with the answer.
     */
    suspend fun saveTicket(id: String, values: Map<String, String>, base: Map<String, String>, answers: Answers = Answers()): Version {
        require(base.keys.containsAll(values.keys)) { "Without the base, conflicts would not be noticed" }
        return repository.save { newest ->
            val project = newest.project(RepoPaths.projectOf(id)) ?: throw UserError(R.string.error_gone)
            val ticket = project.tickets[id] ?: throw UserError(R.string.error_gone)
            Change(TicketRules(newest, project, id, ticket.type).plan(values, base, answers), changeMessage(id, values.keys))
        }
    }

    /** Trying again with the same [draft] is safe */
    suspend fun createProject(draft: NewItem, key: String, name: String): Version {
        if (!RepoPaths.isProjectKey(key)) throw UserError(R.string.error_project_key)
        val clean = TicketRules.oneLine(name).ifEmpty { throw UserError(R.string.error_project_name) }
        return repository.save { newest ->
            val project = newest.project(key)
            if (project?.created?.id != draft.id && newest.settings.tree.folder(RepoPaths.project(key)) != null) {
                throw UserError(R.string.error_project_exists, key)
            }
            val values = mapOf(RepoPaths.NAME to clean)
            val change = if (project == null) Change(Project.newFiles(key, clean, draft.created), "$key: Create project")
            else Change(draft.changesSince(newest, RepoPaths.project(key), values), "$key: Change name")
            draft.sending(values)
            change
        }
    }

    /** [values] and [answers] are like in [saveTicket]. Returns the ID of the ticket. */
    suspend fun createTicket(draft: NewTicket, values: Map<String, String>, answers: Answers = Answers()): String {
        var id = ""
        repository.save { newest ->
            val project = newest.project(draft.project) ?: throw UserError(R.string.error_gone)
            val existing = project.tickets.values.firstOrNull { it.created.id == draft.created.id }
            id = existing?.id ?: project.nextTicketId
            val folder = RepoPaths.ticket(id)
            val rules = TicketRules(newest, project, id, draft.type)
            if (existing == null) {
                val files = rules.plan(values, emptyMap(), answers)
                draft.sent += files.filterKeys { it.startsWith("$folder/") }.mapKeys { it.key.removePrefix("$folder/") }
                draft.beforeSending()
                val fixed = mapOf("$folder/${RepoPaths.TYPE}" to draft.type.id, "$folder/${RepoPaths.CREATED}" to draft.created.toValue())
                Change(files + fixed, "$id: Create ${draft.type.id}")
            } else {
                // an earlier attempt worked after all
                Change(rules.plan(values, baseOfRetry(newest, folder, values.keys, draft.sent), answers), changeMessage(id, values.keys))
            }
        }
        return id
    }

    suspend fun addComment(draft: NewComment, text: String): Version = repository.save { newest ->
        if (newest.ticket(draft.ticket) == null) throw UserError(R.string.error_gone)
        fun exists(name: CommentName) = newest.exists(RepoPaths.comment(draft.ticket, name))
        val stored = cleanText(text).trim()
        val earlier = draft.name
        if (earlier != null && draft.sent == stored) {
            // the same user may have written another comment on another device in the same millisecond
            val there = newest.file(RepoPaths.comment(draft.ticket, earlier))?.let { Comment.parse(earlier, it) }
            if (there != null && (there.text == stored || there.edited != null || !there.valid)) return@save Change(emptyMap(), "")
        }
        // if an earlier attempt worked, another text is another comment and must not replace it
        var name = earlier?.takeUnless(::exists) ?: CommentName(Instant.now(), user)
        while (exists(name)) name = CommentName(name.time.plusMillis(1), user)
        draft.name = name
        draft.sent = stored
        draft.beforeSending()
        Change(
            mapOf(RepoPaths.comment(draft.ticket, name) to Comment(name, stored, null).toValue()),
            "${draft.ticket}: Add comment",
        )
    }

    /** An empty [text] deletes the comment. [base] is [Version.blob] of its file as the user saw it. */
    suspend fun editComment(ticket: String, name: CommentName, text: String, base: String): Version {
        if (!name.user.equals(user, ignoreCase = true)) throw UserError(R.string.error_not_author)
        val path = RepoPaths.comment(ticket, name)
        val comment = Comment(name, cleanText(text).trim(), Instant.now())
        return repository.save { Change(mapOf(path to comment.toValue()), "$ticket: ${if (comment.deleted) "Delete" else "Edit"} comment", mapOf(path to base)) }
    }

    companion object {
        /** Without any text of users, because GitHub acts on phrases like "fixes #12" in commit messages */
        private fun changeMessage(id: String, names: Set<String>) =
            "$id: Change ${names.map { it.substringBefore('/') }.distinct().joinToString(", ")}"
    }
}
