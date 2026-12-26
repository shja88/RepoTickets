package com.just4apps.tickets

import com.just4apps.tickets.data.ConflictError
import com.just4apps.tickets.data.Creation
import com.just4apps.tickets.data.GitHubApi
import com.just4apps.tickets.data.InvalidError
import com.just4apps.tickets.data.NotifyPrefs
import com.just4apps.tickets.data.RepoConnector
import com.just4apps.tickets.data.RepoStore
import com.just4apps.tickets.data.Tickets
import com.just4apps.tickets.model.Describe
import com.just4apps.tickets.model.EditSession
import com.just4apps.tickets.model.F
import com.just4apps.tickets.model.Paths
import com.just4apps.tickets.model.SprintState
import com.just4apps.tickets.model.UserError
import com.just4apps.tickets.model.docOf
import com.just4apps.tickets.model.field
import com.just4apps.tickets.model.flagValue
import com.just4apps.tickets.model.parseDoc
import com.just4apps.tickets.model.parsePoints
import com.just4apps.tickets.model.statuses
import com.just4apps.tickets.model.textValue
import com.just4apps.tickets.model.toJson
import com.just4apps.tickets.notify.Event
import com.just4apps.tickets.notify.EventKind
import com.just4apps.tickets.notify.Events
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Several users working on the same repository, through the real code and a fake GitHub server */
class SavingTest {
    private val gitHub = FakeGitHub()
    private val url = gitHub.start()

    private inner class User(val name: String) {
        val api = GitHubApi("token-$name", url)
        val store = runBlocking { RepoStore(api, RepoConnector.connect(api, REPO).repo) }
        val tickets = Tickets(store, name)

        suspend fun edit(key: String, vararg changes: Pair<String, String>) =
            changes.fold(EditSession.of(store.refresh().tickets.getValue(key).doc)) { session, (field, value) ->
                session.edit(field, textValue(value))
            }

        suspend fun save(key: String, session: EditSession) = tickets.save(Paths.ticket(key), session)
        suspend fun create(title: String, type: String = "task", parent: String? = null) =
            tickets.createTicket("APP", EditSession.of(Tickets.newTicket("todo", type, parent)).edit(F.TITLE, textValue(title)))
    }

    @After
    fun close() = gitHub.stop()

    private suspend inline fun <reified T : Throwable> failsWith(block: suspend () -> Unit): T {
        try {
            block()
        } catch (e: Throwable) {
            if (e is T) return e
            throw e
        }
        throw AssertionError("Nothing was thrown")
    }

    private suspend fun aliceAndBob(): Pair<User, User> {
        val alice = User("alice")
        alice.tickets.createProject("APP", "App")
        alice.create("First")
        return alice to User("bob")
    }

    private fun saved(key: String) = parseDoc(gitHub.files.getValue(Paths.ticket(key)))

    @Test
    fun createsMissingRepositoryAsPrivateAndReusesIt() = runBlocking<Unit> {
        val api = GitHubApi("token-alice", url)
        assertTrue(RepoConnector.connect(api, REPO).created)
        assertEquals(setOf("alice/work"), gitHub.privateRepos)
        assertEquals(setOf(Paths.MARKER), gitHub.files.keys)
        assertFalse(RepoConnector.connect(GitHubApi("token-bob", url), "git@github.com:alice/work.git").created)
        assertEquals(1, gitHub.commits.size)
    }

    @Test
    fun refusesUnsuitableRepositories() = runBlocking<Unit> {
        val api = GitHubApi("token-alice", url)
        gitHub.hiddenRepos += "alice/hidden"
        assertEquals(R.string.error_repo_no_access, failsWith<UserError> { RepoConnector.connect(api, "github.com/alice/hidden") }.text.id)
        assertEquals(R.string.error_repo_other_user, failsWith<UserError> { RepoConnector.connect(api, "github.com/bob/missing") }.text.id)
        gitHub.repos += "alice/code"
        gitHub.push("alice", "Code", mapOf("main.c" to "int main() {}"))
        assertEquals(R.string.error_repo_not_ours, failsWith<UserError> { RepoConnector.connect(api, "github.com/alice/code") }.text.id)
        assertEquals(setOf("main.c"), gitHub.files.keys)
    }

