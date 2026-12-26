package com.just4apps.tickets.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.just4apps.tickets.R
import com.just4apps.tickets.data.CommitInfo
import com.just4apps.tickets.data.GitHubApi
import com.just4apps.tickets.model.Comment
import com.just4apps.tickets.model.Describe
import com.just4apps.tickets.model.F
import com.just4apps.tickets.model.Paths
import com.just4apps.tickets.model.Priority
import com.just4apps.tickets.model.Rules
import com.just4apps.tickets.model.Snapshot
import com.just4apps.tickets.model.SprintState
import com.just4apps.tickets.model.Ticket
import com.just4apps.tickets.model.TicketType
import com.just4apps.tickets.model.UiText
import com.just4apps.tickets.model.field
import com.just4apps.tickets.model.strings
import com.just4apps.tickets.model.stringsValue
import com.just4apps.tickets.model.text
import kotlinx.coroutines.launch

@Composable
fun NewTicketScreen(model: AppViewModel, screen: Screen.NewTicket) {
    val editor = model.editor(screen)
    AppScaffold(
        model, stringResource(R.string.new_ticket),
        bottomBar = { if (editor != null) SaveBar(editor, isNew = true) { model.createTicket(screen, editor) } },
    ) {
        WithData(model) { data -> if (editor != null) Form { TicketFields(model, data, editor, screen.project, null) } }
    }
}

@Composable
fun TicketScreen(model: AppViewModel, screen: Screen.EditTicket) {
    val editor = model.editor(screen)
    val saved = model.data?.tickets?.get(screen.key)
    AppScaffold(
        model, screen.key,
        actions = {
            IconAction(R.drawable.ic_refresh, R.string.refresh, onClick = model::refresh)
            if (saved != null) TicketMenu(model, saved)
        },
        bottomBar = { if (editor != null) SaveBar(editor, isNew = false) { model.save(editor) } },
    ) {
        WithData(model) { data ->
            LaunchedEffect(data.commit) { model.ticketSeen(screen.key, data.commit) }
            if (editor == null || saved == null) CenteredText(stringResource(R.string.error_gone))
            else Form {
                if (saved.archived) Text(stringResource(R.string.is_archived), color = MaterialTheme.colorScheme.error)
                TicketFields(model, data, editor, saved.project, saved)
                Text(stringResource(R.string.reported_by, saved.reporter.orEmpty(), formatTime(saved.doc.text(F.CREATED_AT))), style = MaterialTheme.typography.bodySmall)
                Children(model, data, saved)
                Activity(model, data, editor, saved)
            }
        }
    }
}

@Composable
private fun TicketMenu(model: AppViewModel, ticket: Ticket) {
    var open by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    Box {
        IconAction(R.drawable.ic_more, R.string.more) { open = true }
        DropdownMenu(open, { open = false }) {
            if (ticket.archived) DropdownMenuItem({ Text(stringResource(R.string.restore)) }, { open = false; model.setArchived(ticket, false) }, enabled = !model.working)
            else DropdownMenuItem({ Text(stringResource(R.string.archive)) }, { open = false; confirm = true }, enabled = !model.working)
        }
    }
    if (confirm) {
        ConfirmDialog(stringResource(R.string.archive_question, ticket.key), stringResource(R.string.archive), !model.working, { confirm = false }) {
            model.setArchived(ticket, true)
        }
    }
}

@Composable
private fun TicketFields(model: AppViewModel, data: Snapshot, editor: Editor, projectKey: String, saved: Ticket?) {
    val draft = Ticket(saved?.key ?: "$projectKey-0", editor.session.draft)
    val none = "" to stringResource(R.string.none)
    TextFormField(editor, F.TITLE)
    ChoiceFormField(editor, F.TYPE, TicketType.entries.map { it.id to stringResource(it.label) })
    ChoiceFormField(editor, F.STATUS, data.project(projectKey)?.statuses.orEmpty().map { it.id to it.name })
    ChoiceFormField(editor, F.PRIORITY, Priority.entries.map { it.id to stringResource(it.label) })
    val users = model.collaborators
    ChoiceFormField(
        editor, F.ASSIGNEE, listOf(none) + users.orEmpty().map { it to it },
        onOpen = model::loadCollaborators,
        footer = model.collaboratorsFailure?.show() ?: if (users == null) stringResource(R.string.loading) else null,
    )
    if (draft.type != TicketType.EPIC || draft.parent != null || editor.needsAttention(F.PARENT)) {
        val parents = data.ticketsOf(projectKey)
            .filter { !it.archived && it.key != draft.key && Rules.canContain(it.type, draft.type) }
        val current = draft.parent?.let { data.tickets[it] }?.takeIf { it !in parents }
        SearchFormField(editor, F.PARENT, listOf(none) + (listOfNotNull(current) + parents).map { it.key to "${it.key} ${it.title}" })
    }
    if (draft.type.isStandard || editor.needsAttention(F.SPRINT)) {
        val sprints = data.sprintsOf(projectKey).filter { it.state != SprintState.COMPLETED || it.id == draft.sprint }
        ChoiceFormField(editor, F.SPRINT, listOf(none) + sprints.map { it.id to "${it.name} (${stringResource(it.state.label)})" })
    }
    TextFormField(editor, F.DESCRIPTION, lines = 4)
    LabelsField(editor)
    TextFormField(editor, F.POINTS, number = true)
    DateFormField(editor, F.DUE_DATE)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LabelsField(editor: Editor) = EditableField(editor, F.LABELS, { it.strings().joinToString(", ") }) { enabled ->
    val labels = editor.session.draft.field(F.LABELS).strings()
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        labels.forEach { label ->
            val remove = stringResource(R.string.remove_label, label)
            InputChip(
                selected = false, enabled = enabled, label = { Text(label) },
                onClick = { editor.edit(F.LABELS, stringsValue(labels - label)) },
                trailingIcon = { AppIcon(R.drawable.ic_close, remove) },
            )
        }
    }
    OutlinedTextField(
        editor.labelInput, { editor.labelInput = it }, Modifier.fillMaxWidth().testTag("input-labels"), readOnly = !enabled,
        label = { Text(stringResource(R.string.add_label)) }, singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { editor.addLabel() }),
        trailingIcon = { IconAction(R.drawable.ic_add, R.string.add_label, enabled && editor.labelInput.isNotBlank()) { editor.addLabel() } },
    )
}

