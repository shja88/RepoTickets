package com.just4apps.tickets.ui

import android.content.ClipData
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.draganddrop.dragAndDropSource
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.DragAndDropTransferData
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.just4apps.tickets.R
import com.just4apps.tickets.model.F
import com.just4apps.tickets.model.Project
import com.just4apps.tickets.model.Snapshot
import com.just4apps.tickets.model.Sprint
import com.just4apps.tickets.model.SprintState
import com.just4apps.tickets.model.Status
import com.just4apps.tickets.model.Ticket
import com.just4apps.tickets.model.TicketType
import com.just4apps.tickets.model.asText
import com.just4apps.tickets.model.field
import com.just4apps.tickets.model.statuses
import com.just4apps.tickets.model.textValue
import com.just4apps.tickets.model.toJson
import java.util.UUID

@Composable
fun AddButton(label: Int, onClick: () -> Unit) =
    FloatingActionButton(onClick) { AppIcon(R.drawable.ic_add, stringResource(label)) }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Refreshable(model: AppViewModel, content: @Composable () -> Unit) =
    PullToRefreshBox(model.refreshing, model::refresh, Modifier.fillMaxSize()) { content() }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProjectScreen(model: AppViewModel, key: String) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    AppScaffold(
        model, model.data?.project(key)?.name ?: key,
        actions = {
            IconAction(R.drawable.ic_refresh, R.string.refresh, onClick = model::refresh)
            IconAction(R.drawable.ic_settings, R.string.project_settings) { model.open(Screen.ProjectSettings(key)) }
        },
        floatingButton = { if (model.data != null) AddButton(R.string.new_ticket) { model.open(Screen.NewTicket(key, null)) } },
    ) {
        WithData(model) { data ->
            val project = data.project(key)
            if (project == null) {
                CenteredText(stringResource(R.string.error_gone))
                return@WithData
            }
            PrimaryTabRow(tab) {
                listOf(R.string.tab_board, R.string.tab_backlog, R.string.tab_tickets).forEachIndexed { index, label ->
                    Tab(tab == index, { tab = index }, text = { Text(stringResource(label)) })
                }
            }
            when (tab) {
                0 -> Board(model, data, project)
                1 -> Backlog(model, data, project)
                else -> TicketList(model, data, project)
            }
        }
    }
}

/** The ticket as the user sees it, including a move that isn't saved yet */
private fun AppViewModel.shown(ticket: Ticket) =
    quickEdits[ticket.key]?.let { Ticket(ticket.key, it.session.draft) } ?: ticket

// Board

@Composable
private fun Board(model: AppViewModel, data: Snapshot, project: Project) {
    val active = data.activeSprint(project.key)
    var all by rememberSaveable { mutableStateOf(false) }
    val tickets = data.ticketsOf(project.key).map(model::shown).filter {
        !it.archived && it.type != TicketType.EPIC && (all || active == null || data.sprintOf(it) == active.id)
    }
    if (active != null) {
        Row(Modifier.padding(16.dp, 4.dp), Arrangement.spacedBy(8.dp)) {
            FilterChip(!all, { all = false }, { Text(active.name) })
            FilterChip(all, { all = true }, { Text(stringResource(R.string.all_tickets)) })
        }
    }
    LazyRow(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(project.statuses, { it.id }) { status ->
            BoardColumn(model, data, project, status, tickets.filter { it.status == status.id })
        }
    }
}

