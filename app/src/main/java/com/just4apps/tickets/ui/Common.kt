package com.just4apps.tickets.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.just4apps.tickets.R
import com.just4apps.tickets.model.UiText
import com.just4apps.tickets.repo.Field
import com.just4apps.tickets.repo.FieldType
import com.just4apps.tickets.repo.Folder
import com.just4apps.tickets.repo.Project
import com.just4apps.tickets.repo.RepoPaths
import com.just4apps.tickets.repo.TicketType
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val colors = if (isSystemInDarkTheme()) {
        darkColorScheme(
            primary = Color(0xFFA6C8FF), onPrimary = Color(0xFF00315F),
            primaryContainer = Color(0xFF004786), onPrimaryContainer = Color(0xFFD5E3FF),
            tertiary = Color(0xFFF5BD48), onTertiary = Color(0xFF412D00),
            tertiaryContainer = Color(0xFF5D4200), onTertiaryContainer = Color(0xFFFFDEA6),
        )
    } else {
        lightColorScheme(
            primary = Color(0xFF0B57A4), onPrimary = Color.White,
            primaryContainer = Color(0xFFD5E3FF), onPrimaryContainer = Color(0xFF001C3B),
            tertiary = Color(0xFF7B5800), onTertiary = Color.White,
            tertiaryContainer = Color(0xFFFFDEA6), onTertiaryContainer = Color(0xFF271900),
        )
    }
    MaterialTheme(colorScheme = colors, content = content)
}

@Composable
fun UiText.show(): String = stringResource(id, *args.map { if (it is UiText) it.show() else it }.toTypedArray())

@Composable
fun AppIcon(icon: Int, description: String?, modifier: Modifier = Modifier) =
    Icon(painterResource(icon), description, modifier.size(24.dp))

@Composable
fun IconAction(icon: Int, description: Int, enabled: Boolean = true, onClick: () -> Unit) =
    IconButton(onClick, enabled = enabled) { AppIcon(icon, stringResource(description)) }

@Composable
fun CenteredText(text: String, action: String? = null, onAction: () -> Unit = {}) = Column(
    Modifier.fillMaxSize().padding(32.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    horizontalAlignment = Alignment.CenterHorizontally,
) {
    Text(text, textAlign = TextAlign.Center)
    if (action != null) Button(onAction) { Text(action) }
}

@Composable
fun Loading() = Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }

/**
 * A warning that nobody should be able to overlook, so nothing else in the app looks like this. [content] is what else
 * is in the box.
 */
@Composable
fun WarningBox(title: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(modifier.fillMaxWidth(), RoundedCornerShape(12.dp), colors.errorContainer, colors.onErrorContainer, border = BorderStroke(4.dp, colors.error)) {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_warning), null, Modifier.size(48.dp), colors.error)
                Text(title, fontWeight = FontWeight.Black, style = MaterialTheme.typography.headlineSmall)
            }
            content()
        }
    }
}

@Composable
fun ConfirmDialog(text: String, confirm: String, enabled: Boolean = true, warning: String? = null, onDismiss: () -> Unit, onConfirm: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    text = {
        Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
            Text(text)
            if (warning != null) WarningBox(stringResource(R.string.public_title)) { Text(warning, fontWeight = FontWeight.Bold) }
        }
    },
    confirmButton = { TextButton({ onDismiss(); onConfirm() }, enabled = enabled) { Text(confirm) } },
    dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
)

// Names and formats

val TicketType.label
    get() = when (this) {
        TicketType.MILESTONE -> R.string.type_milestone
        TicketType.TASK -> R.string.type_task
        TicketType.BUG -> R.string.type_bug
        TicketType.STEP -> R.string.type_step
    }

val TicketType.color
    get() = when (this) {
        TicketType.MILESTONE -> Color(0xFF7E44B8)
        TicketType.TASK -> Color(0xFF1565C0)
        TicketType.BUG -> Color(0xFFC62828)
        TicketType.STEP -> Color(0xFF546E7A)
    }

val FieldType.label
    get() = when (this) {
        FieldType.INT -> R.string.field_type_int
        FieldType.FLOAT -> R.string.field_type_float
        FieldType.STRING -> R.string.field_type_string
        FieldType.BOOLEAN -> R.string.field_type_boolean
        FieldType.DATE -> R.string.field_type_date
        FieldType.PRE_SELECTED_OPTIONS -> R.string.field_type_pre_selected
        FieldType.FREE_OPTIONS -> R.string.field_type_free
    }

