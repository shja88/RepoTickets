package com.just4apps.tickets.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.just4apps.tickets.R
import com.just4apps.tickets.model.UiText
import com.just4apps.tickets.repo.Comment
import com.just4apps.tickets.repo.DraftKind
import com.just4apps.tickets.repo.Project
import com.just4apps.tickets.repo.RepoPaths
import com.just4apps.tickets.repo.Ticket
import com.just4apps.tickets.repo.TicketType
import com.just4apps.tickets.repo.Version

@Composable
fun NewTicketScreen(model: AppViewModel, key: FormKey) = FormScreen(model, key, stringResource(R.string.new_ticket)) { data, editor ->
    val project = data.project(key.project)
    val type = editor.type
    if (project == null || type == null) {
        Text(stringResource(R.string.error_gone))
        return@FormScreen
    }
    val label = stringResource(R.string.field_type)
    Choice(
        label, stringResource(type.label), TicketType.entries.map { it.id to stringResource(it.label) }, !editor.saving && !editor.typeIsFixed,
        Modifier.fillMaxWidth().padding(8.dp).testTag("input-type"),
    ) { id -> TicketType.of(id)?.let { model.changeType(editor, project, it) } }
    TicketFields(model, project, editor, type, null)
}

@Composable
fun TicketScreen(model: AppViewModel, key: FormKey) {
    val editor = model.editor(key)
    AppScaffold(
        model, key.id,
        actions = { IconAction(R.drawable.ic_refresh, R.string.refresh, onClick = model::refresh) },
        bottomBar = { if (editor != null) SaveBar(editor, model.data?.project(key.project)) { model.save(editor) } },
    ) {
        WithData(model) { data ->
            val project = data.project(key.project)
            val ticket = project?.tickets?.get(key.id)
            if (editor == null || project == null || ticket == null) CenteredText(stringResource(R.string.error_gone))
            else Form {
                Row { TypeTag(ticket.type) }
                Damages(model, data, project, ticket.damaged)
                TicketFields(model, project, editor, ticket.type, ticket)
                Text(stringResource(R.string.created_by, ticket.created.user, formatTime(ticket.created.time)), style = MaterialTheme.typography.bodySmall)
                Children(model, data, project, ticket)
                Comments(model, data, ticket)
            }
        }
    }
}

@Composable
private fun TicketFields(model: AppViewModel, project: Project, editor: Editor, type: TicketType, saved: Ticket?) {
    val none = "" to stringResource(R.string.none)
    val form = editor.form
    TextFormField(editor, RepoPaths.NAME)
    // a new ticket is in "to-do" if the user doesn't choose anything else
    val status = form.value(RepoPaths.STATUS)
    val columns = project.columns.filter { !it.hidden || it.id == status }.map { it.id to it.name }
    ChoiceFormField(editor, RepoPaths.STATUS, columns)
    val users = model.collaborators
    ChoiceFormField(
        editor, RepoPaths.ASSIGNEE, listOf(none) + users.orEmpty().map { it to it },
        onOpen = model::loadCollaborators,
        footer = model.collaboratorsFailure?.show() ?: if (users == null) stringResource(R.string.loading) else null,
    )
    if (type != TicketType.MILESTONE || editor.needsAttention(RepoPaths.PARENT)) {
        val parents = project.tickets.values.filter { it.type.canContain(type) && it.id != saved?.id }
        val current = project.tickets[form.value(RepoPaths.PARENT)]?.takeIf { it !in parents }
        val options = (listOfNotNull(current) + parents).map { it.id to "${it.id} ${it.name}" }
        SearchFormField(editor, RepoPaths.PARENT, if (type.needsParent) options else listOf(none) + options)
    }
    if (type.hasSprint || editor.needsAttention(RepoPaths.SPRINT)) {
        val now = form.value(RepoPaths.SPRINT)
        val sprints = project.sprints.filter { it.isOpen || it.id == now }
            .map { it.id to if (it.isOpen) it.name else "${it.name} (${stringResource(it.stateLabel(project))})" }
        ChoiceFormField(editor, RepoPaths.SPRINT, listOf(none) + sprints)
    }
    TextFormField(editor, RepoPaths.DESCRIPTION, lines = 4)
    val used = project.fieldsOf(type)
    used.forEach { AddedFormField(editor, project, it) }
    // Somebody may have removed a field that the user changed. A new ticket can also have values for another type, which aren't saved.
    project.fields.filter { it !in used && (saved != null || type in it.usedBy) && editor.needsAttention("${RepoPaths.FIELDS}/${it.id}") }
        .forEach { AddedFormField(editor, project, it) }
}

