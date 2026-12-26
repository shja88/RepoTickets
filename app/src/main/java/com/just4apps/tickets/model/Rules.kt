package com.just4apps.tickets.model

import com.just4apps.tickets.R
import java.time.format.DateTimeParseException
import kotlinx.serialization.json.JsonObject
import java.time.LocalDate

/** A text from the resources, so code without access to them can explain what went wrong */
data class UiText(val id: Int, val args: List<Any> = emptyList()) {
    constructor(id: Int, vararg args: Any) : this(id, args.toList())
}

/** A problem to show to the user */
open class UserError(val text: UiText) : Exception("message ${text.id} ${text.args}") {
    constructor(id: Int, vararg args: Any) : this(UiText(id, args.toList()))
}

/** Checks what is about to be saved against the newest saved data. The result maps fields to problems. */
object Rules {
    val PROJECT_KEY = Regex("[A-Z][A-Z0-9]{1,9}")

    fun check(path: String, new: JsonObject, old: JsonObject?, data: Snapshot): Map<String, UiText> = when {
        Paths.isTicket(path) -> ticket(Ticket(Paths.idOf(path), new), old?.let { Ticket(Paths.idOf(path), it) }, data)
        Paths.isProject(path) -> project(Project(path.split('/')[1], new), data)
        Paths.isSprint(path) -> sprint(Sprint(Paths.idOf(path), new))
        Paths.isComment(path) -> if (new.text(F.BODY).isBlank()) mapOf(F.BODY to UiText(R.string.error_required)) else emptyMap()
        else -> emptyMap()
    }

    fun ticket(new: Ticket, old: Ticket?, data: Snapshot): Map<String, UiText> = buildMap {
        if (new.title.isBlank()) put(F.TITLE, UiText(R.string.error_required))
        if (data.project(new.project)?.status(new.status) == null) put(F.STATUS, UiText(R.string.error_status_gone))
        val points = new.doc.text(F.POINTS)
        if (points.isNotEmpty() && new.points == null) {
            put(F.POINTS, UiText(R.string.error_points))
        }
        if (new.type.isStandard && new.sprint != null && new.sprint != old?.sprint) {
            val sprint = data.sprintsOf(new.project).firstOrNull { it.id == new.sprint }
            if (sprint == null || sprint.state == SprintState.COMPLETED) put(F.SPRINT, UiText(R.string.error_sprint_over))
        }
        // older problems in the hierarchy must not block unrelated edits
        if (old == null || new.type != old.type || new.parent != old.parent) {
            parentProblem(new, data)?.let { put(F.PARENT, it) }
            val misfits = data.childrenOf(new.key).filter { !canContain(new.type, it.type) }
            if (misfits.isNotEmpty()) put(F.TYPE, UiText(R.string.error_type_children, misfits.joinToString(", ") { it.key }))
        }
    }

    fun canContain(parent: TicketType, child: TicketType) =
        parent == TicketType.EPIC && child.isStandard || parent.isStandard && child == TicketType.SUBTASK

    private fun parentProblem(ticket: Ticket, data: Snapshot): UiText? {
        val parentKey = ticket.parent
            ?: return if (ticket.type == TicketType.SUBTASK) UiText(R.string.error_subtask_parent) else null
        if (ticket.type == TicketType.EPIC) return UiText(R.string.error_epic_parent)
        val parent = data.tickets[parentKey]
        return when {
            parent == null || parent.project != ticket.project || parent.key == ticket.key -> UiText(R.string.error_parent_gone)
            canContain(parent.type, ticket.type) -> null
            ticket.type == TicketType.SUBTASK -> UiText(R.string.error_subtask_parent)
            else -> UiText(R.string.error_parent_epic)
        }
    }

    private fun project(new: Project, data: Snapshot): Map<String, UiText> = buildMap {
        if (new.name.isBlank()) put(F.NAME, UiText(R.string.error_required))
        val names = new.statuses.map { it.name.trim().lowercase() }
        val used = data.ticketsOf(new.key).groupingBy { it.status }.eachCount()
        val removed = data.project(new.key)?.statuses.orEmpty().filter { new.status(it.id) == null }
        val removedInUse = removed.firstOrNull { it.id in used }
        when {
            names.isEmpty() -> put(F.STATUSES, UiText(R.string.error_no_statuses))
            names.any { it.isEmpty() } -> put(F.STATUSES, UiText(R.string.error_status_name))
            names.toSet().size < names.size -> put(F.STATUSES, UiText(R.string.error_status_duplicate))
            removedInUse != null ->
                put(F.STATUSES, UiText(R.string.error_status_used, removedInUse.name, used.getValue(removedInUse.id)))
        }
    }

    private fun sprint(new: Sprint): Map<String, UiText> = buildMap {
        if (new.name.isBlank()) put(F.NAME, UiText(R.string.error_required))
        val start = new.startDate?.let(::parseDate)
        val end = new.endDate?.let(::parseDate)
        // possible after a manual edit of the file
        if (new.startDate != null && start == null) put(F.START_DATE, UiText(R.string.error_date))
        if (new.endDate != null && end == null) put(F.END_DATE, UiText(R.string.error_date))
        if (start != null && end != null && end < start) put(F.END_DATE, UiText(R.string.error_end_date))
    }

    private fun parseDate(text: String): LocalDate? = try {
        LocalDate.parse(text)
    } catch (_: DateTimeParseException) {
        null
    }
}
