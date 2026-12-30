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
import androidx.compose.material3.CardDefaults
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
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.just4apps.tickets.R
import com.just4apps.tickets.repo.DraftKind
import com.just4apps.tickets.repo.Project
import com.just4apps.tickets.repo.RepoPaths
import com.just4apps.tickets.repo.Sprint
import com.just4apps.tickets.repo.Ticket
import com.just4apps.tickets.repo.TicketType
import com.just4apps.tickets.repo.Version
import com.just4apps.tickets.repo.Column as TicketColumn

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
            if (model.isAdmin) IconAction(R.drawable.ic_settings, R.string.project_settings) { model.open(Screen.ProjectSettings(key)) }
        },
        floatingButton = { if (model.data != null) AddButton(R.string.new_ticket) { model.openNew(DraftKind.NEW_TICKET, key, TicketType.TASK) } },
    ) {
        WithData(model) { data ->
            val project = data.project(key)
            if (project == null) {
                CenteredText(stringResource(R.string.error_gone))
                return@WithData
            }
            PrimaryTabRow(tab) {
                listOf(R.string.tab_board, R.string.tab_backlog, R.string.tab_milestones, R.string.tab_tickets).forEachIndexed { index, label ->
                    Tab(tab == index, { tab = index }, text = { Text(stringResource(label)) })
                }
            }
            when (tab) {
                0 -> Board(model, data, project)
                1 -> Backlog(model, data, project)
                2 -> Milestones(model, data, project)
                else -> TicketList(model, data, project)
            }
        }
    }
}

/** A value of a ticket as the user sees it, including a move that isn't saved yet */
private fun AppViewModel.shown(ticket: Ticket, name: String, saved: String) = quickEdits[ticket.id]?.form?.value(name) ?: saved

/** The column where the user sees the ticket */
private fun AppViewModel.columnOf(project: Project, ticket: Ticket): TicketColumn {
    val id = shown(ticket, RepoPaths.STATUS, ticket.status)
    return project.columns.firstOrNull { it.id == id } ?: project.columnOf(ticket)
}

// Board

private const val ALL = ""
private const val NONE = "none"

@Composable
private fun Board(model: AppViewModel, data: Version, project: Project) {
    val active = project.activeSprint
    var everything by rememberSaveable { mutableStateOf(false) }
    var milestone by rememberSaveable { mutableStateOf(ALL) }
    val milestones = project.tickets.values.filter { it.type == TicketType.MILESTONE }
    val tickets = project.tickets.values.filter { ticket ->
        ticket.type.hasSprint && (everything || active == null || ticket.sprint == active.id) && when (milestone) {
            ALL -> true
            NONE -> ticket.parent == null
            else -> ticket.parent == milestone
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(16.dp, 4.dp), Arrangement.spacedBy(8.dp)) {
        if (active != null) {
            FilterChip(!everything, { everything = false }, { Text(active.name) })
            FilterChip(everything, { everything = true }, { Text(stringResource(R.string.all_tickets)) })
        }
        if (milestones.isNotEmpty()) MilestoneFilter(milestones, milestone) { milestone = it }
    }
    LazyRow(Modifier.fillMaxSize().testTag("board"), contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(project.boardColumns, { it.id }) { column ->
            BoardColumn(model, data, project, column, tickets.filter { model.columnOf(project, it).id == column.id })
        }
    }
}

@Composable
private fun MilestoneFilter(milestones: List<Ticket>, picked: String, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val options = listOf(ALL to stringResource(R.string.all_milestones), NONE to stringResource(R.string.no_milestone)) + milestones.map { it.id to it.name }
    Box {
        FilterChip(
            picked != ALL, { open = true }, { Text(options.firstOrNull { it.first == picked }?.second ?: picked) },
            Modifier.testTag("milestone-filter"), trailingIcon = { AppIcon(R.drawable.ic_down, null) },
        )
        DropdownMenu(open, { open = false }) {
            options.forEach { (id, name) -> DropdownMenuItem({ Text(name) }, { open = false; onPick(id) }) }
        }
    }
}

@Composable
private fun BoardColumn(model: AppViewModel, data: Version, project: Project, column: TicketColumn, tickets: List<Ticket>) {
    var hovered by remember { mutableStateOf(false) }
    val target = remember(column.id, project.key) {
        object : DragAndDropTarget {
            override fun onDrop(event: DragAndDropEvent): Boolean {
                // the ticket as it was when the drag started
                val seen = event.toAndroidDragEvent().localState as? Seen ?: return false
                if (seen.ticket.project != project.key) return false
                model.quickEdit(seen, RepoPaths.STATUS, column.id)
                return true
            }

            override fun onEntered(event: DragAndDropEvent) { hovered = true }
            override fun onExited(event: DragAndDropEvent) { hovered = false }
            override fun onEnded(event: DragAndDropEvent) { hovered = false }
        }
    }
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.width(280.dp).fillMaxHeight().testTag("column-${column.id}")
            .dragAndDropTarget({ it.toAndroidDragEvent().localState is Seen }, target)
            .background(if (hovered) colors.primaryContainer else colors.surfaceVariant, RoundedCornerShape(12.dp))
            .padding(8.dp),
    ) {
        Text("${column.name} (${tickets.size})", Modifier.padding(8.dp), style = MaterialTheme.typography.titleSmall)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 80.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(tickets, { it.id }) { ticket -> TicketCard(model, data, project, ticket, onBoard = true) }
        }
    }
}