    @Test
    fun readsRepositoryUrls() {
        for (text in listOf("https://github.com/a/b", "https://github.com/a/b.git", "github.com/a/b/", " git@github.com:a/b.git ")) {
            assertEquals("a" to "b", RepoConnector.parseUrl(text))
        }
        // user names of company-managed accounts
        assertEquals("jdoe_acme" to "work", RepoConnector.parseUrl("https://github.com/jdoe_acme/work"))
        for (text in listOf("", "https://gitlab.com/a/b", "https://github.com/a", "https://github.com/a/b/issues", "https://github.com.evil.com/a/b", "https://github.com/a/..")) {
            assertNull(text, RepoConnector.parseUrl(text))
        }
    }

    @Test
    fun differentFieldsAreBothSaved() = runBlocking<Unit> {
        val (alice, bob) = aliceAndBob()
        val aliceEdit = alice.edit("APP-1", F.TITLE to "Better")
        val bobEdit = bob.edit("APP-1", F.PRIORITY to "high")
        alice.save("APP-1", aliceEdit)
        bob.save("APP-1", bobEdit)
        assertEquals(textValue("Better"), saved("APP-1").field(F.TITLE))
        assertEquals(textValue("high"), saved("APP-1").field(F.PRIORITY))
    }

    @Test
    fun oneConflictBlocksTheWholeSave() = runBlocking<Unit> {
        val (alice, bob) = aliceAndBob()
        val aliceEdit = alice.edit("APP-1", F.TITLE to "Alice's")
        val bobEdit = bob.edit("APP-1", F.TITLE to "Bob's", F.PRIORITY to "high")
        alice.save("APP-1", aliceEdit)
        val head = gitHub.head

        val conflict = failsWith<ConflictError> { bob.save("APP-1", bobEdit) }.session
        assertEquals(head, gitHub.head)
        assertEquals(textValue("medium"), saved("APP-1").field(F.PRIORITY))
        assertEquals(setOf(F.TITLE), conflict.conflicts)
        assertEquals(setOf(F.TITLE, F.PRIORITY), conflict.changed)

        bob.save("APP-1", conflict.refresh(F.TITLE).edit(F.TITLE, textValue("Agreed")))
        assertEquals(textValue("Agreed"), saved("APP-1").field(F.TITLE))
        assertEquals(textValue("high"), saved("APP-1").field(F.PRIORITY))
    }

    @Test
    fun noticesASaveInTheVeryLastMoment() = runBlocking<Unit> {
        val (alice, bob) = aliceAndBob()
        val aliceEdit = alice.edit("APP-1", F.TITLE to "Alice's")
        val bobEdit = bob.edit("APP-1", F.TITLE to "Bob's")
        // Alice saves after Bob's app checked for conflicts, just before it moves the branch
        gitHub.beforeMove = { runBlocking { alice.save("APP-1", aliceEdit) } }
        failsWith<ConflictError> { bob.save("APP-1", bobEdit) }
        assertEquals(textValue("Alice's"), saved("APP-1").field(F.TITLE))
    }

    @Test
    fun ticketsCreatedAtTheSameTimeGetDifferentKeys() = runBlocking<Unit> {
        val (alice, bob) = aliceAndBob()
        val keys = listOf(alice, bob, User("alice")).map { user -> async(Dispatchers.IO) { user.create("By ${user.name}") } }.awaitAll()
        assertEquals(setOf("APP-2", "APP-3", "APP-4"), keys.toSet())
        assertEquals(4, alice.store.refresh().tickets.size)
    }

    @Test
    fun lostAnswerDoesNotSaveTwice() = runBlocking<Unit> {
        val (alice, _) = aliceAndBob()
        gitHub.loseNextAnswer = true
        assertEquals("APP-2", alice.create("Second"))
        assertEquals(2, alice.store.refresh().tickets.size)
    }