/** What a file is called in the app. [project] has the names of added fields. */
@Composable
fun nameLabel(name: String, project: Project? = null): String {
    if (name.startsWith("${RepoPaths.FIELDS}/")) {
        val id = name.substringAfter('/')
        return project?.fields?.firstOrNull { it.id == id }?.name ?: id
    }
    if (name.startsWith("${RepoPaths.USED_BY}/")) {
        return TicketType.of(name.substringAfter('/'))?.let { stringResource(R.string.used_by_type, stringResource(it.label)) } ?: name
    }
    return when (name) {
        RepoPaths.NAME -> stringResource(R.string.field_name)
        RepoPaths.DESCRIPTION -> stringResource(R.string.field_description)
        RepoPaths.STATUS -> stringResource(R.string.field_status)
        RepoPaths.ASSIGNEE -> stringResource(R.string.field_assignee)
        RepoPaths.PARENT -> stringResource(R.string.field_parent)
        RepoPaths.SPRINT -> stringResource(R.string.field_sprint)
        RepoPaths.GOAL -> stringResource(R.string.field_goal)
        RepoPaths.START -> stringResource(R.string.field_start)
        RepoPaths.END -> stringResource(R.string.field_end)
        RepoPaths.TEXT -> stringResource(R.string.field_comment)
        RepoPaths.TYPE -> stringResource(R.string.field_type)
        RepoPaths.OPTIONS -> stringResource(R.string.field_options)
        AppViewModel.KEY -> stringResource(R.string.project_key)
        else -> name
    }
}

/** A value of an added field as text for the user */
@Composable
fun showValue(field: Field?, value: String): String = when {
    field?.type == FieldType.BOOLEAN && value == "true" -> stringResource(R.string.yes)
    field?.type == FieldType.BOOLEAN && value == "false" -> stringResource(R.string.no)
    field?.type == FieldType.DATE -> formatDate(value)
    else -> value
}

fun formatDate(date: String): String = runCatching {
    LocalDate.parse(date).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
}.getOrDefault(date)

fun formatTime(instant: String): String = runCatching {
    Instant.parse(instant).atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT))
}.getOrDefault(instant)

// Form fields

/**
 * Shows around a field whether it was changed and not saved yet, and whether it conflicts with what somebody else
 * saved. [show] turns a value of the field into text.
 */
@Composable
fun EditableField(
    editor: Editor,
    name: String,
    show: @Composable (String) -> String = { it },
    content: @Composable (enabled: Boolean) -> Unit,
) {
    val form = editor.form
    val conflict = name in form.conflicts
    // everything in a new form is unsaved, so marking it would say nothing
    val changed = name in form.values && !editor.key.isNew
    val problem = editor.problems[name]
    val previous = form.previous[name]
    val colors = MaterialTheme.colorScheme
    val none = stringResource(R.string.none)
    val mark = when {
        conflict || problem != null -> colors.error
        changed -> colors.tertiary
        else -> Color.Transparent
    }
    Column(
        Modifier.fillMaxWidth().testTag("field-$name").border(2.dp, mark, RoundedCornerShape(8.dp)).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        content(!conflict && !editor.saving)
        if (conflict) {
            Text(stringResource(R.string.field_conflict), color = colors.error, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
            Text(stringResource(R.string.field_conflict_value, show(form.saved[name].value).ifEmpty { none }), color = colors.error, style = MaterialTheme.typography.bodySmall)
            Button({ editor.refresh(name) }, Modifier.testTag("refresh-$name"), enabled = !editor.saving) {
                Text(stringResource(R.string.field_refresh))
            }
        } else if (changed) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.field_changed), Modifier.weight(1f), color = colors.tertiary,
                    fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium,
                )
                TextButton({ editor.undo(name) }, Modifier.testTag("undo-$name"), enabled = !editor.saving) { Text(stringResource(R.string.undo)) }
            }
        }
        if (problem != null) Text(problem.show(), color = colors.error, style = MaterialTheme.typography.bodySmall)
        if (previous != null) {
            Column(Modifier.fillMaxWidth().background(colors.surfaceVariant, RoundedCornerShape(4.dp)).padding(8.dp)) {
                Text(stringResource(R.string.field_previous), style = MaterialTheme.typography.labelMedium)
                SelectionContainer { Text(show(previous).ifEmpty { none }, style = MaterialTheme.typography.bodyMedium) }
            }
        }
    }
}

/** Longer texts scroll inside their field. Compose crashes if something is higher than about 4,000 lines. */
const val MAX_LINES = 200

/** For fields with one line. A value that was changed without the app can still have thousands of them. */
private fun Modifier.limitHeight() = heightIn(max = 400.dp)

@Composable
fun TextFormField(
    editor: Editor, name: String, label: String = nameLabel(name), lines: Int = 1, singleLine: Boolean = lines == 1,
    keyboard: KeyboardType = KeyboardType.Text, help: String? = null, clean: (String) -> String = { it },
) = EditableField(editor, name) { enabled ->
    OutlinedTextField(
        value = editor.form.value(name),
        onValueChange = { editor.edit(name, clean(it)) },
        modifier = Modifier.fillMaxWidth().testTag("input-$name").let { if (singleLine) it.limitHeight() else it },
        readOnly = !enabled,
        label = { Text(label) },
        supportingText = help?.let { { Text(it) } },
        singleLine = singleLine,
        minLines = lines,
        maxLines = if (singleLine) 1 else MAX_LINES,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
    )
}

