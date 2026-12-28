package com.just4apps.tickets.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.just4apps.tickets.model.UiText
import com.just4apps.tickets.repo.Created
import com.just4apps.tickets.repo.Draft
import com.just4apps.tickets.repo.DraftKind
import com.just4apps.tickets.repo.NewComment
import com.just4apps.tickets.repo.NewItem
import com.just4apps.tickets.repo.NewTicket
import com.just4apps.tickets.repo.RepoPaths
import com.just4apps.tickets.repo.TicketType
import com.just4apps.tickets.repo.Version

/** What a form is about. For something new, [id] is its random value. Comments have their ticket as [id]. */
data class FormKey(val kind: DraftKind, val project: String, val id: String, val comment: String = "") {
    val isNew get() = kind in NEW

    /** The files of this form, or null if they don't exist yet */
    val folder: String?
        get() = when (kind) {
            DraftKind.TICKET -> RepoPaths.ticket(id)
            DraftKind.PROJECT -> RepoPaths.project(project)
            DraftKind.COLUMN -> RepoPaths.column(project, id)
            DraftKind.FIELD -> RepoPaths.field(project, id)
            DraftKind.SPRINT -> RepoPaths.sprint(project, id)
            else -> null
        }

    companion object {
        private val NEW = setOf(
            DraftKind.NEW_PROJECT, DraftKind.NEW_TICKET, DraftKind.NEW_COMMENT, DraftKind.NEW_SPRINT, DraftKind.NEW_COLUMN, DraftKind.NEW_FIELD,
        )

        fun of(draft: Draft) =
            FormKey(draft.kind, draft.project, draft.created?.id ?: draft.id, if (draft.kind == DraftKind.COMMENT) draft.comment else "")

        fun ticket(id: String) = FormKey(DraftKind.TICKET, RepoPaths.projectOf(id), id)
        fun newComment(ticket: String) = FormKey(DraftKind.NEW_COMMENT, RepoPaths.projectOf(ticket), ticket)
    }
}

/** The state of one form */
class Editor(val key: FormKey, form: Form, val created: Created? = null, type: TicketType? = null) {
    var form by mutableStateOf(form)

    /** Only of a new ticket. It can be changed until it may have been created. */
    var type by mutableStateOf(type)
    var typeIsFixed by mutableStateOf(false)
    var saving by mutableStateOf(false)

    /** Why the last attempt to save failed */
    var failure by mutableStateOf<UiText?>(null)

    /** What is wrong with the values, by the name of the file */
    var problems by mutableStateOf<Map<String, UiText>>(emptyMap())

    /** Runs after each change by the user, to store the draft */
    var onChange: () -> Unit = {}

    /** What the form started with, which isn't worth asking about before it's thrown away */
    private var initial = form.values
    private var ticket: NewTicket? = null
    private var item: NewItem? = null
    private var comment: NewComment? = null

    val hasUnsaved get() = form.values != initial || form.previous.isNotEmpty()

    /** Whether a field must be shown even if the ticket doesn't have it anymore, so it can always be resolved */
    fun needsAttention(name: String) = name in form.values || name in form.previous || name in problems

    fun edit(name: String, value: String) = change(name) { it.edit(name, value) }
    fun undo(name: String) = change(name) { it.undo(name) }
    fun refresh(name: String) = change(name) { it.refresh(name) }

    private fun change(name: String, new: (Form) -> Form) {
        if (saving) return
        val hadConflicts = form.conflicts.isNotEmpty()
        form = new(form)
        problems = problems - name
        if (hadConflicts && form.conflicts.isEmpty()) failure = null
        onChange()
    }

    fun newTicket(): NewTicket {
        val wanted = requireNotNull(type)
        return ticket?.takeIf { it.type == wanted } ?: NewTicket(key.project, wanted, requireNotNull(created)).also { ticket = it }
    }


    /** For a new project, column, added field or sprint */
    fun newItem(): NewItem = item ?: NewItem(requireNotNull(created)).also { item = it }
    fun newComment(): NewComment = comment ?: NewComment(key.id).also { comment = it }

    fun toDraft(): Draft = when (key.kind) {
        DraftKind.NEW_TICKET -> Draft.of(newTicket(), form.values)
        DraftKind.NEW_PROJECT, DraftKind.NEW_COLUMN, DraftKind.NEW_FIELD, DraftKind.NEW_SPRINT -> Draft.of(newItem(), key.kind, key.project, form.values)
        DraftKind.NEW_COMMENT -> Draft.of(newComment(), form.value(RepoPaths.TEXT))
        else -> Draft(key.kind, key.project, key.id, key.comment, values = form.values, base = form.base)
    }.copy(previous = form.previous)

    companion object {
        /** The values are compared with the saved ones as soon as these are loaded */
        fun of(draft: Draft) = Editor(FormKey.of(draft), Form(SavedValues.NONE, draft.values, draft.base, draft.previous), draft.created, draft.type).apply {
            initial = emptyMap()
            typeIsFixed = draft.sent.isNotEmpty()
            when (draft.kind) {
                DraftKind.NEW_TICKET -> ticket = draft.toNewTicket()
                DraftKind.NEW_PROJECT, DraftKind.NEW_COLUMN, DraftKind.NEW_FIELD, DraftKind.NEW_SPRINT -> item = draft.toNewItem()
                DraftKind.NEW_COMMENT -> comment = draft.toNewComment()
                else -> {}
            }
        }

        /** The name of a file inside the folder of the thing it belongs to */
        fun nameOf(kind: DraftKind, path: String) = path.split('/').drop(if (kind == DraftKind.PROJECT) 2 else 4).joinToString("/")

        /** The saved values for a form, or null if it's about something that doesn't exist */
        fun savedValues(key: FormKey, version: Version): SavedValues? {
            if (key.isNew) return SavedValues.NONE
            val project = version.project(key.project) ?: return null
            val exists = when (key.kind) {
                DraftKind.TICKET -> key.id in project.tickets
                DraftKind.COLUMN -> project.columns.any { it.id == key.id }
                DraftKind.FIELD -> project.fields.any { it.id == key.id }
                DraftKind.SPRINT -> project.sprints.any { it.id == key.id }
                DraftKind.COMMENT -> {
                    // the file also has the time of the last edit, which isn't part of the form
                    val comment = project.tickets[key.id]?.comments?.firstOrNull { it.name.toString() == key.comment } ?: return null
                    val saved = Saved(comment.text, version.blob(RepoPaths.comment(key.id, comment.name)))
                    return SavedValues { saved }
                }
                else -> true
            }
            return if (exists) SavedValues.of(version, key.folder!!) else null
        }
    }
}