@Composable
private fun Children(model: AppViewModel, data: Snapshot, ticket: Ticket) {
    if (ticket.type == TicketType.SUBTASK) return
    val children = data.childrenOf(ticket.key).filter { !it.archived }
    val title = if (ticket.type == TicketType.EPIC) R.string.epic_tickets else R.string.subtasks
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(title, children.count { data.isDone(it) }, children.size), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        TextButton({ model.open(Screen.NewTicket(ticket.project, ticket.key)) }) { Text(stringResource(R.string.add)) }
    }
    children.forEach { TicketCard(model, data, it) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Activity(model: AppViewModel, data: Snapshot, editor: Editor, ticket: Ticket) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    PrimaryTabRow(tab) {
        Tab(tab == 0, { tab = 0 }, text = { Text(stringResource(R.string.comments)) })
        Tab(tab == 1, { tab = 1 }, text = { Text(stringResource(R.string.history)) })
    }
    if (tab == 0) Comments(model, data, editor, ticket) else History(model, data, ticket)
}

@Composable
private fun Comments(model: AppViewModel, data: Snapshot, editor: Editor, ticket: Ticket) {
    var deleting by remember { mutableStateOf<Comment?>(null) }
    val comments = data.commentsOf(ticket.key)
    comments.forEach { comment ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(comment.author, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
            Text(formatTime(comment.createdAt), Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.bodySmall)
            if (comment.author.equals(model.account?.login, ignoreCase = true)) {
                TextButton({ model.editComment(ticket.key, comment) }) { Text(stringResource(R.string.edit)) }
                TextButton({ deleting = comment }, enabled = !model.working) { Text(stringResource(R.string.delete)) }
            }
        }
        SelectionContainer { Text(comment.body) }
        HorizontalDivider()
    }
    OutlinedTextField(
        editor.commentInput, { editor.commentInput = it }, Modifier.fillMaxWidth().testTag("comment"),
        readOnly = editor.posting, label = { Text(stringResource(R.string.add_comment)) }, minLines = 2,
    )
    Button({ model.addComment(ticket.key, editor) }, enabled = editor.commentInput.isNotBlank() && !model.working) {
        Text(stringResource(R.string.post))
    }
    model.commentEdit?.takeIf { it.first == ticket.key }?.let { CommentDialog(model, it.second, model::closeComment) }
    deleting?.let { comment ->
        ConfirmDialog(stringResource(R.string.delete_comment_question), stringResource(R.string.delete), !model.working, { deleting = null }) {
            model.deleteComment(ticket.key, comment.id)
        }
    }
}

@Composable
private fun CommentDialog(model: AppViewModel, editor: Editor, onDismiss: () -> Unit) = AlertDialog(
    onDismissRequest = {}, // a tap outside must not lose the text
    text = {
        Column {
            TextFormField(editor, F.BODY, lines = 3)
            editor.failure?.let {
                Text(failureTitle(it), color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                Text(it.show(), color = MaterialTheme.colorScheme.error)
            }
        }
    },
    confirmButton = {
        TextButton({ model.save(editor, onDismiss) }, enabled = !editor.saving && editor.session.conflicts.isEmpty()) {
            Text(stringResource(R.string.save))
        }
    },
    dismissButton = { TextButton(onDismiss, enabled = !editor.saving) { Text(stringResource(R.string.cancel)) } },
)

@Composable
private fun History(model: AppViewModel, data: Snapshot, ticket: Ticket) {
    var commits by remember { mutableStateOf<List<CommitInfo>>(emptyList()) }
    var failure by remember { mutableStateOf<UiText?>(null) }
    var loading by remember { mutableStateOf(true) }
    var more by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    suspend fun load(page: Int) {
        loading = true
        failure = AppViewModel.failureOf {
            val new = model.history(ticket.key, page)
            commits = if (page == 1) new else commits + new
            more = new.size == GitHubApi.PAGE
        }
        loading = false
    }

    LaunchedEffect(data.files[Paths.ticket(ticket.key)]) { load(1) }
    commits.forEach { commit ->
        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            Text("${commit.login ?: commit.authorName} · ${formatTime(commit.date)}", style = MaterialTheme.typography.labelMedium)
            Describe.historyLines(commit.message, ticket.key).forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }
        HorizontalDivider()
    }
    if (loading) Text(stringResource(R.string.loading))
    failure?.let { Text(it.show(), color = MaterialTheme.colorScheme.error) }
    if (!loading && (more || failure != null)) {
        TextButton({ scope.launch { load(commits.size / GitHubApi.PAGE + 1) } }) {
            Text(stringResource(if (failure != null) R.string.retry else R.string.load_more))
        }
    }
}
