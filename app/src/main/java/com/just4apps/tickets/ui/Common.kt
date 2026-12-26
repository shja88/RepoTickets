package com.just4apps.tickets.ui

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import com.just4apps.tickets.model.F
import com.just4apps.tickets.model.Priority
import com.just4apps.tickets.model.SprintState
import com.just4apps.tickets.model.TicketType
import com.just4apps.tickets.model.UiText
import com.just4apps.tickets.model.asText
import com.just4apps.tickets.model.field
import com.just4apps.tickets.model.text
import com.just4apps.tickets.model.textValue
import kotlinx.serialization.json.JsonElement
import java.text.DecimalFormat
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
fun UiText.show(): String = stringResource(id, *args.toTypedArray())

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

@Composable
fun ConfirmDialog(text: String, confirm: String, enabled: Boolean = true, onDismiss: () -> Unit, onConfirm: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    text = { Text(text) },
    confirmButton = { TextButton({ onDismiss(); onConfirm() }, enabled = enabled) { Text(confirm) } },
    dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
)

// Names and formats

val TicketType.label
    get() = when (this) {
        TicketType.EPIC -> R.string.type_epic
        TicketType.STORY -> R.string.type_story
        TicketType.TASK -> R.string.type_task
        TicketType.BUG -> R.string.type_bug
        TicketType.SUBTASK -> R.string.type_subtask
    }

val TicketType.color
    get() = when (this) {
        TicketType.EPIC -> Color(0xFF7E44B8)
        TicketType.STORY -> Color(0xFF2E7D32)
        TicketType.TASK -> Color(0xFF1565C0)
        TicketType.BUG -> Color(0xFFC62828)
        TicketType.SUBTASK -> Color(0xFF546E7A)
    }

val Priority.label
    get() = when (this) {
        Priority.HIGHEST -> R.string.priority_highest
        Priority.HIGH -> R.string.priority_high
        Priority.MEDIUM -> R.string.priority_medium
        Priority.LOW -> R.string.priority_low
        Priority.LOWEST -> R.string.priority_lowest
    }

val SprintState.label
    get() = when (this) {
        SprintState.PLANNED -> R.string.sprint_planned
        SprintState.ACTIVE -> R.string.sprint_active
        SprintState.COMPLETED -> R.string.sprint_completed
    }

fun fieldLabel(field: String) = when (field) {
    F.TITLE -> R.string.field_title
    F.DESCRIPTION -> R.string.field_description
    F.TYPE -> R.string.field_type
    F.STATUS -> R.string.field_status
    F.PRIORITY -> R.string.field_priority
    F.ASSIGNEE -> R.string.field_assignee
    F.LABELS -> R.string.field_labels
    F.DUE_DATE -> R.string.field_due_date
    F.POINTS -> R.string.field_points
    F.PARENT -> R.string.field_parent
    F.SPRINT -> R.string.field_sprint
    F.STATUSES -> R.string.field_statuses
    F.NAME -> R.string.field_name
    F.GOAL -> R.string.field_goal
    F.START_DATE -> R.string.field_start_date
    F.END_DATE -> R.string.field_end_date
    F.BODY -> R.string.field_comment
    F.ARCHIVED -> R.string.archived
    else -> R.string.field_other
}

