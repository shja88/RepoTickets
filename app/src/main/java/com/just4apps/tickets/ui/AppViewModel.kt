package com.just4apps.tickets.ui

import android.app.Application
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.just4apps.tickets.R
import com.just4apps.tickets.TicketsApp
import com.just4apps.tickets.data.Account
import com.just4apps.tickets.data.ApiException
import com.just4apps.tickets.data.GitClient
import com.just4apps.tickets.data.GitHubApi
import com.just4apps.tickets.data.Repo
import com.just4apps.tickets.model.UiText
import com.just4apps.tickets.model.UserError
import com.just4apps.tickets.repo.Answers
import com.just4apps.tickets.repo.ClosedParentQuestion
import com.just4apps.tickets.repo.Comment
import com.just4apps.tickets.repo.ConflictError
import com.just4apps.tickets.repo.Connection
import com.just4apps.tickets.repo.Connector
import com.just4apps.tickets.repo.Draft
import com.just4apps.tickets.repo.DraftKind
import com.just4apps.tickets.repo.FieldType
import com.just4apps.tickets.repo.Folder
import com.just4apps.tickets.repo.HalfCompletedError
import com.just4apps.tickets.repo.InvalidError
import com.just4apps.tickets.repo.NeedsSetup
import com.just4apps.tickets.repo.NotAdminError
import com.just4apps.tickets.repo.OpenChildrenQuestion
import com.just4apps.tickets.repo.Project
import com.just4apps.tickets.repo.ProjectTracker
import com.just4apps.tickets.repo.RemovedFieldQuestion
import com.just4apps.tickets.repo.RepoPaths
import com.just4apps.tickets.repo.Repository
import com.just4apps.tickets.repo.Column
import com.just4apps.tickets.repo.Ticket
import com.just4apps.tickets.repo.TicketType
import com.just4apps.tickets.repo.Tracker
import com.just4apps.tickets.repo.UnknownOutcomeError
import com.just4apps.tickets.repo.Version
import com.just4apps.tickets.repo.baseOfRetry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

sealed interface Screen {
    data object Settings : Screen
    data object CreateRepositories : Screen
    data object Projects : Screen
    data class ProjectHome(val key: String) : Screen
    data class ProjectSettings(val key: String) : Screen
    data class Edit(val key: FormKey) : Screen
}

/** What the user decides before the app creates the repositories. It's a new one each time, so a consent is never used again. */
class Setup(val url: String, val token: String, val needs: NeedsSetup) {
    var ticketsName by mutableStateOf(needs.suggestedTicketsName)
    var wantsPublic by mutableStateOf(false)
        private set
    var understood by mutableStateOf(false)

    /** An existing repository is already public or private */
    val isPublic get() = needs.existing?.isPublic ?: wantsPublic

    fun changePublic(on: Boolean) {
        wantsPublic = on
        understood = false
    }
}

/** What the user looked at when starting a change outside a form, such as dragging a card */
class Seen(val ticket: Ticket, val version: Version)