/** On the board, a card can be dragged and lists its steps. [moveTo] are other values to choose from instead of the columns. */
@Composable
fun TicketCard(
    model: AppViewModel,
    data: Version,
    project: Project,
    ticket: Ticket,
    onBoard: Boolean = false,
    moveName: String = RepoPaths.STATUS,
    moveTo: List<Pair<String, String>>? = null,
) {
    val quick = model.quickEdits[ticket.id]
    val seen = Seen(ticket, data)
    val open = { model.openTicket(ticket.id) }
    var modifier = Modifier.fillMaxWidth().testTag("card-${ticket.id}").border(2.dp, markOf(quick), RoundedCornerShape(12.dp)).clickable(onClick = open)
    // must come after clickable, which would otherwise take the long press
    if (onBoard && quick == null) {
        modifier = modifier.dragAndDropSource { _ ->
            DragAndDropTransferData(ClipData.newPlainText(ticket.id, ticket.id), localState = seen)
        }.pointerInput(ticket.id) {
            // the drag source takes every touch, so clickable only works for the keyboard and accessibility services
            awaitEachGesture {
                awaitFirstDown()
                val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { waitForUpOrCancellation() }
                if (up != null) {
                    up.consume()
                    open()
                }
            }
        }
    }
    // the default color can hardly be told from a column of the board
    val colors = if (onBoard) CardDefaults.cardColors(MaterialTheme.colorScheme.surface) else CardDefaults.cardColors()
    Card(modifier, colors = colors) {
        Column(Modifier.padding(start = 12.dp, bottom = 12.dp), Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TypeTag(ticket.type)
                Text(ticket.id, Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.labelLarge)
                MoveMenu(model, project, seen, moveName, moveTo)
            }
            Column(Modifier.padding(end = 12.dp), Arrangement.spacedBy(4.dp)) {
                Text(ticket.name, maxLines = 3, overflow = TextOverflow.Ellipsis)
                val details = listOfNotNull(
                    model.columnOf(project, ticket).name.takeIf { !onBoard },
                    ticket.assignee,
                    ticket.parent?.let { project.tickets[it]?.name ?: it },
                )
                if (details.isNotEmpty()) Text(details.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                if (quick != null) QuickEditState(model, project, ticket, quick)
            }
            if (onBoard) project.childrenOf(ticket.id).forEach { StepLine(model, data, project, it) }
        }
    }
}

@Composable
private fun StepLine(model: AppViewModel, data: Version, project: Project, step: Ticket) {
    val quick = model.quickEdits[step.id]
    val column = model.columnOf(project, step)
    Column(Modifier.testTag("step-${step.id}").border(1.dp, markOf(quick), RoundedCornerShape(8.dp)).clickable { model.openTicket(step.id) }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    step.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
                    textDecoration = TextDecoration.LineThrough.takeIf { column.closed },
                )
                Text("${step.id} · ${column.name}", style = MaterialTheme.typography.bodySmall)
            }
            MoveMenu(model, project, Seen(step, data), RepoPaths.STATUS, null)
        }
        if (quick != null) QuickEditState(model, project, step, quick)
    }
}

@Composable
private fun markOf(quick: Editor?) = when {
    quick == null -> Color.Transparent
    quick.form.conflicts.isNotEmpty() || quick.failure != null -> MaterialTheme.colorScheme.error
    else -> MaterialTheme.colorScheme.tertiary
}

