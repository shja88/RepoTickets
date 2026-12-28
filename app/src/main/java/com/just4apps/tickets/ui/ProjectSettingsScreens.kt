package com.just4apps.tickets.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.just4apps.tickets.R
import com.just4apps.tickets.repo.DraftKind
import com.just4apps.tickets.repo.Field
import com.just4apps.tickets.repo.FieldType
import com.just4apps.tickets.repo.Project
import com.just4apps.tickets.repo.RepoPaths
import com.just4apps.tickets.repo.TicketType
import com.just4apps.tickets.repo.Version

@Composable
fun ProjectSettingsScreen(model: AppViewModel, project: String) =
    FormScreen(model, FormKey(DraftKind.PROJECT, project, ""), stringResource(R.string.project_settings)) { data, editor ->
        val current = data.project(project) ?: return@FormScreen
        Damages(model, data, current, current.damaged.filter { "/${RepoPaths.SPRINTS}/" !in it })
        TextFormField(editor, RepoPaths.NAME)
        HorizontalDivider()
        Columns(model, data, current)
        HorizontalDivider()
        Fields(model, data, current)
    }

@Composable
private fun SectionHeader(title: Int, help: Int, add: Int, enabled: Boolean, onAdd: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(title), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        TextButton(onAdd, enabled = enabled) { Text(stringResource(add)) }
    }
    Text(stringResource(help), style = MaterialTheme.typography.bodySmall)
}

private fun <T> List<T>.swap(a: Int, b: Int) = toMutableList().also { it[a] = this[b]; it[b] = this[a] }

@Composable
private fun Columns(model: AppViewModel, data: Version, project: Project) {
    val ready = !model.working && model.isAdmin
    SectionHeader(R.string.columns, R.string.columns_help, R.string.new_column, model.isAdmin) { model.openNew(DraftKind.NEW_COLUMN, project.key) }
    val ids = project.columns.map { it.id }
    project.columns.forEachIndexed { index, column ->
        Row(Modifier.testTag("settings-column-${column.id}"), verticalAlignment = Alignment.CenterVertically) {
            Text(column.name, Modifier.weight(1f), textDecoration = TextDecoration.LineThrough.takeIf { column.hidden })
            if (column.canBeHidden) {
                TextButton({ model.hideColumn(project.key, column.id, !column.hidden, data) }, enabled = ready) {
                    Text(stringResource(if (column.hidden) R.string.show else R.string.hide))
                }
            }
            TextButton({ model.open(Screen.Edit(FormKey(DraftKind.COLUMN, project.key, column.id))) }) { Text(stringResource(R.string.rename)) }
            IconAction(R.drawable.ic_up, R.string.move_up, ready && index > 0) { model.orderColumns(project.key, ids.swap(index, index - 1), data) }
            IconAction(R.drawable.ic_down, R.string.move_down, ready && index < ids.lastIndex) { model.orderColumns(project.key, ids.swap(index, index + 1), data) }
        }
    }
}

@Composable
private fun Fields(model: AppViewModel, data: Version, project: Project) {
    val ready = !model.working && model.isAdmin
    SectionHeader(R.string.added_fields, R.string.added_fields_help, R.string.new_field, model.isAdmin) { model.openNew(DraftKind.NEW_FIELD, project.key) }
    val (removed, shown) = project.fields.partition { it.hidden }
    val ids = shown.map { it.id }
    shown.forEachIndexed { index, field ->
        Row(Modifier.testTag("field-row-${field.id}"), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(field.name)
                Text(describe(field), style = MaterialTheme.typography.bodySmall)
            }
            TextButton({ model.open(Screen.Edit(FormKey(DraftKind.FIELD, project.key, field.id))) }) { Text(stringResource(R.string.edit)) }
            IconAction(R.drawable.ic_up, R.string.move_up, ready && index > 0) { model.orderFields(project.key, ids.swap(index, index - 1), data) }
            IconAction(R.drawable.ic_down, R.string.move_down, ready && index < ids.lastIndex) { model.orderFields(project.key, ids.swap(index, index + 1), data) }
        }
    }
    if (removed.isNotEmpty()) Text(stringResource(R.string.removed_fields), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall)
    removed.forEach { field ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(field.name, Modifier.weight(1f))
            TextButton({ model.hideField(project.key, field.id, false, data) }, enabled = ready) { Text(stringResource(R.string.restore)) }
        }
    }
}

@Composable
private fun describe(field: Field): String {
    val type = field.type?.let { stringResource(it.label) } ?: stringResource(R.string.error_field_newer)
    val used = TicketType.entries.filter { it in field.usedBy }.map { stringResource(it.label) }
    return "$type · ${used.joinToString(", ")}"
}

@Composable
fun ColumnScreen(model: AppViewModel, key: FormKey) =
    FormScreen(model, key, stringResource(if (key.isNew) R.string.new_column else R.string.rename_column)) { _, editor -> TextFormField(editor, RepoPaths.NAME) }

@Composable
private fun UsedBy(editor: Editor) {
    Text(stringResource(R.string.used_by), style = MaterialTheme.typography.titleSmall)
    TicketType.entries.forEach { FlagFormField(editor, "${RepoPaths.USED_BY}/${it.id}", stringResource(it.label)) }
}

