package com.just4apps.tickets.repo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectTest {
    private val app = Project.newFiles("app", "App", Created("random", "2026-12-27T10:00:00Z", "alice"))

    private fun ticket(id: String, type: String, vararg files: Pair<String, String>) =
        (mapOf("type" to type) + files).mapKeys { "${RepoPaths.ticket(id)}/${it.key}" }

    private fun encoded(files: Map<String, String>) = files.mapValues { HashedFile.encode(it.value) }
    private fun project(vararg files: Map<String, String>) =
        Project.all(encoded(files.fold(app) { all, more -> all + more })).single()

    @Test
    fun newProjectHasTheDefaultColumns() {
        val project = project()
        assertEquals("App", project.name)
        assertEquals("alice", project.created.user)
        assertEquals(Column.DEFAULTS, project.columns)
        assertEquals(listOf("done", "wont-do"), project.columns.filter { it.closed }.map { it.id })
        assertEquals(listOf("in-progress"), project.columns.filter { it.canBeHidden }.map { it.id })
        assertEquals("app-1", project.nextTicketId)
        assertEquals(emptyList<String>(), project.damaged)
    }

    @Test
    fun readsATicket() {
        val project = project(
            ticket("app-7", "milestone", "name" to "First release"),
            ticket(
                "app-10", "bug", "name" to "Login fails", "description" to "Steps:\n1. Open", "assignee" to "bob", "status" to "in-progress",
                "parent" to "app-7", "sprint" to "s1", "fields/f1" to "high",
                "comments/2026-12-27T10-15-31.000Z_bob" to "edited:\nSecond",
                "comments/2026-12-27T10-15-30.000Z_alice" to "edited: 2026-12-27T11:02:00Z\nFirst",
                "comments/notes.txt" to "not a comment",
            ),
        )
        val bug = project.tickets.getValue("app-10")
        assertEquals(TicketType.BUG, bug.type)
        assertEquals("Login fails", bug.name)
        assertEquals("Steps:\n1. Open", bug.description)
        assertEquals("bob", bug.assignee)
        assertEquals("In progress", project.columnOf(bug).name)
        assertEquals("s1", bug.sprint)
        assertEquals("high", bug.valueOf("f1"))
        assertEquals("", bug.valueOf("unknown"))
        assertEquals(listOf("First", "Second"), bug.comments.map { it.text })
        assertEquals(listOf(bug), project.childrenOf("app-7"))
        assertEquals(listOf("app-7", "app-10"), project.tickets.keys.toList())
        assertEquals("app-11", project.nextTicketId)
    }

    @Test
    fun highestPossibleNumberDoesNotHideNewTickets() {
        val last = ticket("app-999999999", "task")
        assertEquals("app-1", project(last).nextTicketId)
        assertEquals("app-3", project(last, ticket("app-1", "task"), ticket("app-2", "unknown type"), ticket("app-5", "task")).nextTicketId)
        assertEquals("app-999999999", project(ticket("app-999999998", "task")).nextTicketId)
    }

    @Test
    fun hierarchyFollowsTheDesign() {
        val allowed = TicketType.entries.associateWith { parent -> TicketType.entries.filter(parent::canContain) }
        assertEquals(
            mapOf(
                TicketType.MILESTONE to listOf(TicketType.TASK, TicketType.BUG),
                TicketType.TASK to listOf(TicketType.STEP),
                TicketType.BUG to listOf(TicketType.STEP),
                TicketType.STEP to emptyList(),
            ),
            allowed,
        )
        assertEquals(listOf(TicketType.STEP), TicketType.entries.filter { it.needsParent })
    }

    @Test
    fun nothingDisappearsAfterChangesWithoutTheApp() {
        val column = RepoPaths.column("app", "review")
        val files = encoded(
            app.filterKeys { "/columns/done/" !in it } + mapOf(
                "$column/name" to "Review", "$column/position" to "1", "$column/hidden" to "yes",
                "${RepoPaths.column("app", "to-do")}/hidden" to "yes",
            ) + ticket("app-1", "task", "status" to "gone") + ticket("app-2", "unknown type") + ticket("other-9", "task"),
        ) + mapOf("${RepoPaths.ticket("app-1")}/name" to "By hand")
        val project = Project.all(files).first { it.key == "app" }
        assertEquals(listOf("to-do", "in-progress", "review", "done", "wont-do"), project.columns.map { it.id })
        assertEquals(listOf("review"), project.columns.filter { it.hidden }.map { it.id })

        val ticket = project.tickets.values.single()
        assertEquals("By hand", ticket.name)
        assertEquals(listOf("projects/app/tickets/app-1/name"), ticket.damaged)
        assertEquals(emptyList<String>(), project.damaged)
        assertEquals("to-do", project.columnOf(ticket).id)
        assertEquals(listOf("app-2"), project.unreadable)
        assertEquals("app-3", project.nextTicketId)
    }

    @Test
    fun fieldsAreShownForTheirTypesInOrder() {
        fun field(id: String, position: Int, hidden: String = "no") = mapOf(
            "name" to id, "type" to "int", "position" to "$position", "hidden" to hidden, "used-by/bug" to "yes", "used-by/task" to "no",
        ).mapKeys { "${RepoPaths.field("app", id)}/${it.key}" }
        val project = project(field("a", 2), field("b", 1), field("c", 0, hidden = "yes"))
        assertEquals(listOf("b", "a"), project.fieldsOf(TicketType.BUG).map { it.id })
        assertEquals(emptyList<Field>(), project.fieldsOf(TicketType.TASK))
        assertEquals(3, project.fields.size)
    }

    @Test
    fun completedSprintIsNotActive() {
        fun sprint(completed: String) = mapOf(
            "projects/app/active-sprint" to "s1", "${RepoPaths.sprint("app", "s1")}/name" to "One", "${RepoPaths.sprint("app", "s1")}/completed" to completed,
        )
        assertEquals("One", project(sprint("no")).activeSprint?.name)
        assertNull(project(sprint("yes")).activeSprint)
        assertTrue(project(sprint("yes")).sprints.single().completed)
        assertFalse(project(sprint("")).sprints.single().completed)
        assertNull(project(sprint("no"), mapOf("${RepoPaths.sprint("app", "s1")}/hidden" to "yes")).activeSprint)
    }

    @Test
    fun damagedParentsNeverFormACircle() {
        val project = project(
            ticket("app-1", "task", "parent" to "app-2"), ticket("app-2", "task", "parent" to "app-1"),
            ticket("app-3", "step", "parent" to "app-3"), ticket("app-4", "milestone", "parent" to "app-1"),
            ticket("app-5", "bug", "parent" to "app-4"), ticket("app-6", "step", "parent" to "app-5"),
        )
        assertEquals(listOf(null, null, null, null, "app-4", "app-5"), project.tickets.values.map { it.parent })
        assertEquals(List(3) { emptyList<String>() }, listOf("app-1", "app-2", "app-3").map { id -> project.openInside(id).map { it.id } })
        assertEquals(listOf("app-5", "app-6"), project.openInside("app-4").map { it.id })
    }

    @Test
    fun ticketsStayInAParentWithADamagedType() {
        val project = project(
            ticket("app-1", "task"), ticket("app-2", "task", "parent" to "app-1"), ticket("app-3", "step", "parent" to "app-2"),
            ticket("app-4", "step", "parent" to "app-3"),
        )
        assertEquals(listOf(null, "app-1", "app-2", "app-3"), project.tickets.values.map { it.parent })
        assertEquals(listOf("app-2", "app-3", "app-4"), project.openInside("app-1").map { it.id })
    }
}