@Composable
private fun BoardColumn(model: AppViewModel, data: Snapshot, project: Project, status: Status, tickets: List<Ticket>) {
    var hovered by remember { mutableStateOf(false) }
    val target = remember(status.id, project.key) {
        object : DragAndDropTarget {
            override fun onDrop(event: DragAndDropEvent): Boolean {
                // the ticket as it was when the drag started
                val ticket = event.toAndroidDragEvent().localState as? Ticket ?: return false
                if (ticket.project != project.key) return false
                model.quickEdit(ticket, F.STATUS, textValue(status.id))
                return true
            }

            override fun onEntered(event: DragAndDropEvent) { hovered = true }
            override fun onExited(event: DragAndDropEvent) { hovered = false }
            override fun onEnded(event: DragAndDropEvent) { hovered = false }
        }
    }
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.width(280.dp).fillMaxHeight().testTag("column-${status.id}")
            .dragAndDropTarget({ it.toAndroidDragEvent().localState is Ticket }, target)
            .background(if (hovered) colors.primaryContainer else colors.surfaceVariant, RoundedCornerShape(12.dp))
            .padding(8.dp),
    ) {
        Text("${status.name} (${tickets.size})", Modifier.padding(8.dp), style = MaterialTheme.typography.titleSmall)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 80.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(tickets, { it.key }) { ticket ->
                TicketCard(
                    model, data, ticket, draggable = true,
                    menuTitle = R.string.move_to, choices = project.statuses.filter { it.id != ticket.status }.map { it.id to it.name },
                ) { shown, choice -> model.quickEdit(shown, F.STATUS, textValue(choice)) }
            }
        }
    }
}

@Composable
fun TicketCard(
    model: AppViewModel,
    data: Snapshot,
    ticket: Ticket,
    draggable: Boolean = false,
    menuTitle: Int = 0,
    choices: List<Pair<String, String>> = emptyList(),
    onChoice: (Ticket, String) -> Unit = { _, _ -> },
) {
    val quick = model.quickEdits[ticket.key]
    val conflict = quick != null && quick.session.conflicts.isNotEmpty()
    val colors = MaterialTheme.colorScheme
    val mark = when {
        quick == null -> Color.Transparent
        conflict || quick.failure != null -> colors.error
        else -> colors.tertiary
    }
    var modifier = Modifier.fillMaxWidth().testTag("card-${ticket.key}").border(2.dp, mark, RoundedCornerShape(12.dp))
        .clickable { model.open(Screen.EditTicket(ticket.key)) }
    // must come after clickable, which would otherwise take the long press
    if (draggable && quick == null) {
        modifier = modifier.dragAndDropSource { _ ->
            DragAndDropTransferData(ClipData.newPlainText(ticket.key, ticket.key), localState = ticket)
        }.pointerInput(ticket.key) {
            // the drag source takes every touch, so clickable only works for the keyboard and accessibility services
            awaitEachGesture {
                awaitFirstDown()
                val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { waitForUpOrCancellation() }
                if (up != null) {
                    up.consume()
                    model.open(Screen.EditTicket(ticket.key))
                }
            }
        }
    }
    Card(modifier) {
        Column(Modifier.padding(start = 12.dp, bottom = 12.dp), Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TypeTag(ticket.type)
                Text(ticket.key, Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.labelLarge)
                if (choices.isNotEmpty() && quick == null) ChoiceMenu(ticket, menuTitle, choices, onChoice)
                else Box(Modifier.padding(vertical = 16.dp))
            }
            Column(Modifier.padding(end = 12.dp), Arrangement.spacedBy(4.dp)) {
                Text(ticket.title, maxLines = 3, overflow = TextOverflow.Ellipsis)
                val details = listOfNotNull(
                    data.project(ticket.project)?.status(ticket.status)?.name.takeIf { !draggable },
                    stringResource(ticket.priority.label),
                    ticket.assignee,
                    ticket.points?.let { stringResource(R.string.points, formatPoints(it)) },
                    ticket.dueDate?.let { stringResource(R.string.due, formatDate(it)) },
                    ticket.parent,
                    stringResource(R.string.archived).takeIf { ticket.archived },
                )
                Text(details.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                if (ticket.labels.isNotEmpty()) {
                    Text(ticket.labels.joinToString(", "), style = MaterialTheme.typography.bodySmall, color = colors.primary)
                }
                if (quick != null) QuickEditState(model, data, ticket, quick, conflict)
            }
        }
    }
}

