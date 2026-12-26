package com.just4apps.tickets.ui

import android.app.Application
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.just4apps.tickets.R
import com.just4apps.tickets.TicketsApp
import com.just4apps.tickets.data.Account
import com.just4apps.tickets.data.ApiException
import com.just4apps.tickets.data.CommitInfo
import com.just4apps.tickets.data.ConflictError
import com.just4apps.tickets.data.Creation
import com.just4apps.tickets.data.InvalidError
import com.just4apps.tickets.data.NotifyPrefs
import com.just4apps.tickets.data.RepoConnector
import com.just4apps.tickets.data.RepoStore
import com.just4apps.tickets.data.Tickets
import com.just4apps.tickets.model.Comment
import com.just4apps.tickets.model.EditSession
import com.just4apps.tickets.model.F
import com.just4apps.tickets.model.Paths
import com.just4apps.tickets.model.Snapshot
import com.just4apps.tickets.model.Ticket
import com.just4apps.tickets.model.TicketType
import com.just4apps.tickets.model.UiText
import com.just4apps.tickets.model.UserError
import com.just4apps.tickets.model.docOf
import com.just4apps.tickets.model.flagValue
import com.just4apps.tickets.model.strings
import com.just4apps.tickets.model.stringsValue
import com.just4apps.tickets.model.field
import com.just4apps.tickets.notify.CheckWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.IOException

sealed interface Screen {
    data object Settings : Screen
    data object Projects : Screen
    data class ProjectHome(val key: String) : Screen
    data class ProjectSettings(val key: String) : Screen
    data class EditTicket(val key: String) : Screen
    data class NewTicket(val project: String, val parent: String?) : Screen

    /** A null [id] creates a new sprint */
    data class EditSprint(val project: String, val id: String?) : Screen
}

/** The state of one form. [path] is null for something that doesn't exist yet. */
class Editor(val path: String?, doc: JsonObject) {
    var session by mutableStateOf(EditSession.of(doc))
    var saving by mutableStateOf(false)

    /** Why the last attempt to save failed */
    var failure by mutableStateOf<UiText?>(null)
    var problems by mutableStateOf<Map<String, UiText>>(emptyMap())

    /** Typed but not added yet */
    var labelInput by mutableStateOf("")
    var commentInput by mutableStateOf("")
    var posting by mutableStateOf(false)

    /** Kept until creating worked, so that trying again after a lost connection doesn't create it twice */
    val creation = Creation()
    var commentCreation = Creation()

    /** Too late to discard */
    val busy get() = saving || posting

    /** Whether a field must be shown even if it doesn't fit the type of the ticket, so it can always be resolved */
    fun needsAttention(field: String) = field in session.changed || field in session.previous || field in problems

    val hasUnsaved get() = session.changed.isNotEmpty() || labelInput.isNotBlank() || commentInput.isNotBlank()

    fun edit(field: String, value: JsonElement) {
        if (saving) return
        session = session.edit(field, value)
        problems = problems - field
    }

    fun refresh(field: String) {
        session = session.refresh(field)
        problems = problems - field
        if (session.conflicts.isEmpty()) failure = null
    }

    fun addLabel() {
        val label = labelInput.trim()
        if (label.isNotEmpty()) edit(F.LABELS, stringsValue(session.draft.field(F.LABELS).strings() + label))
        labelInput = ""
    }
}

