package com.just4apps.tickets.model

import kotlinx.serialization.json.JsonObject

/** Everything in the repository as of one commit. [files] maps each path to its Git blob ID. */
class Snapshot(
    val commit: String,
    val files: Map<String, String>,
    val docs: Map<String, JsonObject>,
    /** Files that aren't valid JSON, for example after a manual edit */
    val unreadable: List<String> = emptyList(),
) {
    val projects: List<Project> by lazy {
        docs.filterKeys(Paths::isProject).map { (path, doc) -> Project(path.split('/')[1], doc) }.sortedBy { it.key }
    }
    val tickets: Map<String, Ticket> by lazy {
        docs.filterKeys(Paths::isTicket).map { (path, doc) -> Ticket(Paths.idOf(path), doc) }.associateBy { it.key }
    }

    fun project(key: String): Project? = docs[Paths.project(key)]?.let { Project(key, it) }

    fun ticketsOf(project: String): List<Ticket> =
        tickets.values.filter { it.project == project }.sortedWith(compareBy({ it.priority }, { it.number }))

    fun childrenOf(key: String): List<Ticket> = tickets.values.filter { it.parent == key }.sortedBy { it.number }

    fun sprintsOf(project: String): List<Sprint> =
        docs.filterKeys { Paths.isSprint(it) && it.startsWith("projects/$project/") }
            .map { (path, doc) -> Sprint(Paths.idOf(path), doc) }
            .sortedWith(compareBy({ it.doc.text(F.CREATED_AT) }, { it.id }))

    fun activeSprint(project: String): Sprint? = sprintsOf(project).firstOrNull { it.state == SprintState.ACTIVE }

    /** Epics are not in sprints, and subtasks follow their parent */
    fun sprintOf(ticket: Ticket): String? = when (ticket.type) {
        TicketType.EPIC -> null
        TicketType.SUBTASK -> ticket.parent?.let { tickets[it] }?.takeIf { it.type.isStandard }?.sprint
        else -> ticket.sprint
    }

    fun isDone(ticket: Ticket): Boolean = project(ticket.project)?.status(ticket.status)?.done == true

    /** Unfinished subtasks. They have no sprint of their own, so they get lost if their parent is left behind in one. */
    fun openSubtasksOf(ticket: Ticket): List<Ticket> =
        childrenOf(ticket.key).filter { it.type == TicketType.SUBTASK && !it.archived && !isDone(it) }

    /** Subtasks that keep a sprint from being completed, because their finished parents would stay in it */
    fun openSubtasksOfFinished(sprint: String): List<Ticket> =
        tickets.values.filter { it.type.isStandard && it.sprint == sprint && isDone(it) }.flatMap(::openSubtasksOf).sortedBy { it.number }

    /** Whether the ticket has to be planned: it has no sprint, or its sprint is over but there is still work to do */
    fun inBacklog(ticket: Ticket): Boolean {
        if (!ticket.type.isStandard || ticket.archived) return false
        val sprint = sprintsOf(ticket.project).firstOrNull { it.id == ticket.sprint } ?: return true
        return sprint.state == SprintState.COMPLETED && (!isDone(ticket) || openSubtasksOf(ticket).isNotEmpty())
    }

    fun commentsOf(ticket: String): List<Comment> =
        docs.filterKeys { it.startsWith(Paths.comments(ticket)) }
            .map { (path, doc) -> Comment(Paths.idOf(path), doc) }
            .sortedWith(compareBy({ it.createdAt }, { it.id }))

    /** Uses the files and not the tickets, so the number of an unreadable ticket is never reused */
    fun nextTicketNumber(project: String): Int =
        (files.keys.filter { it.startsWith("projects/$project/tickets/") }
            .maxOfOrNull { Paths.idOf(it).substringAfterLast('-').toIntOrNull() ?: 0 } ?: 0) + 1
}