/** A choice from [options], which map stored values to names. The empty value means none. */
@Composable
fun ChoiceFormField(
    editor: Editor, name: String, options: List<Pair<String, String>>, label: String = nameLabel(name),
    onOpen: () -> Unit = {}, footer: String? = null,
) {
    // a value that isn't an option, such as a completed sprint, is still shown
    val none = stringResource(R.string.none)
    val show: @Composable (String) -> String = { value -> options.firstOrNull { it.first == value }?.second ?: value.ifEmpty { none } }
    EditableField(editor, name, show) { enabled ->
        Choice(
            label, show(editor.form.value(name)), options, enabled,
            Modifier.fillMaxWidth().testTag("input-$name"), onOpen, footer,
        ) { editor.edit(name, it) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Choice(
    label: String,
    value: String,
    options: List<Pair<String, String>>,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onOpen: () -> Unit = {},
    footer: String? = null,
    onPick: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(open, { open = it && enabled; if (open) onOpen() }) {
        OutlinedTextField(
            value, {}, modifier.limitHeight().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled),
            readOnly = true, singleLine = true, label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) },
        )
        ExposedDropdownMenu(open, { open = false }) {
            options.forEach { (id, name) -> DropdownMenuItem({ Text(name) }, { open = false; onPick(id) }) }
            if (footer != null) DropdownMenuItem({ Text(footer) }, {}, enabled = false)
        }
    }
}

/** A text that can also be picked from [options] */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FreeOptionsFormField(editor: Editor, name: String, options: List<String>, label: String) = EditableField(editor, name) { enabled ->
    var open by remember { mutableStateOf(false) }
    val value = editor.form.value(name)
    // everything is offered until the user begins to type something else
    val found = if (value in options) options else options.filter { it.contains(value.trim(), ignoreCase = true) }
    ExposedDropdownMenuBox(open && found.isNotEmpty(), { open = it && enabled }) {
        OutlinedTextField(
            value, { editor.edit(name, it); open = true },
            Modifier.fillMaxWidth().testTag("input-$name").limitHeight().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable, enabled),
            readOnly = !enabled, singleLine = true, label = { Text(label) },
            supportingText = { Text(stringResource(R.string.free_options_help)) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open && found.isNotEmpty()) },
        )
        ExposedDropdownMenu(open && found.isNotEmpty(), { open = false }) {
            found.forEach { DropdownMenuItem({ Text(it) }, { open = false; editor.edit(name, it) }) }
        }
    }
}

/** Like [ChoiceFormField], for lists that can get long: with a search, and only building the rows on screen */
@Composable
fun SearchFormField(editor: Editor, name: String, options: List<Pair<String, String>>) {
    val none = stringResource(R.string.none)
    val show: @Composable (String) -> String = { value -> options.firstOrNull { it.first == value }?.second ?: value.ifEmpty { none } }
    EditableField(editor, name, show) { enabled ->
        var picking by remember { mutableStateOf(false) }
        val label = nameLabel(name)
        Box {
            OutlinedTextField(
                show(editor.form.value(name)), {}, Modifier.fillMaxWidth().limitHeight(), readOnly = true, singleLine = true,
                label = { Text(label) }, trailingIcon = { AppIcon(R.drawable.ic_down, null) },
            )
            // the text field would take the tap for itself
            Box(Modifier.matchParentSize().testTag("input-$name").clickable(enabled, label) { picking = true })
        }
        if (picking) {
            var search by remember { mutableStateOf("") }
            val found = options.filter { it.second.contains(search.trim(), ignoreCase = true) }
            AlertDialog(
                onDismissRequest = { picking = false },
                title = { Text(label) },
                text = {
                    Column {
                        OutlinedTextField(
                            search, { search = it }, Modifier.fillMaxWidth().testTag("search"), singleLine = true,
                            label = { Text(stringResource(R.string.search)) },
                        )
                        LazyColumn(Modifier.heightIn(max = 400.dp)) {
                            items(found, { it.first }) { (id, text) ->
                                Text(
                                    text,
                                    Modifier.fillMaxWidth()
                                        .clickable { picking = false; editor.edit(name, id) }
                                        .padding(vertical = 12.dp),
                                )
                            }
                        }
                    }
                },
                confirmButton = { TextButton({ picking = false }) { Text(stringResource(R.string.cancel)) } },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DateFormField(editor: Editor, name: String, label: String = nameLabel(name)) = EditableField(editor, name, { formatDate(it) }) { enabled ->
    var picking by remember { mutableStateOf(false) }
    val value = editor.form.value(name)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelMedium)
            Text(if (value.isEmpty()) stringResource(R.string.none) else formatDate(value))
        }
        if (value.isNotEmpty()) IconAction(R.drawable.ic_close, R.string.clear, enabled) { editor.edit(name, "") }
        TextButton({ picking = true }, Modifier.testTag("input-$name"), enabled = enabled) { Text(stringResource(R.string.pick_date)) }
    }
    if (picking) {
        // the date picker works with midnight in UTC
        val start = runCatching { LocalDate.parse(value) }.getOrNull()?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli()
        val state = rememberDatePickerState(initialSelectedDateMillis = start)
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton({
                    picking = false
                    state.selectedDateMillis?.let {
                        editor.edit(name, Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toString())
                    }
                }) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = { TextButton({ picking = false }) { Text(stringResource(R.string.cancel)) } },
        ) { DatePicker(state) }
    }
}

