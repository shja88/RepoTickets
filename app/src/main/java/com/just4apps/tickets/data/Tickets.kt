package com.just4apps.tickets.data

import com.just4apps.tickets.R
import com.just4apps.tickets.model.Describe
import com.just4apps.tickets.model.EditSession
import com.just4apps.tickets.model.F
import com.just4apps.tickets.model.Paths
import com.just4apps.tickets.model.Rules
import com.just4apps.tickets.model.Snapshot
import com.just4apps.tickets.model.SprintState
import com.just4apps.tickets.model.Status
import com.just4apps.tickets.model.UiText
import com.just4apps.tickets.model.UserError
import com.just4apps.tickets.model.docOf
import com.just4apps.tickets.model.text
import com.just4apps.tickets.model.textValue
import com.just4apps.tickets.model.toJson
import com.just4apps.tickets.model.with
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.util.UUID

/** Nothing was saved, because somebody else saved some of the same fields first */
class ConflictError(val session: EditSession) : UserError(R.string.save_conflict)

/** Nothing was saved, because some fields have a problem */
class InvalidError(val session: EditSession, val fields: Map<String, UiText>) : UserError(R.string.save_invalid)

/**
 * Something new that a user is creating. It is kept until that worked, so when the answer to an attempt got lost,
 * the next attempt recognizes what is already there and doesn't create it twice.
 */
class Creation {
    val id = UUID.randomUUID().toString()
    val time by lazy { Instant.now().toString() }
    val sent = mutableListOf<JsonObject>()
}

/** Everything users can change */
class Tickets(private val store: RepoStore, private val login: String) {

    /** Saves the edits to an existing document. If any field conflicts, none of them is saved. */
    suspend fun save(path: String, edits: EditSession): Snapshot = store.save { data ->
        val latest = data.docs[path] ?: throw UserError(R.string.error_gone)
        val session = edits.withLatest(latest)
        if (session.conflicts.isNotEmpty()) throw ConflictError(session)
        if (session.draft == latest) return@save Change.NONE
        val problems = Rules.check(path, session.draft, latest, data)
        if (problems.isNotEmpty()) throw InvalidError(session, problems)
        val project = path.split('/')[1]
        val subject = when {
            Paths.isTicket(path) -> "${Paths.idOf(path)}: ${session.draft.text(F.TITLE)}"
            Paths.isComment(path) -> "${Paths.ticketOf(path)}: Comment edited"
            Paths.isSprint(path) -> "$project: Sprint ${session.draft.text(F.NAME)}"
            else -> "$project: Project settings"
        }
        Change(mapOf(path to session.draft), Describe.message(subject, Describe.changes(project, latest, session.draft, data)))
    }

    suspend fun createProject(key: String, name: String): Snapshot = store.save { data ->
        if (!Rules.PROJECT_KEY.matches(key)) throw UserError(R.string.error_project_key)
        if (name.isBlank()) throw UserError(R.string.error_project_name)
        if (data.files.keys.any { it.startsWith("projects/$key/") }) throw UserError(R.string.error_project_exists, key)
        val doc = docOf(F.NAME to textValue(name.trim()), F.STATUSES to DEFAULT_STATUSES.toJson(), F.CREATED_AT to now())
        Change(mapOf(Paths.project(key) to doc), "$key: Project created")
    }

    /** Returns the key of the new ticket */
    suspend fun createTicket(project: String, session: EditSession, creation: Creation = Creation()): String {
        var key = ""
        store.save { data ->
            val existing = data.ticketsOf(project).firstOrNull { it.doc.text(F.ID) == creation.id }
            key = existing?.key ?: "$project-${data.nextTicketNumber(project)}"
            val doc = session.draft.with(F.ID, textValue(creation.id)).with(F.REPORTER, textValue(login))
                .with(F.CREATED_AT, textValue(creation.time))
            create(Paths.ticket(key), doc, creation, session, data, Describe.message("$key: ${doc.text(F.TITLE)}", listOf("Created")))
        }
        return key
    }

    suspend fun createSprint(project: String, session: EditSession, creation: Creation = Creation()): Snapshot = store.save { data ->
        val doc = session.draft.with(F.STATE, textValue(SprintState.PLANNED.id)).with(F.CREATED_AT, textValue(creation.time))
        create(Paths.sprint(project, creation.id), doc, creation, session, data, "$project: Sprint ${doc.text(F.NAME)} created")
    }