@Composable
fun NewFieldScreen(model: AppViewModel, key: FormKey) = FormScreen(model, key, stringResource(R.string.new_field)) { _, editor ->
    TextFormField(editor, RepoPaths.NAME)
    ChoiceFormField(editor, RepoPaths.TYPE, FieldType.entries.map { it.id to stringResource(it.label) })
    if (FieldType.of(editor.form.value(RepoPaths.TYPE))?.hasOptions == true) {
        TextFormField(editor, RepoPaths.OPTIONS, lines = 3, help = stringResource(R.string.options_help))
    }
    UsedBy(editor)
}

@Composable
fun FieldScreen(model: AppViewModel, key: FormKey) = FormScreen(model, key, stringResource(R.string.edit_field)) { data, editor ->
    val project = data.project(key.project)
    val field = project?.fields?.firstOrNull { it.id == key.id } ?: return@FormScreen
    val ready = !model.working && model.isAdmin
    if (field.hidden) Text(stringResource(R.string.error_field_gone), color = MaterialTheme.colorScheme.error)
    TextFormField(editor, RepoPaths.NAME)
    UsedBy(editor)
    HorizontalDivider()
    ConvertField(model, data, key.project, field)
    if (field.type?.hasOptions == true) Options(model, data, project, field)
    HorizontalDivider()
    var removing by remember { mutableStateOf<Version?>(null) }
    if (field.hidden) TextButton({ model.hideField(key.project, field.id, false, data) }, enabled = ready) { Text(stringResource(R.string.restore)) }
    else TextButton({ removing = data }, enabled = ready) { Text(stringResource(R.string.remove_field)) }
    removing?.let { seen ->
        ConfirmDialog(stringResource(R.string.remove_field_question, field.name), stringResource(R.string.remove), ready, onDismiss = { removing = null }) {
            model.hideField(key.project, field.id, true, seen)
        }
    }
}

@Composable
private fun ConvertField(model: AppViewModel, data: Version, project: String, field: Field) {
    val type = field.type ?: return
    // what the user looked at when choosing the type
    var converting by remember { mutableStateOf<Pair<FieldType, Version>?>(null) }
    Text(stringResource(R.string.type_is, stringResource(type.label)))
    if (type.conversions.isEmpty()) return
    Choice(
        stringResource(R.string.convert_to), "", type.conversions.map { it.id to stringResource(it.label) }, !model.working && model.isAdmin,
        Modifier.fillMaxWidth().testTag("convert"),
    ) { id -> FieldType.of(id)?.let { converting = it to data } }
    converting?.let { (to, seen) ->
        val text = if (type in to.conversions) R.string.convert_question else R.string.convert_question_final
        val question = listOfNotNull(
            stringResource(text, field.name, stringResource(to.label)),
            // texts from the private tickets are copied to the settings
            R.string.convert_free_question.takeIf { copiesTexts(type, to) }?.let { stringResource(it) },
        ).joinToString("\n\n")
        val warning = if (copiesTexts(type, to) && model.settingsArePublic) stringResource(R.string.convert_free_public) else null
        ConfirmDialog(question, stringResource(R.string.convert), !model.working, warning, { converting = null }) {
            model.convertField(project, field.id, to, seen, (warning != null).takeIf { copiesTexts(type, to) })
        }
    }
}

/** Admins can hide these too, for example after a typing error */
@Composable
private fun TextsInTickets(model: AppViewModel, data: Version, project: Project, field: Field, ready: Boolean) {
    val texts = remember(project, field) { project.textsOnlyInTickets(field) }
    var hiding by remember { mutableStateOf<Pair<String, Version>?>(null) }
    if (texts.isNotEmpty()) Text(stringResource(R.string.texts_in_tickets), style = MaterialTheme.typography.titleSmall)
    texts.forEach { text ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(text, Modifier.weight(1f))
            TextButton({ hiding = text to data }, Modifier.testTag("hide-text-$text"), enabled = ready) { Text(stringResource(R.string.hide)) }
        }
    }
    hiding?.let { (text, seen) ->
        val warning = if (model.settingsArePublic) stringResource(R.string.hide_text_public) else null
        ConfirmDialog(stringResource(R.string.hide_text_question, text), stringResource(R.string.hide), ready, warning, { hiding = null }) {
            model.hideText(project.key, field.id, text, seen, warning != null)
        }
    }
}

private fun copiesTexts(from: FieldType, to: FieldType) = from == FieldType.FREE_OPTIONS && to.hasOptions

@Composable
private fun Options(model: AppViewModel, data: Version, project: Project, field: Field) {
    var adding by rememberSaveable { mutableStateOf("") }
    val ready = !model.working && model.isAdmin
    Text(stringResource(R.string.field_options), style = MaterialTheme.typography.titleSmall)
    field.options.forEach { option ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(option.text, Modifier.weight(1f), textDecoration = TextDecoration.LineThrough.takeIf { option.hidden })
            TextButton({ model.hideOption(project.key, field.id, option.text, !option.hidden, data) }, enabled = ready) {
                Text(stringResource(if (option.hidden) R.string.show else R.string.hide))
            }
        }
    }
    if (field.type == FieldType.FREE_OPTIONS) TextsInTickets(model, data, project, field, ready)
    OutlinedTextField(
        adding, { adding = it }, Modifier.fillMaxWidth().testTag("new-option"), singleLine = true, label = { Text(stringResource(R.string.new_option)) },
        trailingIcon = {
            IconAction(R.drawable.ic_add, R.string.new_option, ready && adding.isNotBlank()) { model.addOption(project.key, field.id, adding) { adding = "" } }
        },
    )
}