    @Test
    fun tryingAgainAfterALostConnectionDoesNotCreateTwice() = runBlocking<Unit> {
        val (alice, bob) = aliceAndBob()
        suspend fun loseConnection(action: suspend () -> Unit) {
            gitHub.goOfflineAfterMove = true
            assertEquals(R.string.save_unknown, failsWith<UserError> { action() }.text.id)
            gitHub.offline = false
        }

        val form = EditSession.of(Tickets.newTicket("todo", "task", null)).edit(F.TITLE, textValue("Second"))
        val ticket = Creation()
        loseConnection { alice.tickets.createTicket("APP", form, ticket) }
        bob.create("Third")
        // what was changed in the form before trying again is saved too
        assertEquals("APP-2", alice.tickets.createTicket("APP", form.edit(F.PRIORITY, textValue("high")), ticket))
        assertEquals(listOf("First", "Second", "Third"), bob.store.refresh().tickets.values.sortedBy { it.number }.map { it.title })
        assertEquals(textValue("high"), saved("APP-2").field(F.PRIORITY))

        val comment = Creation()
        loseConnection { alice.tickets.addComment("APP-1", "Hello", comment) }
        assertEquals(1, alice.tickets.addComment("APP-1", "Hello", comment).commentsOf("APP-1").size)

        val sprint = Creation()
        val sprintForm = EditSession.of(docOf(F.NAME to textValue("One")))
        loseConnection { alice.tickets.createSprint("APP", sprintForm, sprint) }
        assertEquals(1, alice.tickets.createSprint("APP", sprintForm, sprint).sprintsOf("APP").size)
    }

    @Test
    fun savingWhatIsAlreadySavedCreatesNoCommit() = runBlocking<Unit> {
        val (alice, bob) = aliceAndBob()
        val aliceEdit = alice.edit("APP-1", F.PRIORITY to "high")
        bob.save("APP-1", bob.edit("APP-1", F.PRIORITY to "high"))
        val commits = gitHub.commits.size
        alice.save("APP-1", aliceEdit)
        assertEquals(commits, gitHub.commits.size)
    }

    @Test
    fun savingTwiceInARowWorksWhenGitHubLagsBehind() = runBlocking<Unit> {
        val (alice, _) = aliceAndBob()
        val before = gitHub.head
        val data = alice.save("APP-1", alice.edit("APP-1", F.TITLE to "Second"))
        val newest = gitHub.head
        gitHub.head = before
        assertEquals(newest, alice.store.refresh().commit)
        gitHub.head = newest
        alice.save("APP-1", EditSession.of(data.tickets.getValue("APP-1").doc).edit(F.TITLE, textValue("Third")))
        assertEquals(textValue("Third"), saved("APP-1").field(F.TITLE))
    }

    @Test
    fun manyFilesAreLoadedInOneDownload() = runBlocking<Unit> {
        val (alice, _) = aliceAndBob()
        gitHub.push("bob", "Many", (2..40).associate { Paths.ticket("APP-$it") to "{\"title\": \"Tïcket $it\", \"status\": \"todo\"}" })
        gitHub.requests.clear()
        assertEquals("Tïcket 40", alice.store.refresh().tickets.getValue("APP-40").title)
        assertEquals(0, gitHub.requests.count { "blobs" in it })
    }

    @Test
    fun damagedFileIsReportedAndItsNumberNotReused() = runBlocking<Unit> {
        val (alice, _) = aliceAndBob()
        gitHub.push("bob", "Oops", mapOf(Paths.ticket("APP-7") to "{ not json"))
        assertEquals(listOf(Paths.ticket("APP-7")), alice.store.refresh().unreadable)
        assertEquals("APP-8", alice.create("Next"))
    }

    @Test
    fun completingASprintMovesUnfinishedTicketsInOneCommit() = runBlocking<Unit> {
        val (alice, bob) = aliceAndBob()
        alice.create("Finished")
        val service = alice.tickets
        for (name in listOf("One", "Two")) service.createSprint("APP", EditSession.of(docOf(F.NAME to textValue(name))))
        val (one, two) = alice.store.refresh().sprintsOf("APP")
        service.startSprint("APP", one.id)
        assertEquals(R.string.error_sprint_active, failsWith<UserError> { bob.tickets.startSprint("APP", two.id) }.text.id)
        alice.save("APP-1", alice.edit("APP-1", F.SPRINT to one.id))
        alice.save("APP-2", alice.edit("APP-2", F.SPRINT to one.id, F.STATUS to "done"))
        val commits = gitHub.commits.size

        val data = service.completeSprint("APP", one.id, two.id)
        assertEquals(commits + 1, gitHub.commits.size)
        assertEquals(two.id, data.tickets.getValue("APP-1").sprint)
        assertEquals(one.id, data.tickets.getValue("APP-2").sprint)
        assertEquals(SprintState.COMPLETED, data.sprintsOf("APP").first().state)
        assertEquals(R.string.error_sprint_changed, failsWith<UserError> { bob.tickets.completeSprint("APP", one.id, null) }.text.id)

        val history = alice.api.history(alice.store.repo, Paths.ticket("APP-1"), 1)
        assertEquals(listOf("Sprint: One → Two"), Describe.historyLines(history.first().message, "APP-1"))
        assertEquals("alice", history.first().login)
    }