@Composable
private fun Children(model: AppViewModel, data: Version, project: Project, ticket: Ticket) {
    val types = TicketType.entries.filter { ticket.type.canContain(it) }
    val children = project.childrenOf(ticket.id)
    if (types.isEmpty() && children.isEmpty()) return
    val title = if (ticket.type == TicketType.MILESTONE) R.string.milestone_tickets else R.string.steps
    HorizontalDivider()
    Text(stringResource(title, children.count(project::isClosed), children.size), style = MaterialTheme.typography.titleMedium)
    Row {
        types.forEach { type ->
            TextButton({ model.openNew(DraftKind.NEW_TICKET, project.key, type, mapOf(RepoPaths.PARENT to ticket.id)) }) {
                Text(stringResource(R.string.add_type, stringResource(type.label)))
            }
        }
    }
    children.forEach { TicketCard(model, data, project, it) }
}

@Composable
private fun Comments(model: AppViewModel, data: Version, ticket: Ticket) {
    var deleting by remember { mutableStateOf<Pair<Comment, Version>?>(null) }
    val warning = MaterialTheme.colorScheme.error
    HorizontalDivider()
    Text(stringResource(R.string.comments), style = MaterialTheme.typography.titleMedium)
    ticket.comments.forEach { comment ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(comment.name.user, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
            val time = formatTime(comment.name.time.toString())
            Text(
                if (comment.edited == null || comment.deleted) time else stringResource(R.string.edited, time),
                Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.bodySmall,
            )
            if (comment.name.user.equals(model.account?.login, ignoreCase = true) && !comment.deleted) {
                TextButton({ model.editComment(ticket.id, comment) }) { Text(stringResource(R.string.edit)) }
                TextButton({ deleting = comment to data }, enabled = !model.working) { Text(stringResource(R.string.delete)) }
            }
        }
        if (comment.deleted) Text(stringResource(R.string.deleted), style = MaterialTheme.typography.bodySmall)
        else SelectionContainer { Text(comment.text) }
        if (!comment.valid) Text(stringResource(if (comment.tooLarge) R.string.too_large_comment else R.string.damaged_comment), color = warning, style = MaterialTheme.typography.bodySmall)
        HorizontalDivider()
    }
    model.editor(FormKey.newComment(ticket.id))?.let { NewComment(model, it) }
    model.commentEdits[ticket.id]?.let { key -> model.editor(key)?.let { CommentDialog(model, it) } }
    deleting?.let { (comment, seen) ->
        ConfirmDialog(stringResource(R.string.delete_comment_question), stringResource(R.string.delete), !model.working, onDismiss = { deleting = null }) {
            model.deleteComment(ticket.id, comment, seen)
        }
    }
}

@Composable
private fun NewComment(model: AppViewModel, editor: Editor) {
    OutlinedTextField(
        editor.form.value(RepoPaths.TEXT), { editor.edit(RepoPaths.TEXT, it) }, Modifier.fillMaxWidth().testTag("comment"),
        readOnly = editor.saving, label = { Text(stringResource(R.string.add_comment)) }, minLines = 2, maxLines = MAX_LINES,
    )
    editor.failure?.let { Failure(it) }
    Button({ model.save(editor) }, Modifier.testTag("post"), enabled = editor.form.value(RepoPaths.TEXT).isNotBlank() && !editor.saving) {
        Text(stringResource(R.string.post))
    }
}

@Composable
private fun Failure(failure: UiText) = Column {
    Text(failureTitle(failure), color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
    Text(failure.show(), color = MaterialTheme.colorScheme.error)
}

@Composable
private fun CommentDialog(model: AppViewModel, editor: Editor) {
    var confirm by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = {}, // a tap outside must not lose the text
        text = {
            Column {
                if (confirm) Text(stringResource(R.string.discard_question))
                else {
                    TextFormField(editor, RepoPaths.TEXT, lines = 3)
                    editor.failure?.let { Failure(it) }
                }
            }
        },
        confirmButton = {
            if (confirm) TextButton({ model.drop(editor.key) }) { Text(stringResource(R.string.discard)) }
            else TextButton({ model.save(editor) }, Modifier.testTag("save-comment"), enabled = !editor.saving && editor.form.conflicts.isEmpty() && editor.form.values.isNotEmpty()) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = {
            TextButton({
                when {
                    confirm -> confirm = false
                    editor.hasUnsaved -> confirm = true
                    else -> model.drop(editor.key)
                }
            }, enabled = !editor.saving) { Text(stringResource(R.string.cancel)) }
        },
    )
}