@Composable
private fun QuickEditState(model: AppViewModel, data: Snapshot, ticket: Ticket, quick: QuickEdit, conflict: Boolean) {
    val style = MaterialTheme.typography.bodySmall
    val error = MaterialTheme.colorScheme.error
    when {
        quick.saving -> LinearProgressIndicator(Modifier.fillMaxWidth())
        conflict -> {
            val field = quick.session.conflicts.first()
            val value = quick.session.latest.field(field).asText()
            val name = when (field) {
                F.STATUS -> data.project(ticket.project)?.status(value)?.name
                else -> data.sprintsOf(ticket.project).firstOrNull { it.id == value }?.name
            } ?: value.ifEmpty { stringResource(R.string.none) }
            Text(stringResource(R.string.card_conflict, stringResource(fieldLabel(field)), name), color = error, style = style)
            TextButton({ model.dropQuick(ticket.key) }) { Text(stringResource(R.string.field_refresh)) }
        }
        else -> {
            val reason = quick.failure?.show().orEmpty()
            val unknown = quick.failure?.id == R.string.save_unknown
            Text(if (unknown) reason else stringResource(R.string.card_not_saved, reason), color = error, style = style)
            Row {
                TextButton({ model.retryQuick(ticket.key) }) { Text(stringResource(R.string.retry)) }
                TextButton({ model.dropQuick(ticket.key) }) { Text(stringResource(R.string.discard)) }
            }
        }
    }
}

@Composable
fun TypeTag(type: TicketType) = Text(
    stringResource(type.label),
    Modifier.background(type.color, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
    color = Color.White,
    style = MaterialTheme.typography.labelSmall,
)

@Composable
private fun ChoiceMenu(ticket: Ticket, title: Int, choices: List<Pair<String, String>>, onChoice: (Ticket, String) -> Unit) {
    // the ticket as it was when the menu was opened
    var opened by remember { mutableStateOf<Ticket?>(null) }
    Box {
        IconAction(R.drawable.ic_more, title) { opened = ticket }
        DropdownMenu(opened != null, { opened = null }) {
            Text(stringResource(title), Modifier.padding(12.dp, 4.dp), style = MaterialTheme.typography.labelMedium)
            choices.forEach { (id, name) -> DropdownMenuItem({ Text(name) }, { opened?.let { onChoice(it, id) }; opened = null }) }
        }
    }
}

// Backlog

@Composable
private fun Backlog(model: AppViewModel, data: Snapshot, project: Project) {
    var completing by remember { mutableStateOf<Sprint?>(null) }
    var expanded by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val sprints = data.sprintsOf(project.key)
    // subtasks are planned together with their parent, and epics aren't planned
    val tickets = data.ticketsOf(project.key).map(model::shown).filter { it.type.isStandard && !it.archived }
    val open = sprints.filter { it.state != SprintState.COMPLETED }.sortedBy { it.state != SprintState.ACTIVE }
    val choices = open.map { it.id to it.name } + ("" to stringResource(R.string.tab_backlog))

    fun LazyListScope.cards(shown: List<Ticket>) = items(shown, { it.key }) { ticket ->
        Box(Modifier.padding(12.dp, 4.dp)) {
            TicketCard(
                model, data, ticket, menuTitle = R.string.move_to,
                choices = choices.filter { it.first != ticket.sprint.orEmpty() },
            ) { shown, choice -> model.quickEdit(shown, F.SPRINT, textValue(choice)) }
        }
    }

    Refreshable(model) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 88.dp)) {
            for (sprint in open) {
                val planned = tickets.filter { it.sprint == sprint.id }
                item("sprint ${sprint.id}") {
                    SprintHeader(model, data, project, sprint, planned) { completing = sprint }
                }
                cards(planned)
            }
            val unplanned = tickets.filter(data::inBacklog)
            item("backlog") {
                Row(Modifier.padding(16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle(stringResource(R.string.tab_backlog), unplanned, Modifier.weight(1f))
                    TextButton({ model.open(Screen.EditSprint(project.key, null)) }) { Text(stringResource(R.string.new_sprint)) }
                }
            }
            cards(unplanned)
            for (sprint in sprints.filter { it.state == SprintState.COMPLETED }.reversed()) {
                val finished = tickets.filter { it.sprint == sprint.id && !data.inBacklog(it) }
                item("sprint ${sprint.id}") {
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            expanded = if (sprint.id in expanded) expanded - sprint.id else expanded + sprint.id
                        }.padding(16.dp, 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SectionTitle("${sprint.name} · ${stringResource(sprint.state.label)}", finished, Modifier.weight(1f))
                        AppIcon(if (sprint.id in expanded) R.drawable.ic_up else R.drawable.ic_down, null)
                    }
                }
                if (sprint.id in expanded) cards(finished)
            }
        }
    }
    completing?.let { sprint ->
        CompleteSprintDialog(
            unfinished = tickets.count { it.sprint == sprint.id && !data.isDone(it) },
            openSubtasks = data.openSubtasksOfFinished(sprint.id),
            sprint = sprint,
            planned = open.filter { it.state == SprintState.PLANNED },
            enabled = !model.working,
            onDismiss = { completing = null },
        ) { model.completeSprint(project.key, sprint.id, it) }
    }
}