    @Test
    fun openWorkIsNotLeftBehindInACompletedSprint() = runBlocking<Unit> {
        val (alice, _) = aliceAndBob()
        alice.create("Part", "subtask", "APP-1")
        alice.tickets.createSprint("APP", EditSession.of(docOf(F.NAME to textValue("One"))))
        val sprint = alice.store.refresh().sprintsOf("APP").single()
        alice.tickets.startSprint("APP", sprint.id)
        alice.save("APP-1", alice.edit("APP-1", F.SPRINT to sprint.id, F.STATUS to "done"))

        val refused = failsWith<UserError> { alice.tickets.completeSprint("APP", sprint.id, null) }.text
        assertEquals(R.string.error_open_subtasks to listOf<Any>("APP-2"), refused.id to refused.args.toList())
        alice.save("APP-2", alice.edit("APP-2", F.STATUS to "done"))
        val completed = alice.tickets.completeSprint("APP", sprint.id, null)
        assertFalse(completed.inBacklog(completed.tickets.getValue("APP-1")))

        // reopening the ticket or its subtask brings it back
        val part = alice.save("APP-2", alice.edit("APP-2", F.STATUS to "todo"))
        assertTrue(part.inBacklog(part.tickets.getValue("APP-1")))
        alice.save("APP-2", alice.edit("APP-2", F.STATUS to "done"))
        val reopened = alice.save("APP-1", alice.edit("APP-1", F.STATUS to "todo"))
        assertTrue(reopened.inBacklog(reopened.tickets.getValue("APP-1")))
    }

    @Test
    fun invalidDateInASprintFileIsAFieldProblem() = runBlocking<Unit> {
        val (alice, _) = aliceAndBob()
        val path = Paths.sprint("APP", "s1")
        gitHub.push("bob", "By hand", mapOf(path to "{\"name\": \"One\", \"startDate\": \"2026-1-5\"}"))
        val edit = EditSession.of(alice.store.refresh().docs.getValue(path)).edit(F.GOAL, textValue("Goal"))
        assertEquals(setOf(F.START_DATE), failsWith<InvalidError> { alice.tickets.save(path, edit) }.fields.keys)
        alice.tickets.save(path, edit.edit(F.START_DATE, textValue("2026-01-05")))
    }

    @Test
    fun storyPointsAcceptBothDecimalSeparators() {
        assertEquals(0.5, parsePoints("0,5")!!, 0.0)
        assertEquals(0.5, parsePoints("0.5")!!, 0.0)
        assertEquals(13.0, parsePoints("13")!!, 0.0)
        for (text in listOf("", "5d", "1e5", "-1", "NaN", "1,2,3", ".")) assertNull(text, parsePoints(text))
    }

    @Test
    fun hierarchyFollowsTheRules() = runBlocking<Unit> {
        val (alice, _) = aliceAndBob()
        val epic = alice.create("Epic", "epic")
        val story = alice.create("Story", "story", epic)
        alice.create("Part", "subtask", story)
        assertEquals(setOf(F.PARENT), failsWith<InvalidError> { alice.create("Part", "subtask", epic) }.fields.keys)
        assertEquals(setOf(F.PARENT), failsWith<InvalidError> { alice.create("Part", "subtask") }.fields.keys)
        assertEquals(setOf(F.PARENT), failsWith<InvalidError> { alice.create("Task", "task", story) }.fields.keys)
        val change = alice.edit(epic, F.TYPE to "task")
        // archived tickets aren't shown inside the epic, so the message has to name them
        alice.tickets.save(Paths.ticket(story), alice.edit(story).edit(F.ARCHIVED, flagValue(true)))
        val problem = failsWith<InvalidError> { alice.save(epic, change) }.fields
        assertEquals(setOf(F.TYPE), problem.keys)
        assertEquals(listOf<Any>(story), problem.getValue(F.TYPE).args.toList())
    }