/** A single change made outside a form, such as moving a card, that is saved at once */
data class QuickEdit(val session: EditSession, val saving: Boolean, val failure: UiText?)

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as TicketsApp

    var account by mutableStateOf(app.settings.account())
        private set
    private var store: RepoStore? = null
    private var tickets: Tickets? = null
    private var following: Job? = null

    var data by mutableStateOf<Snapshot?>(null)
        private set
    var loadFailure by mutableStateOf<UiText?>(null)
        private set
    var refreshing by mutableStateOf(false)
        private set
    var working by mutableStateOf(false)
        private set
    var message by mutableStateOf<UiText?>(null)
    var connectFailure by mutableStateOf<UiText?>(null)
        private set
    var notify by mutableStateOf(app.settings.notify)
        private set

    val screens = mutableStateListOf<Screen>()
    private val editors = mutableMapOf<Screen, Editor>()
    val quickEdits = mutableStateMapOf<String, QuickEdit>()

    /** The comment being edited in a dialog, and the ticket it belongs to */
    var commentEdit by mutableStateOf<Pair<String, Editor>?>(null)
        private set

    var collaborators by mutableStateOf<List<String>?>(null)
        private set
    var collaboratorsFailure by mutableStateOf<UiText?>(null)
        private set

    private var loadingCollaborators = false

    init {
        val saved = account
        if (saved == null) {
            screens += Screen.Settings
        } else {
            screens += Screen.Projects
            use(saved)
            CheckWorker.schedule(app)
        }
    }

    // Connection

    fun connect(url: String, token: String, onDone: () -> Unit) = work({ connectFailure = it }) {
        connectFailure = null
        val cleanToken = token.trim().ifEmpty { account?.token.orEmpty() }
        if (cleanToken.isEmpty() || cleanToken.any { it <= ' ' || it > '~' }) throw UserError(R.string.error_token)
        val connection = RepoConnector.connect(app.api(cleanToken), url)
        val new = Account(url.trim(), cleanToken, connection.login, connection.repo)
        app.settings.saveAccount(new)
        use(new)
        CheckWorker.schedule(app)
        editors.clear()
        quickEdits.clear()
        commentEdit = null
        app.seenTickets.clear()
        screens.clear()
        screens += Screen.Projects
        val name = "${new.repo.owner}/${new.repo.name}"
        message = UiText(if (connection.created) R.string.connected_created else R.string.connected, name, new.login)
        onDone()
        refresh()
    }

    private fun use(new: Account) {
        val newStore = RepoStore(app.api(new.token), new.repo)
        account = new
        store = newStore
        tickets = Tickets(newStore, new.login)
        data = null
        loadFailure = null
        collaborators = null
        following?.cancel()
        following = viewModelScope.launch { newStore.snapshot.collect { it?.let(::show) } }
    }

    fun changeNotify(new: NotifyPrefs) {
        app.settings.notify = new
        notify = new
    }

    // Loading

    /** Runs while the app is on screen */
    suspend fun keepUpToDate() {
        while (true) {
            load()
            delay(POLL_MILLIS)
        }
    }

    fun refresh() {
        viewModelScope.launch {
            refreshing = true
            load()
            refreshing = false
        }
    }

    private suspend fun load() {
        val current = store ?: return
        val failure = failureOf { current.refresh() }
        if (current === store) loadFailure = failure
    }

    private fun show(new: Snapshot) {
        data = new
        loadFailure = null
        for (editor in editors.values + listOfNotNull(commentEdit?.second)) {
            val doc = editor.path?.let { new.docs[it] } ?: continue
            if (!editor.saving) editor.session = editor.session.withLatest(doc)
        }
        for ((key, edit) in quickEdits.toMap()) {
            val doc = new.docs[Paths.ticket(key)] ?: continue
            if (!edit.saving) quickEdits[key] = edit.copy(session = edit.session.withLatest(doc))
        }
    }

    /** The user is looking at the newest version of this ticket */
    fun ticketSeen(key: String, commit: String) {
        app.seenTickets[key] = commit
    }

    /** Loads the list again each time, because people can be invited at any moment. The old one stays until then. */
    fun loadCollaborators() {
        val current = store ?: return
        if (loadingCollaborators) return
        loadingCollaborators = true
        viewModelScope.launch {
            try {
                collaboratorsFailure = null
                collaboratorsFailure = failureOf {
                    val users = current.api.collaborators(current.repo)
                    if (current === store) collaborators = users
                }
            } finally {
                loadingCollaborators = false
            }
        }
    }

    suspend fun history(ticket: String, page: Int): List<CommitInfo> =
        store?.let { it.api.history(it.repo, Paths.ticket(ticket), page) }.orEmpty()

    // Navigation

    fun open(screen: Screen) {
        if (screens.lastOrNull() != screen) screens += screen
    }

    fun openTicket(key: String) {
        if (account != null) open(Screen.EditTicket(key))
    }

    fun back() {
        val closed = screens.removeAt(screens.lastIndex)
        if (closed in screens) return
        editors -= closed
        if (closed is Screen.EditTicket && commentEdit?.first == closed.key) commentEdit = null
    }

    private fun currentEditor() = screens.lastOrNull()?.let { editors[it] }
    fun currentHasUnsaved() = currentEditor()?.hasUnsaved == true

    /** A save that is under way can't be taken back, so the user has to wait for the result */
    fun currentIsBusy() = currentEditor()?.busy == true

    fun editComment(ticket: String, comment: Comment) {
        commentEdit = ticket to Editor(Paths.comment(ticket, comment.id), comment.doc)
    }

    fun closeComment() {
        commentEdit = null
    }

    /** The form of a screen, or null while its document isn't loaded or if it doesn't exist */
    fun editor(screen: Screen): Editor? = editors[screen] ?: run {
        val current = data ?: return null
        val path = when (screen) {
            is Screen.EditTicket -> Paths.ticket(screen.key)
            is Screen.ProjectSettings -> Paths.project(screen.key)
            is Screen.EditSprint -> screen.id?.let { Paths.sprint(screen.project, it) }
            else -> null
        }
        val doc = when {
            path != null -> current.docs[path]
            screen is Screen.NewTicket -> {
                val status = current.project(screen.project)?.statuses?.firstOrNull()?.id.orEmpty()
                val parentType = screen.parent?.let { current.tickets[it] }?.type
                val type = if (parentType?.isStandard == true) TicketType.SUBTASK else TicketType.TASK
                Tickets.newTicket(status, type.id, screen.parent)
            }
            screen is Screen.EditSprint -> docOf()
            else -> null
        } ?: return null
        Editor(path, doc).also { editors[screen] = it }
    }

    // Saving

    fun save(editor: Editor, onSaved: () -> Unit = {}) {
        val path = editor.path ?: return
        submit(editor) { service ->
            val saved = service.save(path, editor.session)
            editor.session = EditSession.of(saved.docs.getValue(path))
            message = UiText(R.string.saved)
            onSaved()
        }
    }

    fun createTicket(screen: Screen.NewTicket, editor: Editor) = submit(editor) { service ->
        val key = service.createTicket(screen.project, editor.session, editor.creation)
        replaceTop(screen, Screen.EditTicket(key))
        message = UiText(R.string.ticket_created, key)
    }

    fun createSprint(screen: Screen.EditSprint, editor: Editor) = submit(editor) { service ->
        service.createSprint(screen.project, editor.session, editor.creation)
        replaceTop(screen, null)
    }

    private fun replaceTop(old: Screen, new: Screen?) {
        editors -= old
        val index = screens.lastIndexOf(old)
        if (index < 0) return
        if (new == null) screens.removeAt(index) else screens[index] = new
    }

    private fun submit(editor: Editor, block: suspend (Tickets) -> Unit) {
        val service = tickets ?: return
        val current = store
        if (editor.saving) return
        editor.addLabel()
        editor.saving = true
        editor.problems = emptyMap()
        viewModelScope.launch {
            try {
                editor.failure = failureOf {
                    try {
                        block(service)
                    } catch (e: ConflictError) {
                        editor.session = e.session
                        throw e
                    } catch (e: InvalidError) {
                        editor.session = e.session
                        editor.problems = e.fields
                        throw e
                    }
                }
            } finally {
                editor.saving = false
                // versions that arrived during the save were not shown in the form
                val newest = editor.path?.let { current?.snapshot?.value?.docs?.get(it) }
                if (newest != null) editor.session = editor.session.withLatest(newest)
            }
        }
    }

    /**
     * Saves one field of a ticket at once. [ticket] is what the user saw when starting the change, not the newest
     * version, otherwise a change that arrived in between would be overwritten without a conflict. If saving fails
     * the edit stays visible on the ticket's card.
     */
    fun quickEdit(ticket: Ticket, field: String, value: JsonElement) {
        if (quickEdits[ticket.key] != null) return
        val session = EditSession.of(ticket.doc).edit(field, value)
        if (session.changed.isNotEmpty()) submitQuick(ticket.key, session)
    }

    fun retryQuick(key: String) {
        quickEdits[key]?.takeIf { !it.saving }?.let { submitQuick(key, it.session) }
    }

    /** Drops the user's change and shows the saved value */
    fun dropQuick(key: String) {
        if (quickEdits[key]?.saving == false) quickEdits -= key
    }

    private fun submitQuick(key: String, session: EditSession) {
        val service = tickets ?: return
        val current = store
        quickEdits[key] = QuickEdit(session, saving = true, failure = null)
        viewModelScope.launch {
            var result = session
            val failure = failureOf {
                try {
                    service.save(Paths.ticket(key), session)
                } catch (e: ConflictError) {
                    result = e.session
                    throw e
                } catch (e: InvalidError) {
                    result = e.session
                    throw UserError(e.fields.values.first())
                }
            }
            if (current !== store) return@launch
            val newest = current?.snapshot?.value?.docs?.get(Paths.ticket(key))
            if (newest != null) result = result.withLatest(newest)
            if (failure == null) quickEdits -= key else quickEdits[key] = QuickEdit(result, saving = false, failure)
        }
    }

    fun setArchived(ticket: Ticket, archived: Boolean) = act { service ->
        service.save(Paths.ticket(ticket.key), EditSession.of(ticket.doc).edit(F.ARCHIVED, flagValue(archived)))
        message = UiText(if (archived) R.string.ticket_archived else R.string.ticket_restored, ticket.key)
    }

    fun createProject(key: String, name: String, onFailure: (UiText) -> Unit, onDone: () -> Unit) =
        act(onFailure) { it.createProject(key, name); onDone() }

    fun startSprint(project: String, id: String) = act { it.startSprint(project, id) }
    fun completeSprint(project: String, id: String, target: String?) = act { it.completeSprint(project, id, target) }
    fun deleteComment(ticket: String, id: String) = act { it.deleteComment(ticket, id) }
    fun addComment(ticket: String, editor: Editor) = act {
        editor.posting = true
        try {
            it.addComment(ticket, editor.commentInput, editor.commentCreation)
            editor.commentInput = ""
            editor.commentCreation = Creation()
        } finally {
            editor.posting = false
        }
    }

    private fun act(onFailure: (UiText) -> Unit = { message = it }, block: suspend (Tickets) -> Unit) =
        work(onFailure) { block(tickets ?: return@work) }

    /** One action at a time */
    private fun work(onFailure: (UiText) -> Unit, block: suspend () -> Unit) {
        if (working) return onFailure(UiText(R.string.error_working))
        working = true
        viewModelScope.launch {
            try {
                failureOf(block)?.let(onFailure)
            } finally {
                working = false
            }
        }
    }

    companion object {
        private const val POLL_MILLIS = 30_000L

        /** Runs [block] and explains what went wrong, if anything */
        suspend fun failureOf(block: suspend () -> Unit): UiText? = try {
            block()
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: UserError) {
            e.text
        } catch (e: ApiException) {
            when {
                e.rateLimited -> UiText(R.string.error_rate_limit)
                e.code == 401 -> UiText(R.string.error_token_rejected)
                else -> UiText(R.string.error_github, e.reason, e.code)
            }
        } catch (_: IOException) {
            UiText(R.string.error_offline)
        } catch (e: Exception) {
            // a crash would also lose the unsaved changes
            Log.e("RepoTickets", "Unexpected problem", e)
            UiText(R.string.error_unexpected, e.javaClass.simpleName)
        }
    }
}