@Composable
private fun SectionTitle(title: String, tickets: List<Ticket>, modifier: Modifier) = Column(modifier) {
    Text(title, style = MaterialTheme.typography.titleSmall)
    Text(
        stringResource(R.string.ticket_totals, tickets.size, formatPoints(tickets.sumOf { it.points ?: 0.0 })),
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun SprintHeader(
    model: AppViewModel, data: Snapshot, project: Project, sprint: Sprint, tickets: List<Ticket>, onComplete: () -> Unit,
) = Column(Modifier.padding(16.dp, 8.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        SectionTitle("${sprint.name} · ${stringResource(sprint.state.label)}", tickets, Modifier.weight(1f))
        TextButton({ model.open(Screen.EditSprint(project.key, sprint.id)) }) { Text(stringResource(R.string.edit)) }
        if (sprint.state == SprintState.ACTIVE) {
            TextButton(onComplete, enabled = !model.working) { Text(stringResource(R.string.complete)) }
        } else {
            TextButton({ model.startSprint(project.key, sprint.id) }, enabled = !model.working && data.activeSprint(project.key) == null) {
                Text(stringResource(R.string.start))
            }
        }
    }
    val dates = listOfNotNull(sprint.startDate, sprint.endDate).joinToString(" – ") { formatDate(it) }
    listOf(dates, sprint.goal).filter { it.isNotEmpty() }.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
}

@Composable
private fun CompleteSprintDialog(
    unfinished: Int, openSubtasks: List<Ticket>, sprint: Sprint, planned: List<Sprint>, enabled: Boolean,
    onDismiss: () -> Unit, onComplete: (String?) -> Unit,
) {
    var target by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.complete_title, sprint.name)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (openSubtasks.isNotEmpty()) {
                    Text(
                        stringResource(R.string.error_open_subtasks, openSubtasks.joinToString(", ") { it.key }),
                        color = MaterialTheme.colorScheme.error,
                    )
                    return@Column
                }
                Text(stringResource(R.string.complete_question, unfinished))
                val options = listOf<Pair<String?, String>>(null to stringResource(R.string.tab_backlog)) + planned.map { it.id to it.name }
                options.forEach { (id, name) ->
                    Row(Modifier.fillMaxWidth().clickable { target = id }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(target == id, { target = id })
                        Text(name)
                    }
                }
            }
        },
        confirmButton = { TextButton({ onDismiss(); onComplete(target) }, enabled = enabled && openSubtasks.isEmpty()) { Text(stringResource(R.string.complete)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

// Ticket list

@Composable
private fun TicketList(model: AppViewModel, data: Snapshot, project: Project) {
    var search by rememberSaveable { mutableStateOf("") }
    var mine by rememberSaveable { mutableStateOf(false) }
    var archived by rememberSaveable { mutableStateOf(false) }
    var type by rememberSaveable { mutableStateOf<TicketType?>(null) }
    val me = model.account?.login
    val tickets = data.ticketsOf(project.key).filter { ticket ->
        ticket.archived == archived && (type == null || ticket.type == type) &&
            (!mine || ticket.assignee.equals(me, ignoreCase = true)) &&
            (search.isBlank() || (listOf(ticket.key, ticket.title, ticket.assignee.orEmpty()) + ticket.labels)
                .any { it.contains(search.trim(), ignoreCase = true) })
    }.sortedByDescending { it.number }
    OutlinedTextField(
        search, { search = it }, Modifier.fillMaxWidth().padding(16.dp, 8.dp), singleLine = true,
        label = { Text(stringResource(R.string.search)) },
    )
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
        FilterChip(mine, { mine = !mine }, { Text(stringResource(R.string.assigned_to_me)) })
        FilterChip(archived, { archived = !archived }, { Text(stringResource(R.string.archived)) })
        TicketType.entries.forEach { FilterChip(type == it, { type = if (type == it) null else it }, { Text(stringResource(it.label)) }) }
    }
    Refreshable(model) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp, 8.dp, 12.dp, 88.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (tickets.isEmpty()) item { Text(stringResource(R.string.no_tickets), Modifier.padding(16.dp)) }
            items(tickets, { it.key }) { TicketCard(model, data, it) }
        }
    }
}

