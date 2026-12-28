package com.just4apps.tickets.repo

import com.just4apps.tickets.FakeGitHub
import com.just4apps.tickets.data.Author
import com.just4apps.tickets.data.GitClient
import com.just4apps.tickets.data.Repo
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

/** Drafts that are stored as text, read again by a new process, and saved then */
class DraftTest {
    private val gitHub = FakeGitHub()
    private val url = gitHub.start()

    /** What the device stores */
    private var stored = "[]"

    private fun repository() = Repository(GitClient("token-alice", url), Repo("alice", "work", "main", canWrite = true, archived = false), Repo("alice", "work-tickets", "main", canWrite = true, archived = false), Author("alice", 1))
    private fun tracker() = Tracker(repository(), "alice")
    private fun store(draft: Draft) { stored = Draft.listToText(listOf(draft)) }
    private fun reopen() = Draft.listFromText(stored).single()

    @Before
    fun createProject() = runBlocking<Unit> {
        gitHub.setUp()
        tracker().run { createProject(NewItem(newCreated()), "app", "App") }
    }

    @After
    fun close() = gitHub.stop()

    private fun loseConnection(save: suspend () -> Unit) {
        gitHub.goOfflineAfterMove = true
        assertThrows(UnknownOutcomeError::class.java) { runBlocking { save() } }
        gitHub.offline = false
    }

    @Test
    fun everythingIsReadAsWritten() {
        val created = Created("random", "2026-12-27T10:00:00Z", "alice")
        val drafts = listOf(
            Draft(DraftKind.NEW_PROJECT, "", values = mapOf("name" to "A \"quoted\"\n\uD83D\uDDBC"), created = created),
            Draft(DraftKind.TICKET, "app", "app-1", values = mapOf("name" to "", "fields/f" to "null"), base = mapOf("name" to "1", "fields/f" to "2")),
            Draft(DraftKind.NEW_TICKET, "app", type = TicketType.BUG, created = created, sent = listOf(mapOf("name" to "a"), emptyMap())),
            Draft(DraftKind.COMMENT, "app", "app-1", "2026-12-27T10-15-30.123Z_a_b", values = mapOf("text" to "x"), base = mapOf("text" to "1")),
        )
        assertEquals(drafts, Draft.listFromText(Draft.listToText(drafts)))
        assertEquals(4, drafts.map { it.key }.toSet().size)
    }

    @Test
    fun unknownDraftsAreSkipped() {
        assertEquals(emptyList<Draft>(), Draft.listFromText("no JSON"))
        assertEquals(emptyList<Draft>(), Draft.listFromText("{}"))
        val known = """{"kind":"ticket","project":"app","id":"app-1"}"""
        assertEquals("app-1", Draft.listFromText("""[1,{"kind":"later"},{"kind":"new-ticket"},{"kind":"comment","id":"app-1"},$known]""").single().id)
    }

    @Test
    fun newTicketIsNotCreatedTwiceAfterARestart() = runBlocking<Unit> {
        val ticket = NewTicket("app", TicketType.TASK, tracker().newCreated())
        val values = mapOf("name" to "One", "description" to "Text")
        ticket.beforeSending = { store(Draft.of(ticket, values)) }
        loseConnection { tracker().createTicket(ticket, values) }

        // somebody else changes the description before Alice comes back and changes the name
        gitHub.push("bob", "Change", mapOf("${RepoPaths.ticket("app-1")}/description" to HashedFile.encode("Bob's")))
        val draft = reopen()
        assertEquals(values, draft.values)
        assertEquals("app-1", tracker().createTicket(draft.toNewTicket(), mapOf("name" to "Two")))
        assertEquals("Two" to "Bob's", repository().refresh().project("app")!!.tickets.values.single().let { it.name to it.description })
    }

    @Test
    fun newCommentIsNotAddedTwiceAfterARestart() = runBlocking<Unit> {
        tracker().createTicket(NewTicket("app", TicketType.TASK, tracker().newCreated()), mapOf("name" to "One"))
        val comment = NewComment("app-1")
        comment.beforeSending = { store(Draft.of(comment, "Hello")) }
        loseConnection { tracker().addComment(comment, "Hello") }

        val draft = reopen()
        tracker().addComment(draft.toNewComment(), draft.values.getValue("text"))
        assertEquals(listOf("Hello"), repository().refresh().ticket("app-1")!!.comments.map { it.text })
    }

    @Test
    fun newSprintIsNotCreatedTwiceAfterARestart() = runBlocking<Unit> {
        val sprint = NewItem(tracker().newCreated())
        val values = mapOf("name" to "One")
        sprint.beforeSending = { store(Draft.of(sprint, DraftKind.NEW_SPRINT, "app", values)) }
        loseConnection { ProjectTracker(repository(), "app").createSprint(sprint, values) }

        ProjectTracker(repository(), "app").createSprint(reopen().toNewItem(), mapOf("name" to "Two"))
        assertEquals("Two", repository().refresh().project("app")!!.sprints.single().name)
    }

    @Test
    fun newFieldKeepsChangesByOthersAfterARestart() = runBlocking<Unit> {
        val field = NewItem(tracker().newCreated())
        field.beforeSending = { store(Draft.of(field, DraftKind.NEW_FIELD, "app", mapOf("name" to "Points"))) }
        suspend fun add(draft: NewItem) = ProjectTracker(repository(), "app").addField(draft, "Points", FieldType.INT, setOf(TicketType.BUG))
        loseConnection { add(field) }

        gitHub.push("bob", "Change", mapOf("${RepoPaths.field("app", field.id)}/name" to HashedFile.encode("Size")))
        add(reopen().toNewItem())
        assertEquals("Size", repository().refresh().project("app")!!.fields.single().name)
    }

    @Test
    fun conflictIsNoticedAfterARestart() = runBlocking<Unit> {
        tracker().createTicket(NewTicket("app", TicketType.TASK, tracker().newCreated()), mapOf("name" to "One"))
        val path = "${RepoPaths.ticket("app-1")}/name"
        store(Draft(DraftKind.TICKET, "app", "app-1", values = mapOf("name" to "Two"), base = mapOf("name" to repository().refresh().blob(path))))
        gitHub.push("bob", "Change", mapOf(path to HashedFile.encode("Bob's")))
        val draft = reopen()
        val error = assertThrows(ConflictError::class.java) { runBlocking { tracker().saveTicket(draft.id, draft.values, draft.base) } }
        assertEquals(setOf(path), error.paths)
    }
}