@Composable
private fun QuickEditState(model: AppViewModel, project: Project, ticket: Ticket, quick: Editor) {
    val style = MaterialTheme.typography.bodySmall
    val error = MaterialTheme.colorScheme.error
    val conflict = quick.form.conflicts.firstOrNull()
    val failure = quick.failure
    when {
        quick.saving -> LinearProgressIndicator(Modifier.fillMaxWidth())
        conflict != null -> {
            val value = quick.form.saved[conflict].value
            val shown = when (conflict) {
                RepoPaths.STATUS -> project.columns.firstOrNull { it.id == value }?.name
                else -> project.sprints.firstOrNull { it.id == value }?.name
            } ?: value.ifEmpty { stringResource(R.string.none) }
            Text(stringResource(R.string.card_conflict, nameLabel(conflict), shown), color = error, style = style)
            TextButton({ model.dropQuick(ticket.id) }) { Text(stringResource(R.string.field_refresh)) }
        }
        failure != null -> {
            // the reason is more helpful than "some fields have a problem"
            val reason = (quick.problems.values.firstOrNull() ?: failure).show()
            Text(if (failure.id == R.string.save_unknown) reason else stringResource(R.string.card_not_saved, reason), color = error, style = style)
            Row {
                TextButton({ model.retryQuick(ticket.id) }) { Text(stringResource(R.string.retry)) }
                TextButton({ model.dropQuick(ticket.id) }) { Text(stringResource(R.string.discard)) }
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
private fun MoveMenu(model: AppViewModel, project: Project, now: Seen, name: String, moveTo: List<Pair<String, String>>?) {
    // the ticket as it was when the menu was opened
    var opened by remember { mutableStateOf<Seen?>(null) }
    if (model.quickEdits[now.ticket.id] != null) {
        Box(Modifier.padding(vertical = 16.dp))
        return
    }
    val column = project.columnOf(now.ticket).id
    val choices = moveTo ?: project.columns.filter { !it.hidden && it.id != column }.map { it.id to it.name }
    Box {
        IconAction(R.drawable.ic_more, R.string.move_to) { opened = now }
        DropdownMenu(opened != null, { opened = null }) {
            Text(stringResource(R.string.move_to), Modifier.padding(12.dp, 4.dp), style = MaterialTheme.typography.labelMedium)
            choices.forEach { (id, label) -> DropdownMenuItem({ Text(label) }, { opened?.let { model.quickEdit(it, name, id) }; opened = null }) }
        }
    }
}

// Milestones

@Composable
private fun Milestones(model: AppViewModel, data: Version, project: Project) {
    val milestones = project.tickets.values.filter { it.type == TicketType.MILESTONE }.sortedBy { project.isClosed(it) }
    Refreshable(model) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp, 8.dp, 12.dp, 88.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                TextButton({ model.openNew(DraftKind.NEW_TICKET, project.key, TicketType.MILESTONE) }) { Text(stringResource(R.string.new_milestone)) }
            }
            if (milestones.isEmpty()) item { Text(stringResource(R.string.no_milestones), Modifier.padding(16.dp)) }
            items(milestones, { it.id }) { milestone ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    TicketCard(model, data, project, milestone)
                    val children = project.childrenOf(milestone.id)
                    val closed = children.count(project::isClosed)
                    LinearProgressIndicator({ if (children.isEmpty()) 0f else closed.toFloat() / children.size }, Modifier.fillMaxWidth())
                    Text(stringResource(R.string.progress, closed, children.size), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

// Backlog

@Composable
private fun Backlog(model: AppViewModel, data: Version, project: Project) {
    var completing by remember { mutableStateOf<Sprint?>(null) }
    var expanded by rememberSaveable { mutableStateOf(emptyList<String>()) }
    // steps are planned together with their parent, and milestones aren't planned
    val tickets = project.tickets.values.filter { it.type.hasSprint }
    fun sprintOf(ticket: Ticket) = model.shown(ticket, RepoPaths.SPRINT, ticket.sprint.orEmpty())
    val open = project.sprints.filter { it.isOpen }.sortedBy { it != project.activeSprint }
    val openIds = open.map { it.id }
    val choices = open.map { it.id to it.name } + ("" to stringResource(R.string.tab_backlog))

    fun LazyListScope.cards(shown: List<Ticket>) = items(shown, { it.id }) { ticket ->
        Box(Modifier.padding(12.dp, 4.dp)) {
            TicketCard(model, data, project, ticket, moveName = RepoPaths.SPRINT, moveTo = choices.filter { it.first != ticket.sprint.orEmpty() })
        }
    }

    Refreshable(model) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 88.dp)) {
            for (sprint in open) {
                val planned = tickets.filter { sprintOf(it) == sprint.id }
                item("sprint ${sprint.id}") {
                    SprintHeader(model, data, project, sprint, planned) { completing = sprint }
                }
                cards(planned)
            }
            val unplanned = tickets.filter { !project.isClosed(it) && sprintOf(it) !in openIds }
            item("backlog") {
                Row(Modifier.padding(16.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle(stringResource(R.string.tab_backlog), unplanned, Modifier.weight(1f))
                    if (model.isAdmin) TextButton({ model.openNew(DraftKind.NEW_SPRINT, project.key) }) { Text(stringResource(R.string.new_sprint)) }
                }
            }
            cards(unplanned)
            for (sprint in project.sprints.filter { !it.isOpen }.reversed().sortedBy { it.hidden }) {
                val finished = tickets.filter { sprintOf(it) == sprint.id && project.isClosed(it) }
                item("sprint ${sprint.id}") {
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            expanded = if (sprint.id in expanded) expanded - sprint.id else expanded + sprint.id
                        }.padding(16.dp, 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SectionTitle("${sprint.name} · ${stringResource(sprint.stateLabel(project))}", finished, Modifier.weight(1f), damageOf(model, project, sprint))
                        AppIcon(if (sprint.id in expanded) R.drawable.ic_up else R.drawable.ic_down, null)
                    }
                }
                if (sprint.id in expanded) {
                    item("actions ${sprint.id}") {
                        Column(Modifier.padding(horizontal = 16.dp)) {
                            SprintDetails(sprint)
                            if (model.isAdmin) Row {
                                EditSprintButton(model, project, sprint)
                                if (sprint.hidden) {
                                    TextButton({ model.hideSprint(project.key, sprint.id, false, data) }, enabled = !model.working) { Text(stringResource(R.string.restore)) }
                                } else {
                                    TextButton({ model.reopenSprint(project.key, sprint.id) }, enabled = !model.working) { Text(stringResource(R.string.reopen)) }
                                }
                            }
                        }
                    }
                    cards(finished)
                }
            }
        }
    }
    completing?.let { sprint ->
        CompleteSprintDialog(
            unfinished = tickets.count { it.sprint == sprint.id && !project.isClosed(it) },
            sprint = sprint,
            planned = open.filter { it != project.activeSprint && it.id != sprint.id },
            enabled = !model.working,
            onDismiss = { completing = null },
        ) { model.completeSprint(project.key, sprint.id, it) }
    }
}

@Composable
private fun SectionTitle(title: String, tickets: List<Ticket>, modifier: Modifier, damage: Int? = null) = Column(modifier) {
    Text(title, style = MaterialTheme.typography.titleSmall)
    Text(stringResource(R.string.ticket_total, tickets.size), style = MaterialTheme.typography.bodySmall)
    if (damage != null) Text(stringResource(damage), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
}

private fun damageOf(model: AppViewModel, project: Project, sprint: Sprint) = when {
    !project.isDamaged(sprint) -> null
    model.isAdmin -> R.string.damaged_sprint
    else -> R.string.damaged_sprint_regular
}

@Composable
private fun SprintHeader(
    model: AppViewModel, data: Version, project: Project, sprint: Sprint, tickets: List<Ticket>, onComplete: () -> Unit,
) = Column(Modifier.padding(16.dp, 8.dp)) {
    SectionTitle("${sprint.name} · ${stringResource(sprint.stateLabel(project))}", tickets, Modifier.fillMaxWidth(), damageOf(model, project, sprint))
    SprintDetails(sprint)
    if (model.isAdmin) Row(Modifier.horizontalScroll(rememberScrollState())) {
        EditSprintButton(model, project, sprint)
        if (sprint == project.activeSprint) {
            TextButton({ model.stopSprint(project.key, sprint.id) }, enabled = !model.working) { Text(stringResource(R.string.stop)) }
            TextButton(onComplete, enabled = !model.working) { Text(stringResource(R.string.complete)) }
        } else {
            TextButton({ model.hideSprint(project.key, sprint.id, true, data) }, enabled = !model.working) { Text(stringResource(R.string.remove)) }
            TextButton({ model.startSprint(project.key, sprint.id) }, enabled = !model.working && project.activeSprint == null) {
                Text(stringResource(R.string.start))
            }
        }
    }
}

fun Sprint.stateLabel(project: Project) = when {
    hidden -> R.string.sprint_removed
    completed -> R.string.sprint_completed
    this == project.activeSprint -> R.string.sprint_active
    else -> R.string.sprint_planned
}

@Composable
private fun EditSprintButton(model: AppViewModel, project: Project, sprint: Sprint) =
    TextButton({ model.open(Screen.Edit(FormKey(DraftKind.SPRINT, project.key, sprint.id))) }) { Text(stringResource(R.string.edit)) }

@Composable
private fun SprintDetails(sprint: Sprint) {
    val dates = listOfNotNull(sprint.start, sprint.end).joinToString(" – ") { formatDate(it) }
    listOf(dates, sprint.goal).filter { it.isNotEmpty() }.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
}

@Composable
private fun CompleteSprintDialog(
    unfinished: Int, sprint: Sprint, planned: List<Sprint>, enabled: Boolean,
    onDismiss: () -> Unit, onComplete: (String?) -> Unit,
) {
    var target by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.complete_title, sprint.name)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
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
        confirmButton = { TextButton({ onDismiss(); onComplete(target) }, enabled = enabled) { Text(stringResource(R.string.complete)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

// Ticket list

@Composable
private fun TicketList(model: AppViewModel, data: Version, project: Project) {
    var search by rememberSaveable { mutableStateOf("") }
    var mine by rememberSaveable { mutableStateOf(false) }
    var onlyOpen by rememberSaveable { mutableStateOf(false) }
    var type by rememberSaveable { mutableStateOf<TicketType?>(null) }
    val me = model.account?.login
    val tickets = project.tickets.values.filter { ticket ->
        (!onlyOpen || !project.isClosed(ticket)) && (type == null || ticket.type == type) &&
            (!mine || ticket.assignee.equals(me, ignoreCase = true)) &&
            (search.isBlank() || listOf(ticket.id, ticket.name, ticket.assignee.orEmpty()).any { it.contains(search.trim(), ignoreCase = true) })
    }.sortedByDescending { it.number }
    OutlinedTextField(
        search, { search = it }, Modifier.fillMaxWidth().padding(16.dp, 8.dp), singleLine = true,
        label = { Text(stringResource(R.string.search)) },
    )
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
        FilterChip(mine, { mine = !mine }, { Text(stringResource(R.string.assigned_to_me)) })
        FilterChip(onlyOpen, { onlyOpen = !onlyOpen }, { Text(stringResource(R.string.only_open)) })
        TicketType.entries.forEach { FilterChip(type == it, { type = if (type == it) null else it }, { Text(stringResource(it.label)) }) }
    }
    Refreshable(model) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp, 8.dp, 12.dp, 88.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (tickets.isEmpty()) item { Text(stringResource(R.string.no_tickets), Modifier.padding(16.dp)) }
            items(tickets, { it.id }) { TicketCard(model, data, project, it) }
        }
    }
}

@Composable
fun SprintScreen(model: AppViewModel, key: FormKey) =
    FormScreen(model, key, stringResource(if (key.isNew) R.string.new_sprint else R.string.field_sprint)) { data, editor ->
        val project = data.project(key.project)
        key.folder?.let { folder -> Damages(model, data, project, project?.damaged.orEmpty().filter { it.startsWith("$folder/") }) }
        TextFormField(editor, RepoPaths.NAME)
        TextFormField(editor, RepoPaths.GOAL, lines = 2)
        DateFormField(editor, RepoPaths.START)
        DateFormField(editor, RepoPaths.END)
    }

@Composable
fun Form(content: @Composable () -> Unit) =
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), Arrangement.spacedBy(8.dp)) { content() }

/** Warns about files that were changed without the app. The next save accepts the values the user has seen here. */
@Composable
fun Damages(model: AppViewModel, data: Version, project: Project?, paths: List<String>) {
    // comments show their own warning
    val shown = paths.filter { "/${RepoPaths.COMMENTS}/" !in it }
    LaunchedEffect(shown, data) { model.damageShown(shown, data) }
    for (path in shown) {
        val parts = path.split('/')
        val owner = project?.let { all ->
            when (parts[2]) {
                RepoPaths.COLUMNS -> all.columns.firstOrNull { it.id == parts[3] }?.name
                RepoPaths.FIELDS -> all.fields.firstOrNull { it.id == parts[3] }?.name
                RepoPaths.SPRINTS -> all.sprints.firstOrNull { it.id == parts[3] }?.name
                else -> null
            }
        }
        val file = data.file(path)
        val tooLarge = file?.tooLarge == true
        val name = nameLabel(if (parts.size > 4) parts.drop(4).joinToString("/") else parts.last(), project)
        Card(Modifier.fillMaxWidth().testTag("damage-${parts.last()}")) {
            Column(Modifier.padding(12.dp), Arrangement.spacedBy(4.dp)) {
                Text(stringResource(if (tooLarge) R.string.too_large else R.string.damaged, listOfNotNull(owner, name).joinToString(": ")), color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                if (!tooLarge) Text(stringResource(R.string.damaged_now, file?.value.orEmpty().ifEmpty { stringResource(R.string.none) }))
                Text(stringResource(if (tooLarge) R.string.too_large_help else R.string.damaged_help))
            }
        }
    }
}