fun formatPoints(points: Double): String = DecimalFormat("0.##").format(points)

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
    field: String,
    show: @Composable (JsonElement) -> String = { it.asText() },
    content: @Composable (enabled: Boolean) -> Unit,
) {
    val session = editor.session
    val conflict = field in session.conflicts
    val changed = field in session.changed
    val problem = editor.problems[field]
    val previous = session.previous[field]
    val colors = MaterialTheme.colorScheme
    val none = stringResource(R.string.none)
    val mark = when {
        conflict || problem != null -> colors.error
        changed -> colors.tertiary
        else -> Color.Transparent
    }
    Column(
        Modifier.fillMaxWidth().testTag("field-$field").border(2.dp, mark, RoundedCornerShape(8.dp)).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        content(!conflict && !editor.saving)
        if (conflict) {
            Text(stringResource(R.string.field_conflict), color = colors.error, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
            Text(stringResource(R.string.field_conflict_value, show(session.latest.field(field)).ifEmpty { none }), color = colors.error, style = MaterialTheme.typography.bodySmall)
            Button({ editor.refresh(field) }, Modifier.testTag("refresh-$field"), enabled = !editor.saving) {
                Text(stringResource(R.string.field_refresh))
            }
        } else if (changed) {
            Text(stringResource(R.string.field_changed), color = colors.tertiary, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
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

@Composable
fun TextFormField(editor: Editor, field: String, lines: Int = 1, number: Boolean = false) = EditableField(editor, field) { enabled ->
    OutlinedTextField(
        value = editor.session.draft.text(field),
        onValueChange = { editor.edit(field, textValue(it)) },
        modifier = Modifier.fillMaxWidth().testTag("input-$field"),
        readOnly = !enabled,
        label = { Text(stringResource(fieldLabel(field))) },
        singleLine = lines == 1,
        minLines = lines,
        keyboardOptions = if (number) KeyboardOptions(keyboardType = KeyboardType.Decimal) else KeyboardOptions.Default,
    )
}

/** A choice from [options], which map stored values to names. The empty value means none. */
@Composable
fun ChoiceFormField(editor: Editor, field: String, options: List<Pair<String, String>>, onOpen: () -> Unit = {}, footer: String? = null) {
    // a value that isn't an option, such as a completed sprint, is still shown
    val show: @Composable (JsonElement) -> String = { value ->
        val none = stringResource(R.string.none)
        options.firstOrNull { it.first == value.asText() }?.second ?: value.asText().ifEmpty { none }
    }
    EditableField(editor, field, show) { enabled ->
        Choice(
            stringResource(fieldLabel(field)), show(editor.session.draft.field(field)), options, enabled,
            Modifier.fillMaxWidth().testTag("input-$field"), onOpen, footer,
        ) { editor.edit(field, textValue(it)) }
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
            value, {}, modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled),
            readOnly = true, singleLine = true, label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(open) },
        )
        ExposedDropdownMenu(open, { open = false }) {
            options.forEach { (id, name) -> DropdownMenuItem({ Text(name) }, { open = false; onPick(id) }) }
            if (footer != null) DropdownMenuItem({ Text(footer) }, {}, enabled = false)
        }
    }
}

/** Like [ChoiceFormField], for lists that can get long: with a search, and only building the rows on screen */
@Composable
fun SearchFormField(editor: Editor, field: String, options: List<Pair<String, String>>) {
    val none = stringResource(R.string.none)
    val show: @Composable (JsonElement) -> String = { value ->
        options.firstOrNull { it.first == value.asText() }?.second ?: value.asText().ifEmpty { none }
    }
    EditableField(editor, field, show) { enabled ->
        var picking by remember { mutableStateOf(false) }
        val label = stringResource(fieldLabel(field))
        Box {
            OutlinedTextField(
                show(editor.session.draft.field(field)), {}, Modifier.fillMaxWidth(), readOnly = true, singleLine = true,
                label = { Text(label) }, trailingIcon = { AppIcon(R.drawable.ic_down, null) },
            )
            // the text field would take the tap for itself
            Box(Modifier.matchParentSize().testTag("input-$field").clickable(enabled, label) { picking = true })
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
                            items(found, { it.first }) { (id, name) ->
                                Text(
                                    name,
                                    Modifier.fillMaxWidth()
                                        .clickable { picking = false; editor.edit(field, textValue(id)) }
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
fun DateFormField(editor: Editor, field: String) = EditableField(editor, field, { formatDate(it.asText()) }) { enabled ->
    var picking by remember { mutableStateOf(false) }
    val value = editor.session.draft.text(field)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(fieldLabel(field)), style = MaterialTheme.typography.labelMedium)
            Text(if (value.isEmpty()) stringResource(R.string.none) else formatDate(value))
        }
        if (value.isNotEmpty()) IconAction(R.drawable.ic_close, R.string.clear, enabled) { editor.edit(field, textValue(null)) }
        TextButton({ picking = true }, enabled = enabled) { Text(stringResource(R.string.pick_date)) }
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
                        editor.edit(field, textValue(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toString()))
                    }
                }) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = { TextButton({ picking = false }) { Text(stringResource(R.string.cancel)) } },
        ) { DatePicker(state) }
    }
}

/** Doesn't claim that nothing was saved if the app can't know */
@Composable
fun failureTitle(failure: UiText?) =
    stringResource(if (failure?.id == R.string.save_unknown) R.string.maybe_saved else R.string.nothing_saved)

/** Lists what isn't saved yet, and saves it */
@Composable
fun SaveBar(editor: Editor, isNew: Boolean, onSave: () -> Unit) {
    val session = editor.session
    val conflicts = session.conflicts
    val changed = session.changed
    if (!isNew && changed.isEmpty() && editor.labelInput.isBlank() && editor.failure == null) return
    val colors = MaterialTheme.colorScheme
    val error = conflicts.isNotEmpty() || editor.failure != null
    Surface(color = if (error) colors.errorContainer else colors.tertiaryContainer, modifier = Modifier.testTag("save-bar")) {
        Row(Modifier.fillMaxWidth().padding(16.dp, 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                val style = MaterialTheme.typography.bodySmall
                if (error) Text(failureTitle(editor.failure), fontWeight = FontWeight.Bold)
                if (conflicts.isNotEmpty()) Text(stringResource(R.string.refresh_first, names(conflicts)), style = style)
                else editor.failure?.let { Text(it.show(), style = style) }
                if (changed.isNotEmpty()) Text(stringResource(R.string.not_saved_yet, names(changed)), style = style)
            }
            if (editor.saving) CircularProgressIndicator(Modifier.size(32.dp))
            else Button(onSave, Modifier.testTag("save"), enabled = conflicts.isEmpty()) {
                Text(stringResource(if (isNew) R.string.create else R.string.save))
            }
        }
    }
}

@Composable
private fun names(fields: Set<String>): String {
    val names = fields.map { stringResource(fieldLabel(it)) }
    return names.joinToString(", ")
}