/** An added field of a ticket, by its type */
@Composable
fun AddedFormField(editor: Editor, project: Project, field: Field) {
    val name = "${RepoPaths.FIELDS}/${field.id}"
    val none = "" to stringResource(R.string.none)
    when (field.type) {
        FieldType.INT -> TextFormField(editor, name, field.name, keyboard = KeyboardType.Number)
        FieldType.FLOAT -> TextFormField(editor, name, field.name, keyboard = KeyboardType.Decimal)
        FieldType.STRING -> TextFormField(editor, name, field.name, singleLine = false)
        FieldType.BOOLEAN ->
            ChoiceFormField(editor, name, listOf(none, "true" to stringResource(R.string.yes), "false" to stringResource(R.string.no)), field.name)
        FieldType.DATE -> DateFormField(editor, name, field.name)
        FieldType.PRE_SELECTED_OPTIONS -> ChoiceFormField(editor, name, listOf(none) + field.options.filter { !it.hidden }.map { it.text to it.text }, field.name)
        FieldType.FREE_OPTIONS -> FreeOptionsFormField(editor, name, remember(project, field) { project.suggestionsFor(field) }, field.name)
        null -> EditableField(editor, name) {
            Text("${field.name}: ${editor.form.value(name)}")
            Text(stringResource(R.string.error_field_newer), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
fun FlagFormField(editor: Editor, name: String, label: String) = EditableField(editor, name, { if (it == Folder.YES) stringResource(R.string.yes) else stringResource(R.string.no) }) { enabled ->
    val on = editor.form.value(name) == Folder.YES
    val toggle = { editor.edit(name, Folder.flagText(!on)) }
    Row(Modifier.fillMaxWidth().testTag("input-$name").clickable(enabled) { toggle() }, verticalAlignment = Alignment.CenterVertically) {
        Checkbox(on, { toggle() }, enabled = enabled)
        Text(label)
    }
}

/** Doesn't claim that nothing was saved if the app can't know */
@Composable
fun failureTitle(failure: UiText?) =
    stringResource(if (failure?.id == R.string.save_unknown) R.string.maybe_saved else R.string.nothing_saved)

/** Lists what isn't saved yet, and saves it */
@Composable
fun SaveBar(editor: Editor, project: Project? = null, onSave: () -> Unit) {
    val form = editor.form
    val isNew = editor.key.isNew
    val conflicts = form.conflicts
    if (!isNew && !editor.hasUnsaved && editor.failure == null) return
    val colors = MaterialTheme.colorScheme
    val error = conflicts.isNotEmpty() || editor.failure != null
    Surface(color = if (error) colors.errorContainer else colors.tertiaryContainer, modifier = Modifier.testTag("save-bar")) {
        Row(Modifier.fillMaxWidth().padding(16.dp, 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                val style = MaterialTheme.typography.bodySmall
                if (error) Text(failureTitle(editor.failure), fontWeight = FontWeight.Bold)
                if (conflicts.isNotEmpty()) Text(stringResource(R.string.refresh_first, names(conflicts, project)), style = style)
                else editor.failure?.let { Text(it.show(), style = style) }
                if (!isNew && form.values.isNotEmpty()) Text(stringResource(R.string.not_saved_yet, names(form.values.keys, project)), style = style)
            }
            if (editor.saving) CircularProgressIndicator(Modifier.size(32.dp))
            else Button(onSave, Modifier.testTag("save"), enabled = conflicts.isEmpty() && (isNew || form.values.isNotEmpty())) {
                Text(stringResource(if (isNew) R.string.create else R.string.save))
            }
        }
    }
}

@Composable
private fun names(fields: Set<String>, project: Project?): String {
    val names = fields.map { nameLabel(it, project) }
    return names.sorted().joinToString(", ")
}