    @Test
    fun usedStatusCannotBeRemoved() = runBlocking<Unit> {
        val (alice, bob) = aliceAndBob()
        val project = alice.store.refresh().project("APP")!!
        val statuses = project.doc.field(F.STATUSES).statuses()
        suspend fun removeStatus(id: String) = alice.tickets.save(
            Paths.project("APP"), EditSession.of(project.doc).edit(F.STATUSES, statuses.filter { it.id != id }.toJson()),
        )
        bob.save("APP-1", bob.edit("APP-1", F.STATUS to "in-progress"))
        assertEquals(setOf(F.STATUSES), failsWith<InvalidError> { removeStatus("in-progress") }.fields.keys)
        removeStatus("todo")
        // Bob still sees the removed status
        val move = bob.store.snapshot.value!!.tickets.getValue("APP-1").doc
        assertEquals(setOf(F.STATUS), failsWith<InvalidError> { bob.save("APP-1", EditSession.of(move).edit(F.STATUS, textValue("todo"))) }.fields.keys)
    }

    @Test
    fun onlyTheAuthorDeletesAComment() = runBlocking<Unit> {
        val (alice, bob) = aliceAndBob()
        val comment = alice.tickets.addComment("APP-1", "Hello").commentsOf("APP-1").single()
        failsWith<UserError> { bob.tickets.deleteComment("APP-1", comment.id) }
        alice.tickets.deleteComment("APP-1", comment.id)
        assertEquals(0, bob.store.refresh().commentsOf("APP-1").size)
    }

    @Test
    fun archivedTicketCanBeRestored() = runBlocking<Unit> {
        val (alice, bob) = aliceAndBob()
        val doc = alice.store.refresh().tickets.getValue("APP-1").doc
        val archived = alice.save("APP-1", EditSession.of(doc).edit(F.ARCHIVED, flagValue(true))).tickets.getValue("APP-1")
        assertTrue(archived.archived)
        bob.save("APP-1", EditSession.of(archived.doc).edit(F.ARCHIVED, flagValue(false)))
        assertEquals(doc, saved("APP-1"))
    }

    @Test
    fun notifiesOnlyAboutWhatTheUserChose() = runBlocking<Unit> {
        val (alice, bob) = aliceAndBob()
        val all = NotifyPrefs(assigned = true, changes = true, comments = true, newTickets = true)
        suspend fun eventsForAlice(prefs: NotifyPrefs = all, action: suspend () -> Unit): List<Event> {
            val from = gitHub.head!!
            action()
            val commits = alice.api.commitsSince(alice.store.repo, from, gitHub.head!!)!!
            return commits.flatMap { commit ->
                Events.of(
                    alice.api.files(alice.store.repo, commit.parent!!), alice.api.files(alice.store.repo, commit.sha),
                    commit.login!!, "alice", prefs,
                ) { parseDoc(alice.api.blob(alice.store.repo, it)) }
            }
        }
        assertEquals(EventKind.CREATED, eventsForAlice { bob.create("Bob's") }.single().kind)
        assertEquals(0, eventsForAlice(all.copy(newTickets = false)) { bob.create("Quiet") }.size)
        assertEquals(0, eventsForAlice { bob.save("APP-2", bob.edit("APP-2", F.PRIORITY to "low")) }.size)
        assertEquals(
            listOf(Event(EventKind.ASSIGNED, "APP-2", "Bob's", "bob")),
            eventsForAlice { bob.save("APP-2", bob.edit("APP-2", F.ASSIGNEE to "alice")) },
        )
        assertEquals(EventKind.COMMENTED, eventsForAlice { bob.tickets.addComment("APP-1", "Hi") }.single().kind)
        assertEquals(EventKind.CHANGED, eventsForAlice { bob.save("APP-1", bob.edit("APP-1", F.PRIORITY to "low")) }.single().kind)
        assertEquals(0, eventsForAlice(all.copy(changes = false)) { bob.save("APP-1", bob.edit("APP-1", F.PRIORITY to "high")) }.size)
    }

    private companion object {
        const val REPO = "https://github.com/alice/work"
    }
}