    /** Creates the document, or brings it up to date if an earlier attempt did work after all */
    private fun create(path: String, doc: JsonObject, creation: Creation, form: EditSession, data: Snapshot, message: String): Change {
        val existing = data.docs[path]
        val new = if (existing == null) doc else {
            val before = creation.sent.firstOrNull { it == existing } ?: creation.sent.firstOrNull() ?: existing
            val session = EditSession(before, doc, before).withLatest(existing)
            if (session.conflicts.isNotEmpty()) throw UserError(R.string.error_created_changed)
            session.draft
        }
        if (new == existing) return Change.NONE
        val problems = Rules.check(path, new, existing, data)
        if (problems.isNotEmpty()) throw InvalidError(form, problems)
        if (existing == null && doc !in creation.sent) creation.sent += doc
        return Change(mapOf(path to new), message)
    }

    suspend fun startSprint(project: String, id: String): Snapshot = store.save { data ->
        val sprint = data.sprintsOf(project).firstOrNull { it.id == id } ?: throw UserError(R.string.error_gone)
        if (sprint.state != SprintState.PLANNED) throw UserError(R.string.error_sprint_changed)
        data.activeSprint(project)?.let { throw UserError(R.string.error_sprint_active, it.name) }
        Change(
            mapOf(Paths.sprint(project, id) to sprint.doc.with(F.STATE, textValue(SprintState.ACTIVE.id))),
            "$project: Sprint ${sprint.name} started",
        )
    }

    /** Moves the unfinished tickets to another planned sprint, or to the backlog if [target] is null */
    suspend fun completeSprint(project: String, id: String, target: String?): Snapshot = store.save { data ->
        val sprints = data.sprintsOf(project)
        val sprint = sprints.firstOrNull { it.id == id } ?: throw UserError(R.string.error_gone)
        if (sprint.state != SprintState.ACTIVE) throw UserError(R.string.error_sprint_changed)
        if (target != null && sprints.none { it.id == target && it.state == SprintState.PLANNED }) {
            throw UserError(R.string.error_sprint_changed)
        }
        val left = data.openSubtasksOfFinished(id)
        if (left.isNotEmpty()) throw UserError(R.string.error_open_subtasks, left.joinToString(", ") { it.key })
        val moved = data.ticketsOf(project).filter { it.type.isStandard && it.sprint == id && !data.isDone(it) }
            .associate { it.key to (it.doc to it.doc.with(F.SPRINT, textValue(target))) }
        val lines = moved.flatMap { (key, docs) ->
            Describe.changes(project, docs.first, docs.second, data).map { "$key: $it" }
        }
        Change(
            moved.entries.associate { Paths.ticket(it.key) to it.value.second } +
                (Paths.sprint(project, id) to sprint.doc.with(F.STATE, textValue(SprintState.COMPLETED.id))),
            Describe.message("$project: Sprint ${sprint.name} completed", lines),
        )
    }

    suspend fun addComment(ticket: String, body: String, creation: Creation = Creation()): Snapshot = store.save { data ->
        if (ticket !in data.tickets) throw UserError(R.string.error_gone)
        val doc = docOf(F.AUTHOR to textValue(login), F.BODY to textValue(body.trim()), F.CREATED_AT to textValue(creation.time))
        create(Paths.comment(ticket, creation.id), doc, creation, EditSession.of(doc), data, "$ticket: Comment added")
    }

    suspend fun deleteComment(ticket: String, id: String): Snapshot = store.save { data ->
        val path = Paths.comment(ticket, id)
        val comment = data.docs[path] ?: throw UserError(R.string.error_gone)
        if (!comment.text(F.AUTHOR).equals(login, ignoreCase = true)) throw UserError(R.string.error_not_author)
        Change(mapOf(path to null), "$ticket: Comment deleted")
    }

    private fun now() = textValue(Instant.now().toString())

    companion object {
        val DEFAULT_STATUSES = listOf(
            Status("todo", "To Do", false), Status("in-progress", "In Progress", false), Status("done", "Done", true),
        )

        fun newTicket(status: String, type: String, parent: String?): JsonObject = docOf(
            F.TYPE to textValue(type), F.STATUS to textValue(status), F.PRIORITY to textValue("medium"), F.PARENT to textValue(parent),
        )
    }
}