// Project settings and sprint forms

@Composable
fun ProjectSettingsScreen(model: AppViewModel, screen: Screen.ProjectSettings) {
    val editor = model.editor(screen)
    AppScaffold(
        model, stringResource(R.string.project_settings),
        bottomBar = { if (editor != null) SaveBar(editor, isNew = false) { model.save(editor) } },
    ) {
        WithData(model) {
            if (editor == null) CenteredText(stringResource(R.string.error_gone))
            else Form {
                TextFormField(editor, F.NAME)
                EditableField(editor, F.STATUSES, { value -> value.statuses().joinToString(", ") { it.name } }) { enabled ->
                    StatusesEditor(editor.session.draft.field(F.STATUSES).statuses(), enabled) { editor.edit(F.STATUSES, it.toJson()) }
                }
            }
        }
    }
}

@Composable
private fun StatusesEditor(statuses: List<Status>, enabled: Boolean, onChange: (List<Status>) -> Unit) = Column {
    Text(stringResource(R.string.field_statuses), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.statuses_help), style = MaterialTheme.typography.bodySmall)
    fun replace(index: Int, status: Status) = onChange(statuses.toMutableList().also { it[index] = status })
    fun swap(a: Int, b: Int) = onChange(statuses.toMutableList().also { it[a] = statuses[b]; it[b] = statuses[a] })
    statuses.forEachIndexed { index, status ->
        OutlinedTextField(status.name, { replace(index, status.copy(name = it)) }, Modifier.fillMaxWidth().padding(top = 8.dp), readOnly = !enabled, singleLine = true)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(status.done, { replace(index, status.copy(done = it)) }, enabled = enabled)
            Text(stringResource(R.string.status_done), Modifier.weight(1f))
            IconAction(R.drawable.ic_up, R.string.move_up, enabled && index > 0) { swap(index, index - 1) }
            IconAction(R.drawable.ic_down, R.string.move_down, enabled && index < statuses.lastIndex) { swap(index, index + 1) }
            IconAction(R.drawable.ic_close, R.string.remove, enabled) { onChange(statuses - status) }
        }
    }
    TextButton({ onChange(statuses + Status(UUID.randomUUID().toString(), "", false)) }, enabled = enabled) {
        Text(stringResource(R.string.add_status))
    }
}

@Composable
fun SprintScreen(model: AppViewModel, screen: Screen.EditSprint) {
    val editor = model.editor(screen)
    val isNew = screen.id == null
    AppScaffold(
        model, stringResource(if (isNew) R.string.new_sprint else R.string.field_sprint),
        bottomBar = {
            if (editor != null) SaveBar(editor, isNew) { if (isNew) model.createSprint(screen, editor) else model.save(editor) }
        },
    ) {
        WithData(model) {
            if (editor == null) CenteredText(stringResource(R.string.error_gone))
            else Form {
                TextFormField(editor, F.NAME)
                TextFormField(editor, F.GOAL, lines = 2)
                DateFormField(editor, F.START_DATE)
                DateFormField(editor, F.END_DATE)
            }
        }
    }
}

@Composable
fun Form(content: @Composable () -> Unit) =
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), Arrangement.spacedBy(8.dp)) { content() }