/** Something the user has to decide before a save can go on. Until then nothing is saved. */
class Question(val about: UserError, val onCancel: () -> Unit, val onAnswer: (Answers) -> Unit = {}, val onAddAnyway: () -> Unit = {}, val onRestore: () -> Unit = {})

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as TicketsApp

    /** Everything that belongs to one connection */
    private class Service(val api: GitHubApi, git: GitClient, val account: Account) {
        val repository = Repository(git, account.settings, account.tickets, account.user)
        val tracker = Tracker(repository, account.login)
        fun project(key: String) = ProjectTracker(repository, key)
    }

    var account by mutableStateOf(app.storage.getAccount())
        private set
    private var service: Service? = null
    private var following: Job? = null

    /** When GitHub said what the user may do and what is public, or null to ask again. Until then, the last known answer counts. */
    private var accessCheckedAt: Long? = null
    val isAdmin get() = account?.isAdmin == true
    val settingsArePublic get() = account?.settings?.isPublic == true
    val ticketsArePublic get() = account?.tickets?.isPublic == true

    var setup by mutableStateOf<Setup?>(null)
        private set
    val hasToken get() = setup != null || account?.token?.isNotEmpty() == true

    var data by mutableStateOf<Version?>(null)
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
    var createFailure by mutableStateOf<UiText?>(null)
        private set

    /** Several saves can run at the same time, and each of them can need an answer. They are asked one after the other. */
    private val questions = mutableStateListOf<Question>()
    val question get() = questions.firstOrNull()

    var secondsBetweenChecks by mutableIntStateOf(app.storage.getSecondsBetweenChecks())
        private set

    val screens = mutableStateListOf<Screen>()
    private val editors = mutableMapOf<FormKey, Editor>()

    /** Moves of cards that are being saved, or couldn't be */
    val quickEdits = mutableStateMapOf<String, Editor>()

    /** The comment that is edited in a dialog, by its ticket */
    val commentEdits = mutableStateMapOf<String, FormKey>()

    var collaborators by mutableStateOf<List<String>?>(null)
        private set
    var collaboratorsFailure by mutableStateOf<UiText?>(null)
        private set
    private var loadingCollaborators = false

    private var storing: Job? = null
    private val storedDrafts = mutableMapOf<FormKey, Draft>()

    init {
        val saved = account
        if (saved == null || saved.token.isEmpty()) {
            screens += Screen.Settings
            if (saved != null) connectFailure = UiText(R.string.error_token)
        } else {
            use(saved)
        }
    }

    // Connection

    fun connect(url: String, token: String) = work({ connectFailure = it }) {
        connectFailure = null
        val cleanToken = token.trim().ifEmpty { setup?.token ?: account?.token.orEmpty() }
        if (cleanToken.isEmpty() || cleanToken.any { it <= ' ' || it > '~' }) throw UserError(R.string.error_token)
        if (isSaving()) throw UserError(R.string.error_working)
        when (val found = Connector(app.api(cleanToken), app.git(cleanToken)).find(url)) {
            is Connection -> connected(found, url, cleanToken, wasCreated = false)
            is NeedsSetup -> {
                setup = Setup(url, cleanToken, found)
                createFailure = null
                open(Screen.CreateRepositories)
            }
        }
    }

    fun createRepositories() = work({ createFailure = it }) {
        val setup = setup ?: return@work
        createFailure = null
        if (setup.isPublic && !setup.understood) return@work
        if (isSaving()) throw UserError(R.string.error_working)
        val connection = Connector(app.api(setup.token), app.git(setup.token)).create(setup.needs, setup.ticketsName.trim(), setup.isPublic)
        connected(connection, setup.url, setup.token, wasCreated = true)
    }

    private fun connected(connection: Connection, url: String, token: String, wasCreated: Boolean) {
        if (isSaving()) throw UserError(R.string.error_working)
        storeDrafts()
        val new = Account(url.trim(), token, connection.user, connection.settings, connection.tickets)
        app.storage.setAccount(new)
        use(new)
        accessCheckedAt = SystemClock.elapsedRealtime()
        message = if (wasCreated) UiText(R.string.connected_created, new.settings.fullName, new.tickets.fullName)
        else UiText(R.string.connected, new.settings.fullName, new.login)
        reload()
    }

    private fun isSaving() = (editors.values + quickEdits.values).any { it.saving }

    /** Starts with the account's unsaved drafts: the last changed one is on top, and going back leads to the others */
    private fun use(new: Account) {
        val current = Service(app.api(new.token), app.git(new.token), new)
        account = new
        service = current
        setup = null
        accessCheckedAt = null
        data = null
        loadFailure = null
        collaborators = null
        questions.clear()
        editors.clear()
        quickEdits.clear()
        commentEdits.clear()
        screens.clear()
        screens += Screen.Projects
        synchronized(storedDrafts) { storedDrafts.clear() }
        for (draft in app.storage.getDrafts(new)) restore(draft)
        following?.cancel()
        following = viewModelScope.launch { current.repository.version.collect { it?.let(::show) } }
    }

    private fun restore(draft: Draft) {
        val editor = Editor.of(draft)
        val key = editor.key
        add(editor)
        synchronized(storedDrafts) { storedDrafts[key] = draft }
        fun parent(screen: Screen) { if (screen !in screens) screens += screen }
        if (key.kind != DraftKind.NEW_PROJECT) parent(Screen.ProjectHome(key.project))
        val top = when (key.kind) {
            DraftKind.PROJECT -> Screen.ProjectSettings(key.project)
            DraftKind.COMMENT, DraftKind.NEW_COMMENT -> Screen.Edit(FormKey.ticket(key.id))
            else -> Screen.Edit(key)
        }
        if (key.kind in setOf(DraftKind.COLUMN, DraftKind.NEW_COLUMN, DraftKind.FIELD, DraftKind.NEW_FIELD)) parent(Screen.ProjectSettings(key.project))
        if (key.kind == DraftKind.COMMENT) commentEdits[key.id] = key
        screens -= top
        screens += top
    }

    fun changeSecondsBetweenChecks(seconds: Int) {
        app.storage.setSecondsBetweenChecks(seconds)
        secondsBetweenChecks = seconds
    }

    // Loading

    /** Runs while the app is on screen */
    suspend fun keepUpToDate() = coroutineScope {
        launch { keepAccessUpToDate() }
        snapshotFlow { secondsBetweenChecks }.collectLatest { seconds ->
            while (true) {
                load()
                delay(seconds * 1000L)
            }
        }
    }

    /** Has its own times, because users can choose to look for changes less often, and loading can fail */
    private suspend fun keepAccessUpToDate() {
        // the user may have been on GitHub in the meantime
        accessCheckedAt = null
        fun left() = accessCheckedAt?.let { it + app.accessCheckInterval - SystemClock.elapsedRealtime() } ?: 0
        while (true) {
            if (left() <= 0) service?.let { checkAccess(it) }
            delay(left().takeIf { it > 0 } ?: ACCESS_RETRY_DELAY)
        }
    }

    fun refresh() {
        reload()
        viewModelScope.launch { service?.let { checkAccess(it) } }
    }

    private fun reload() {
        viewModelScope.launch {
            refreshing = true
            load()
            refreshing = false
        }
    }

    private suspend fun load() {
        val current = service ?: return
        val failure = failureOf { current.repository.refresh() }
        if (current === service) loadFailure = failure
    }

    /** If this fails, nothing breaks: GitHub still refuses what the user may not do, and the next check tries again */
    private suspend fun checkAccess(current: Service) {
        failureOf { askForAccess(current) }
    }

    /** Asks GitHub whether the user is an admin, and whether the repositories are public. All this can change at any moment. */
    private suspend fun askForAccess(current: Service) {
        suspend fun now(repo: Repo) = current.api.repo(repo.owner, repo.name) ?: throw UserError(R.string.error_repo_gone)
        val settings = now(current.account.settings)
        val tickets = now(current.account.tickets)
        val old = account
        if (current !== service || old == null) return
        accessCheckedAt = SystemClock.elapsedRealtime()
        val new = old.copy(
            settings = old.settings.copy(canWrite = settings.canWrite, isPublic = settings.isPublic),
            tickets = old.tickets.copy(isPublic = tickets.isPublic),
        )
        if (new == old) return
        account = new
        app.storage.setAccount(new)
    }

    /** Before texts of tickets are copied to the settings. [warned] is whether the user agreed to make them public. */
    private suspend fun requirePrivateOr(warned: Boolean, current: Service) = withContext(Dispatchers.Main) {
        askForAccess(current)
        if (settingsArePublic && !warned) throw UserError(R.string.error_settings_now_public)
    }

    private fun show(new: Version) {
        data = new
        loadFailure = null
        for (editor in editors.values + quickEdits.values) update(editor, new)
        storeSoon()
    }

    private fun update(editor: Editor, new: Version) {
        if (editor.saving || editor.key.isNew) return
        Editor.savedValues(editor.key, new)?.let { editor.form = editor.form.withSaved(it) }
    }

    /** Loads the list again each time, because people can be invited at any moment. The old one stays until then. */
    fun loadCollaborators() {
        val current = service ?: return
        if (loadingCollaborators) return
        loadingCollaborators = true
        viewModelScope.launch {
            try {
                collaboratorsFailure = null
                collaboratorsFailure = failureOf {
                    val users = current.api.collaborators(current.account.tickets)
                    if (current === service) collaborators = users
                }
            } finally {
                loadingCollaborators = false
            }
        }
    }

    // Navigation

    fun open(screen: Screen) {
        if (screens.lastOrNull() != screen) screens += screen
    }

    fun openTicket(id: String) = open(Screen.Edit(FormKey.ticket(id)))

    /** Opens the form for something new */
    fun openNew(kind: DraftKind, project: String, type: TicketType? = null, values: Map<String, String> = emptyMap()) {
        val created = service?.tracker?.newCreated() ?: return
        val key = FormKey(kind, project, created.id)
        val start = if (kind == DraftKind.NEW_TICKET) values + (RepoPaths.STATUS to Column.TO_DO) else values
        add(Editor(key, Form(SavedValues.NONE, start), created, type))
        open(Screen.Edit(key))
    }

    /** A new ticket keeps what also fits the other type */
    fun changeType(editor: Editor, project: Project, type: TicketType) {
        if (editor.saving || editor.typeIsFixed) return
        editor.type = type
        val parent = project.tickets[editor.form.value(RepoPaths.PARENT)]
        if (parent?.type?.canContain(type) != true) editor.edit(RepoPaths.PARENT, "")
        if (!type.hasSprint) editor.edit(RepoPaths.SPRINT, "")
        storeSoon()
    }

    private fun add(editor: Editor) {
        editor.onChange = ::storeSoon
        editors[editor.key] = editor
    }

    /** The forms that are lost when the user leaves a screen */
    private fun editorsOf(screen: Screen?): List<Editor> = when (screen) {
        is Screen.Edit ->
            if (screen.key.kind == DraftKind.TICKET) editors.values.filter {
                it.key.id == screen.key.id && it.key.kind in setOf(DraftKind.TICKET, DraftKind.NEW_COMMENT, DraftKind.COMMENT)
            } else listOfNotNull(editors[screen.key])
        is Screen.ProjectSettings -> listOfNotNull(editors[FormKey(DraftKind.PROJECT, screen.key, "")])
        else -> emptyList()
    }

    /** Closes [closed], unless that happened already. The second of two quick taps can arrive before the next screen is shown. */
    fun back(closed: Screen) {
        if (screens.size < 2 || screens.last() != closed) return
        screens.removeAt(screens.lastIndex)
        if (closed == Screen.CreateRepositories) setup = null
        if (closed in screens) return
        editorsOf(closed).forEach { drop(it.key) }
    }

    fun currentHasUnsaved() = editorsOf(screens.lastOrNull()).any { it.hasUnsaved }

    /** A save that is under way can't be taken back, so the user has to wait for the result */
    fun currentIsBusy() = screens.lastOrNull().let { screen -> screen == Screen.CreateRepositories && working || editorsOf(screen).any { it.saving } }

    fun editComment(ticket: String, comment: Comment) {
        commentEdits[ticket] = FormKey(DraftKind.COMMENT, RepoPaths.projectOf(ticket), ticket, comment.name.toString())
    }

    /** Throws away a form with its draft */
    fun drop(key: FormKey) {
        editors -= key
        if (commentEdits[key.id] == key) commentEdits -= key.id
        removeDraft(key)
    }

    /** A form, or null while its values aren't loaded or if it's about something that doesn't exist */
    fun editor(key: FormKey): Editor? {
        val saved = Editor.savedValues(key, data ?: return null) ?: return null
        editors[key]?.let { return it }
        // a new thing always has a form until it's created
        if (key.isNew && key.kind != DraftKind.NEW_COMMENT) return null
        return Editor(key, Form(saved)).also(::add)
    }

    // Drafts

    private fun storeSoon() {
        storing?.cancel()
        storing = viewModelScope.launch {
            delay(STORE_DELAY)
            storeDrafts()
        }
    }

    /** Also runs when the app goes to the background, because Android may close it then */
    fun storeDrafts() {
        // a form that is being saved was stored before, and stores itself again if necessary
        for (editor in editors.values.toList()) if (!editor.saving) {
            if (editor.hasUnsaved) store(editor) else removeDraft(editor.key)
        }
    }

    private fun store(editor: Editor) = synchronized(storedDrafts) {
        val draft = editor.toDraft()
        if (storedDrafts[editor.key] == draft) return@synchronized
        app.storage.putDraft(service?.account ?: return@synchronized, draft)
        storedDrafts[editor.key] = draft
    }

    private fun removeDraft(key: FormKey) = synchronized(storedDrafts) {
        val draft = storedDrafts.remove(key) ?: return@synchronized
        service?.let { app.storage.removeDraft(it.account, draft.key) }
    }

    // Saving forms

    fun save(editor: Editor) = save(editor, Answers())

    private fun save(editor: Editor, answers: Answers, evenIfRemoved: Boolean = false) {
        val key = editor.key
        val form = editor.form
        submit(editor, answers) { current ->
            val project = current.project(key.project)
            when (key.kind) {
                DraftKind.NEW_PROJECT -> {
                    val new = form.value(KEY)
                    current.tracker.createProject(newItem(editor), new, form.value(RepoPaths.NAME));
                    { finish(editor, Screen.ProjectHome(new)) }
                }
                DraftKind.NEW_TICKET -> {
                    val ticket = editor.newTicket()
                    ticket.beforeSending = { store(editor) }
                    // The user may have chosen another type after filling in a field. Removed fields stay, so that the user is told.
                    val fields = current.repository.version.value?.project(key.project)?.fields.orEmpty()
                        .filter { ticket.type in it.usedBy }.map { "${RepoPaths.FIELDS}/${it.id}" }
                    val values = form.values.filterKeys { name -> !name.startsWith("${RepoPaths.FIELDS}/") || name in fields }
                    val id = current.tracker.createTicket(ticket, values, answers);
                    {
                        finish(editor, Screen.Edit(FormKey.ticket(id)))
                        message = UiText(R.string.ticket_created, id)
                    }
                }
                DraftKind.NEW_SPRINT -> {
                    project.createSprint(newItem(editor), form.values);
                    { finish(editor, null) }
                }
                DraftKind.NEW_COMMENT -> {
                    val comment = editor.newComment()
                    comment.beforeSending = { store(editor) }
                    current.tracker.addComment(comment, form.value(RepoPaths.TEXT));
                    { drop(key) }
                }
                DraftKind.NEW_COLUMN -> {
                    project.addColumn(newItem(editor), form.value(RepoPaths.NAME));
                    { finish(editor, null) }
                }
                DraftKind.NEW_FIELD -> {
                    val type = FieldType.of(form.value(RepoPaths.TYPE)) ?: throw UserError(R.string.error_field_type)
                    val usedBy = TicketType.entries.filter { form.value("${RepoPaths.USED_BY}/${it.id}") == Folder.YES }.toSet()
                    val options = form.value(RepoPaths.OPTIONS).lines().map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
                    project.addField(newItem(editor), form.value(RepoPaths.NAME), type, usedBy, options, evenIfRemoved);
                    { finish(editor, null) }
                }
                DraftKind.TICKET -> saved(editor, current.tracker.saveTicket(key.id, form.values, form.base, answers))
                DraftKind.PROJECT -> saved(editor, project.rename(form.value(RepoPaths.NAME), form.base[RepoPaths.NAME] ?: form.saved[RepoPaths.NAME].blob))
                DraftKind.FIELD -> saved(editor, project.saveField(key.id, form.values, form.base))
                DraftKind.COLUMN -> {
                    project.renameColumn(key.id, form.value(RepoPaths.NAME), form.base[RepoPaths.NAME] ?: form.saved[RepoPaths.NAME].blob);
                    { finish(editor, null) }
                }
                DraftKind.SPRINT -> {
                    project.saveSprint(key.id, form.values, form.base);
                    { finish(editor, null) }
                }
                DraftKind.COMMENT -> {
                    val name = data?.ticket(key.id)?.comments?.firstOrNull { it.name.toString() == key.comment }?.name ?: throw UserError(R.string.error_gone)
                    val text = form.value(RepoPaths.TEXT)
                    if (text.isBlank()) throw UserError(R.string.error_empty_comment)
                    current.tracker.editComment(key.id, name, text, form.base[RepoPaths.TEXT] ?: form.saved[RepoPaths.TEXT].blob);
                    { drop(key) }
                }
            }
        }
    }

    private fun newItem(editor: Editor) = editor.newItem().also { it.beforeSending = { store(editor) } }

    /** The form stays open with the new values */
    private fun saved(editor: Editor, version: Version): () -> Unit = {
        editor.form = Form(Editor.savedValues(editor.key, version) ?: editor.form.saved)
        removeDraft(editor.key)
        message = UiText(R.string.saved)
    }

    /** Closes a form after saving */
    private fun finish(editor: Editor, next: Screen?) {
        drop(editor.key)
        val index = screens.lastIndexOf(Screen.Edit(editor.key))
        if (index < 0) return
        if (next == null) screens.removeAt(index) else screens[index] = next
    }

    /** [block] doesn't run on the main thread. It returns what to do there if it worked. */
    private fun submit(editor: Editor, answers: Answers, isQuick: Boolean = false, block: suspend (Service) -> () -> Unit) {
        val current = service ?: return
        if (editor.saving) return
        if (!isQuick && editor.hasUnsaved) store(editor)
        editor.saving = true
        editor.problems = emptyMap()
        viewModelScope.launch {
            try {
                editor.failure = failureOf {
                    try {
                        withContext(Dispatchers.Default) { block(current) }.invoke()
                    } catch (e: ConflictError) {
                        if (editor.key.isNew) openCreated(editor, e.newest)
                        throw e
                    } catch (e: InvalidError) {
                        editor.problems = e.problems.mapKeys { Editor.nameOf(editor.key.kind, it.key) }
                        throw e
                    } catch (e: NotAdminError) {
                        checkAccess(current)
                        throw e
                    } catch (e: UnknownOutcomeError) {
                        editor.typeIsFixed = true
                        throw e
                    } catch (e: OpenChildrenQuestion) {
                        ask(e, editor, isQuick)
                    } catch (e: ClosedParentQuestion) {
                        ask(e, editor, isQuick)
                    } catch (e: RemovedFieldQuestion) {
                        questions += Question(
                            e, onCancel = {}, onAddAnyway = { save(editor, answers, evenIfRemoved = true) },
                            onRestore = { restoreField(editor, e.removed.id) },
                        )
                    }
                }
            } finally {
                editor.saving = false
                // versions that arrived during the save were not shown in the form
                current.repository.version.value?.let { update(editor, it) }
                storeSoon()
            }
        }
    }

    private fun ask(about: UserError, editor: Editor, isQuick: Boolean) {
        questions += Question(
            about,
            onCancel = {
                if (isQuick) quickEdits -= editor.key.id
                // cancelling also takes back that the parent was closed
                else if (about is OpenChildrenQuestion && !editor.key.isNew) editor.undo(RepoPaths.STATUS)
            },
            onAnswer = { answers -> if (isQuick) submitQuick(editor, answers) else save(editor, answers) },
        )
    }

    /** Returns false if it was closed already, by the first of two quick taps */
    fun closeQuestion(question: Question) = questions.remove(question)

    /**
     * An earlier attempt to create this worked after all, and then somebody else changed it. The user goes on in the
     * form of what exists now, where the conflicts are shown.
     */
    private fun openCreated(editor: Editor, newest: Version) {
        val id = editor.created?.id ?: return
        val project = newest.project(if (editor.key.kind == DraftKind.NEW_PROJECT) editor.form.value(KEY) else editor.key.project) ?: return
        val (key, sent) = when (editor.key.kind) {
            DraftKind.NEW_TICKET -> FormKey.ticket(project.tickets.values.firstOrNull { it.created.id == id }?.id ?: return) to editor.newTicket().sent
            DraftKind.NEW_PROJECT -> FormKey(DraftKind.PROJECT, project.key, "") to editor.newItem().sent
            DraftKind.NEW_COLUMN -> FormKey(DraftKind.COLUMN, project.key, id) to editor.newItem().sent
            DraftKind.NEW_FIELD -> FormKey(DraftKind.FIELD, project.key, id) to editor.newItem().sent
            DraftKind.NEW_SPRINT -> FormKey(DraftKind.SPRINT, project.key, id) to editor.newItem().sent
            else -> return
        }
        val saved = Editor.savedValues(key, newest) ?: return
        // the key of a project, and the type and options of a field, can't be changed in these forms
        val values = when (key.kind) {
            DraftKind.PROJECT, DraftKind.FIELD -> editor.form.values.filterKeys { it == RepoPaths.NAME || it.startsWith("${RepoPaths.USED_BY}/") }
            else -> editor.form.values
        }
        val form = Form(saved, values, baseOfRetry(newest, key.folder!!, values.keys, sent), editor.form.previous).withSaved(saved)
        finish(editor, if (key.kind == DraftKind.PROJECT) Screen.ProjectSettings(key.project) else Screen.Edit(key))
        add(Editor(key, Form(saved)).also { it.form = form; it.failure = UiText(R.string.save_conflict) })
    }

    // Moves of cards

    /**
     * Saves one value of a ticket at once. [seen] is what the user saw when starting the change, not the newest
     * version, otherwise a change that arrived in between would be overwritten without a conflict. If saving fails,
     * the move stays visible on the ticket's card.
     */
    fun quickEdit(seen: Seen, name: String, value: String) {
        val id = seen.ticket.id
        if (quickEdits[id] != null) return
        val key = FormKey.ticket(id)
        val editor = Editor(key, Form(Editor.savedValues(key, seen.version) ?: return))
        editor.edit(name, value)
        if (!editor.hasUnsaved) return
        quickEdits[id] = editor
        submitQuick(editor, Answers())
    }

    fun retryQuick(id: String) {
        quickEdits[id]?.let { submitQuick(it, Answers()) }
    }

    /** Drops the user's change and shows the saved value */
    fun dropQuick(id: String) {
        if (quickEdits[id]?.saving == false) quickEdits -= id
    }

    private fun submitQuick(editor: Editor, answers: Answers) = submit(editor, answers, isQuick = true) { current ->
        current.tracker.saveTicket(editor.key.id, editor.form.values, editor.form.base, answers);
        { quickEdits -= editor.key.id }
    }

    // Other changes that are saved at once

    fun startSprint(project: String, id: String) = act { it.project(project).startSprint(id) }
    fun stopSprint(project: String, id: String) = act { it.project(project).stopSprint(id) }
    fun reopenSprint(project: String, id: String) = act { it.project(project).reopenSprint(id) }
    fun hideSprint(project: String, id: String, hidden: Boolean, seen: Version) = act { it.project(project).hideSprint(id, hidden, seen) }
    fun completeSprint(project: String, id: String, target: String?) = act {
        // everybody may move the tickets, so somebody who isn't an admin anymore would only get the first half done
        val settings = it.account.settings
        if (it.api.repo(settings.owner, settings.name)?.canWrite == false) throw NotAdminError()
        it.project(project).completeSprint(id, target)
    }
    fun deleteComment(ticket: String, comment: Comment, seen: Version) =
        act { it.tracker.editComment(ticket, comment.name, "", seen.blob(RepoPaths.comment(ticket, comment.name))) }

    fun hideColumn(project: String, id: String, hidden: Boolean, seen: Version) = act { it.project(project).hideColumn(id, hidden, seen) }
    fun orderColumns(project: String, ids: List<String>, seen: Version) = act { it.project(project).orderColumns(ids, seen) }
    fun hideField(project: String, id: String, hidden: Boolean, seen: Version) = act { it.project(project).hideField(id, hidden, seen) }
    fun orderFields(project: String, ids: List<String>, seen: Version) = act { it.project(project).orderFields(ids, seen) }

    /** [warned] is whether the user saw that texts of tickets become public. It's null if none are copied. */
    fun convertField(project: String, id: String, to: FieldType, seen: Version, warned: Boolean?) = act {
        if (warned != null) requirePrivateOr(warned, it)
        it.project(project).convertField(id, to, seen)
    }
    fun addOption(project: String, field: String, text: String, onDone: () -> Unit) = act(onDone) { it.project(project).addOption(field, text) }
    fun hideOption(project: String, field: String, text: String, hidden: Boolean, seen: Version) =
        act { it.project(project).hideOption(field, text, hidden, seen) }

    /** For a text that only tickets have. [warned] is whether the user saw that it becomes public. */
    fun hideText(project: String, field: String, text: String, seen: Version, warned: Boolean) = act {
        requirePrivateOr(warned, it)
        it.project(project).hideOption(field, text, true, seen)
    }

    private fun restoreField(editor: Editor, removed: String) {
        val seen = data ?: return
        act({ finish(editor, null) }) { it.project(editor.key.project).hideField(removed, false, seen) }
    }

    /** The user sees the warning that these files were changed without the app */
    fun damageShown(paths: List<String>, seen: Version) {
        service?.repository?.damageShown(paths, seen)
    }

    private fun act(onDone: () -> Unit = {}, block: suspend (Service) -> Unit) = work({ message = it }) {
        val current = service ?: return@work
        try {
            withContext(Dispatchers.Default) { block(current) }
        } catch (e: NotAdminError) {
            checkAccess(current)
            throw e
        }
        onDone()
    }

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
        /** The key of a new project, which isn't stored in a file */
        const val KEY = "key"
        private const val STORE_DELAY = 500L
        private const val ACCESS_RETRY_DELAY = 60_000L

        /** Runs [block] and explains what went wrong, if anything */
        suspend fun failureOf(block: suspend () -> Unit): UiText? = try {
            block()
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: HalfCompletedError) {
            UiText(e.text.id, failureOf { throw e.cause } ?: "")
        } catch (e: UserError) {
            e.text
        } catch (e: ApiException) {
            val retryAt = e.retryAt
            when {
                // the next full minute, because seconds aren't shown
                retryAt != null -> UiText(
                    R.string.error_rate_limit,
                    DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).format(retryAt.plusSeconds(59).atZone(ZoneId.systemDefault())),
                )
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
