package com.just4apps.tickets.repo

import com.just4apps.tickets.FakeGitHub
import com.just4apps.tickets.R
import com.just4apps.tickets.data.ApiException
import com.just4apps.tickets.data.Author
import com.just4apps.tickets.data.GitClient
import com.just4apps.tickets.data.Repo
import com.just4apps.tickets.model.UserError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Several users working on the same repository, through the real code and a fake GitHub server */
class RepositoryTest {
    private val gitHub = FakeGitHub()
    private val url = gitHub.start()
    private val app1 = RepoPaths.ticket("app-1")

    private inner class User(val name: String, limit: Duration = 60.seconds) {
        val repository = Repository(GitClient("token-$name", url), Repo("alice", "work", "main", canWrite = true, archived = false), Repo("alice", "work-tickets", "main", canWrite = true, archived = false), Author(name, 1), limit)
        val tracker = Tracker(repository, name)

        /** Opens a form with these files, and returns what saves other values in them */
        suspend fun open(vararg paths: String): suspend (List<String>) -> Version {
            val version = repository.refresh()
            val id = paths.first().split('/')[3]
            fun name(path: String) = path.removePrefix("${RepoPaths.ticket(id)}/")
            val base = paths.associate { name(it) to version.blob(it) }
            return { values -> tracker.saveTicket(id, paths.map(::name).zip(values).toMap(), base) }
        }

        suspend fun set(path: String, value: String) = open(path)(listOf(value))
        fun newTicket(type: TicketType = TicketType.TASK) = NewTicket("app", type, tracker.newCreated())
    }

    private val alice = User("alice")
    private val bob = User("bob")

    @Before
    fun createProject() = runBlocking<Unit> {
        gitHub.setUp()
        alice.tracker.createProject(NewItem(alice.tracker.newCreated()), "app", "App")
        assertEquals("app-1", alice.tracker.createTicket(alice.newTicket(), mapOf("name" to "First")))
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

    private fun saved(path: String) = gitHub.files[path]?.let(HashedFile::decode)
    private fun pushEncoded(files: Map<String, String>) = gitHub.push("bob", "Git", files.mapValues { HashedFile.encode(it.value) })

    private suspend fun loseConnection(action: suspend () -> Unit) {
        gitHub.goOfflineAfterMove = true
        failsWith<UnknownOutcomeError> { action() }
        gitHub.offline = false
    }

    // Loading

    @Test
    fun loadingTakesTwoRequestsForEachRepository() = runBlocking<Unit> {
        pushEncoded((2..40).associate { "${RepoPaths.ticket("app-$it")}/type" to "bug" })
        for (user in listOf(alice, bob)) {
            gitHub.requests.clear()
            assertEquals(40, user.repository.refresh().project("app")!!.tickets.size)
            // Alice knows the settings, because she created the project
            assertEquals(listOf("ls-refs", "fetch", "ls-refs") + if (user == bob) listOf("fetch") else emptyList(), gitHub.requests.map { it.substringAfterLast(' ') })
        }
        gitHub.requests.clear()
        val version = alice.repository.version.value
        assertEquals("a check without changes", version, alice.repository.refresh())
        assertEquals(listOf("ls-refs", "ls-refs"), gitHub.requests.map { it.substringAfterLast(' ') })
    }

    @Test
    fun onlyChangesAreLoaded() = runBlocking<Unit> {
        pushEncoded((2..40).associate { "${RepoPaths.ticket("app-$it")}/type" to "bug" })
        alice.repository.refresh()
        bob.set("$app1/description", "New")
        assertEquals("New", alice.repository.refresh().ticket("app-1")!!.description)
        // the commit, the file, and the folders: the top, projects, app, tickets and app-1
        assertEquals(7, gitHub.sentObjects)
    }

    @Test
    fun everythingIsLoadedAgainIfTheBranchWasSetBack() = runBlocking<Unit> {
        bob.set("$app1/name", "Second")
        val old = gitHub.tickets.head
        bob.set("$app1/name", "Third")
        assertEquals("Third", alice.repository.refresh().ticket("app-1")!!.name)
        gitHub.tickets.head = old
        assertEquals("Second", alice.repository.refresh().ticket("app-1")!!.name)
        assertEquals("Mine", alice.set("$app1/name", "Mine").ticket("app-1")!!.name)
    }

    @Test
    fun copiedFilesAndFoldersAreFound() = runBlocking<Unit> {
        // Git doesn't send again what is already in the known commit, even if the app didn't keep it
        val name = HashedFile.encode("From outside")
        gitHub.tickets.push("bob", "Other", mapOf("notes/name" to name, "notes/type" to HashedFile.encode("bug")))
        alice.repository.refresh()
        gitHub.push("bob", "Copy", listOf(2, 3).flatMap { listOf("name" to name, "type" to HashedFile.encode("bug")).map { (file, text) -> "${RepoPaths.ticket("app-$it")}/$file" to text } }.toMap())
        assertEquals(listOf("First", "From outside", "From outside"), alice.repository.refresh().project("app")!!.tickets.values.map { it.name })
    }

    @Test
    fun ownSaveIsNotLoadedAgain() = runBlocking<Unit> {
        gitHub.requests.clear()
        val version = alice.repository.save { Change(mapOf("$app1/fields/f1" to "high"), "Test") }
        assertEquals("high", version.ticket("app-1")!!.valueOf("f1"))
        assertEquals(version, alice.repository.refresh())
        assertEquals("both branches, the save, and both branches again", 5, gitHub.requests.size)
        assertEquals(gitHub.commits.getValue(gitHub.tickets.head!!).tree, version.tickets.tree.sha)
    }

    // The limit of requests

    @Test
    fun nothingIsSentWhileGitHubWantsTheAppToWait() = runBlocking<Unit> {
        val save = alice.open("$app1/name")
        gitHub.limit = mapOf("retry-after" to "2")
        failsWith<ApiException> { alice.repository.refresh() }
        gitHub.limit = null
        gitHub.requests.clear()
        assertTrue(failsWith<ApiException> { alice.repository.refresh() }.rateLimited)
        assertTrue(failsWith<ApiException> { save(listOf("New")) }.rateLimited)
        assertEquals(emptyList<String>(), gitHub.requests)
        delay(2_100)
        assertEquals("New", save(listOf("New")).ticket("app-1")!!.name)
    }

    @Test
    fun waitsAsLongAsGitHubSays() = runBlocking<Unit> {
        // GitHub's clock is years behind the one of the device
        val date = mapOf("Date" to "Fri, 02 Jan 2015 00:00:00 GMT")
        val time = Instant.parse("2015-01-02T00:00:00Z").epochSecond
        for ((headers, seconds) in listOf(
            mapOf("x-ratelimit-remaining" to "0", "x-ratelimit-reset" to "${time + 600}") to 600L,
            mapOf("x-ratelimit-remaining" to "0", "x-ratelimit-reset" to "${time - 5}") to 1L,
            mapOf("x-ratelimit-remaining" to "0", "x-ratelimit-reset" to "${time + 90_000}") to 3600L,
            mapOf("x-ratelimit-remaining" to "7", "x-ratelimit-reset" to "${time + 600}") to 60L,
            emptyMap<String, String>() to 60L,
        )) {
            gitHub.limit = headers + date
            val start = Instant.now()
            val retryAt = failsWith<ApiException> { User("alice").repository.refresh() }.retryAt!!
            assertTrue("$headers: $retryAt", retryAt in start.plusSeconds(seconds)..Instant.now().plusSeconds(seconds))
        }
    }

    @Test
    fun otherFilesInTheRepositoryAreLeftAlone() = runBlocking<Unit> {
        gitHub.tickets.push("bob", "Other", mapOf("README.md" to "Hello", "docs/guide.md" to "Guide"))
        alice.set("$app1/name", "Changed")
        assertEquals("Guide", gitHub.files["docs/guide.md"])
        assertEquals(gitHub.commits.getValue(gitHub.tickets.head!!).tree, alice.repository.version.value!!.tickets.tree.sha)
    }

    @Test
    fun refusesUnknownRepositories() = runBlocking<Unit> {
        fun marker(repo: FakeGitHub.Stored, text: String?) = repo.push("bob", "Marker", mapOf(RepoPaths.MARKER to text))
        for ((repo, own, other) in listOf(
            Triple(gitHub.settings, RepoKind.SETTINGS, RepoKind.TICKETS), Triple(gitHub.tickets, RepoKind.TICKETS, RepoKind.SETTINGS),
        )) {
            for ((text, message) in listOf(
                "format: 3\n" to R.string.error_repo_newer, "format: 1\n" to R.string.error_repo_older,
                RepoPaths.marker(other) to R.string.error_repo_not_ours, null to R.string.error_repo_not_ours,
            )) {
                marker(repo, text)
                assertEquals("$own: $text", message, failsWith<UserError> { alice.repository.refresh() }.text.id)
            }
            marker(repo, RepoPaths.marker(own))
            alice.repository.refresh()
        }
    }

    // Two repositories

    @Test
    fun filesAreInTheirRepository() = runBlocking<Unit> {
        fun projects(repo: FakeGitHub.Stored) = repo.files.keys.filter { it.startsWith("projects/") }
        assertTrue(projects(gitHub.tickets).isNotEmpty() && projects(gitHub.tickets).all { it.startsWith("$app1/") })
        assertTrue(projects(gitHub.settings).isNotEmpty() && projects(gitHub.settings).none { "/tickets/" in it })
    }

    @Test
    fun onlyTicketsAreReadFromTheTicketsRepository() = runBlocking<Unit> {
        val before = alice.repository.refresh().project("app")!!
        val column = "${RepoPaths.column("app", "mine")}/name"
        gitHub.tickets.push("bob", "By hand", mapOf(
            column to "Mine", "projects/app/name" to "Mine", "projects/app/active-sprint" to "mine", "${RepoPaths.sprint("app", "mine")}/name" to "Mine",
            "${RepoPaths.field("app", "mine")}/name" to "Mine", "projects/web/name" to "Web", "${RepoPaths.ticket("web-1")}/type" to "task",
            "$app1/sprint" to "mine", "$app1/status" to "mine", "$app1/fields/mine" to "5",
        ).mapValues { HashedFile.encode(it.value) })
        // and the other way round
        gitHub.settings.push("alice", "By hand", mapOf("${RepoPaths.ticket("app-2")}/type" to HashedFile.encode("task")))
        val version = alice.repository.refresh()
        val project = version.projects.single()
        assertEquals("App" to before.columns, project.name to project.columns)
        assertEquals(0 to 0, project.sprints.size to project.fields.size)
        val ticket = project.tickets.values.single()
        assertEquals("app-1" to "to-do", ticket.id to project.columnOf(ticket).id)
        assertTrue(project.isUnplanned(ticket))
        assertEquals(null, version.file(column))
        // the ticket can still be saved
        assertEquals("Changed", alice.set("$app1/name", "Changed").ticket("app-1")!!.name)
    }

    @Test
    fun regularUserCanOnlyChangeTickets() = runBlocking<Unit> {
        gitHub.access["bob" to FakeGitHub.SETTINGS] = FakeGitHub.Access.READ
        val head = gitHub.settings.head
        failsWith<NotAdminError> { bob.tracker.createProject(NewItem(bob.tracker.newCreated()), "web", "Web") }
        failsWith<NotAdminError> { ProjectTracker(bob.repository, "app").addColumn(NewItem(bob.tracker.newCreated()), "Review") }
        assertEquals(head, gitHub.settings.head)
        bob.set("$app1/name", "Bob's")
        assertEquals("app-2", bob.tracker.createTicket(bob.newTicket(), mapOf("name" to "New")))
        assertEquals("Bob's", alice.repository.refresh().ticket("app-1")!!.name)

        gitHub.access["bob" to FakeGitHub.TICKETS] = FakeGitHub.Access.READ
        assertEquals(R.string.error_repo_read_only, failsWith<UserError> { bob.set("$app1/name", "Again") }.text.id)
    }

    // Conflicts

    @Test
    fun differentFieldsAreBothSaved() = runBlocking<Unit> {
        val aliceSaves = alice.open("$app1/name")
        val bobSaves = bob.open("$app1/description")
        aliceSaves(listOf("Alice's"))
        val version = bobSaves(listOf("Bob's"))
        assertEquals("Alice's" to "Bob's", version.ticket("app-1")!!.let { it.name to it.description })
        assertEquals(HashedFile("Alice's", true) to HashedFile("Bob's", true), saved("$app1/name") to saved("$app1/description"))
    }

    @Test
    fun oneConflictBlocksTheWholeSave() = runBlocking<Unit> {
        val aliceSaves = alice.open("$app1/name")
        val bobSaves = bob.open("$app1/name", "$app1/description")
        aliceSaves(listOf("Alice's"))
        val head = gitHub.tickets.head
        val conflict = failsWith<ConflictError> { bobSaves(listOf("Bob's", "New")) }
        assertEquals(setOf("$app1/name"), conflict.paths)
        assertEquals("Alice's", conflict.newest.ticket("app-1")!!.name)
        assertEquals(head, gitHub.tickets.head)
        assertNull(saved("$app1/description"))
    }

    @Test
    fun noticesASaveInTheVeryLastMoment() = runBlocking<Unit> {
        val aliceSaves = alice.open("$app1/name")
        val bobSaves = bob.open("$app1/name")
        // Alice saves after Bob's app checked for conflicts, just before it moves the branch
        gitHub.beforeMove = { runBlocking { aliceSaves(listOf("Alice's")) } }
        failsWith<ConflictError> { bobSaves(listOf("Bob's")) }
        assertEquals("Alice's", saved("$app1/name")!!.value)
    }

    @Test
    fun sameChangeIsNeitherAConflictNorACommit() = runBlocking<Unit> {
        val aliceSaves = alice.open("$app1/name")
        bob.set("$app1/name", "Same")
        val head = gitHub.tickets.head
        aliceSaves(listOf("Same"))
        alice.set("$app1/description", "")
        assertEquals(head, gitHub.tickets.head)
    }

    @Test
    fun saveNeedsTheVersionTheUserSaw() = runBlocking<Unit> {
        failsWith<IllegalArgumentException> { alice.tracker.saveTicket("app-1", mapOf("name" to "New"), emptyMap()) }
    }

    @Test
    fun ticketsCreatedAtTheSameTimeGetDifferentIds() = runBlocking<Unit> {
        val ids = listOf(alice, bob, User("alice")).map { user ->
            async(Dispatchers.IO) { user.tracker.createTicket(user.newTicket(), mapOf("name" to "Same")) }
        }.awaitAll()
        assertEquals(setOf("app-2", "app-3", "app-4"), ids.toSet())
        assertEquals(4, alice.repository.refresh().project("app")!!.tickets.size)
    }

    // Lost connections

    @Test
    fun lostAnswerDoesNotSaveTwice() = runBlocking<Unit> {
        gitHub.loseNextAnswer = true
        assertEquals("app-2", alice.tracker.createTicket(alice.newTicket(), mapOf("name" to "Second")))
        assertEquals(2, alice.repository.refresh().project("app")!!.tickets.size)
    }

    @Test
    fun tryingAgainAfterALostConnectionDoesNotCreateTwice() = runBlocking<Unit> {
        val ticket = alice.newTicket(TicketType.BUG)
        loseConnection { alice.tracker.createTicket(ticket, mapOf("name" to "Second", "assignee" to "alice")) }
        bob.tracker.createTicket(bob.newTicket(), mapOf("name" to "Third"))
        bob.set("${RepoPaths.ticket("app-2")}/assignee", "bob")
        // what was changed in the form before trying again is saved too, and Bob's change stays
        val retry = mapOf("name" to "Better", "assignee" to "alice", "description" to "New")
        assertEquals(setOf("${RepoPaths.ticket("app-2")}/assignee"), failsWith<ConflictError> { alice.tracker.createTicket(ticket, retry) }.paths)
        assertEquals("app-2", alice.tracker.createTicket(ticket, retry - "assignee"))
        val tickets = alice.repository.refresh().project("app")!!.tickets
        assertEquals(listOf("First", "Better", "Third"), tickets.values.map { it.name })
        assertEquals("New" to "bob", tickets.getValue("app-2").let { it.description to it.assignee })

        val project = NewItem(alice.tracker.newCreated())
        loseConnection { alice.tracker.createProject(project, "web", "Wbe") }
        assertEquals("Wbe", alice.tracker.createProject(project, "web", "Wbe").project("web")!!.name)
        assertEquals("a corrected name is saved", "Web", alice.tracker.createProject(project, "web", "Web").project("web")!!.name)
        pushEncoded(mapOf("projects/web/name" to "Bob's"))
        failsWith<ConflictError> { alice.tracker.createProject(project, "web", "Web shop") }
        assertEquals("Bob's", bob.repository.refresh().project("web")!!.name)
        assertEquals(R.string.error_project_exists, failsWith<UserError> { bob.tracker.createProject(NewItem(bob.tracker.newCreated()), "web", "Mine") }.text.id)
    }

    @Test
    fun anotherCommentNeverReplacesOneThatWasSaved() = runBlocking<Unit> {
        val draft = NewComment("app-1")
        loseConnection { alice.tracker.addComment(draft, "Hello") }
        assertEquals(listOf("Hello"), alice.tracker.addComment(draft, " Hello\n").ticket("app-1")!!.comments.map { it.text })
        assertEquals(listOf("Hello", "Other"), alice.tracker.addComment(draft, "Other").ticket("app-1")!!.comments.map { it.text })
    }

    @Test
    fun saveEndsAfterTheTimeLimit() = runBlocking<Unit> {
        val hasty = User("alice", limit = 1.seconds)
        val save = hasty.open("$app1/name")
        gitHub.beforeAnswer = { Thread.sleep(2_000) }
        // too early for anything to be saved
        assertEquals(R.string.error_offline, failsWith<UserError> { save(listOf("Slow")) }.text.id)
        gitHub.beforeAnswer = null
        assertEquals("First", saved("$app1/name")!!.value)

        val ticket = hasty.newTicket()
        gitHub.beforeMove = { Thread.sleep(1_500) }
        failsWith<UnknownOutcomeError> { hasty.tracker.createTicket(ticket, mapOf("name" to "Second")) }
        Thread.sleep(1_000)
        assertEquals("app-2", hasty.tracker.createTicket(ticket, mapOf("name" to "Second")))
        assertEquals(2, hasty.repository.refresh().project("app")!!.tickets.size)
    }

    @Test
    fun severalQuickSavesWorkWhenGitHubLagsBehind() = runBlocking<Unit> {
        val before = gitHub.tickets.head
        alice.set("$app1/name", "Second")
        alice.set("$app1/name", "Third")
        val newest = gitHub.tickets.head
        gitHub.tickets.head = before
        assertEquals("Third", alice.repository.refresh().ticket("app-1")!!.name)
        gitHub.tickets.head = newest
        assertEquals("Fourth", alice.set("$app1/name", "Fourth").ticket("app-1")!!.name)
    }

    // Comments

    @Test
    fun commentsAtTheSameTimeAreAllSaved() = runBlocking<Unit> {
        listOf(alice, bob, User("alice")).mapIndexed { index, user ->
            async(Dispatchers.IO) { user.tracker.addComment(NewComment("app-1"), "$index by ${user.name}") }
        }.awaitAll()
        assertEquals(listOf("0 by alice", "1 by bob", "2 by alice"), alice.repository.refresh().ticket("app-1")!!.comments.map { it.text }.sorted())
    }

    @Test
    fun commentsOfOneUserInTheSameMillisecondAreAllSaved() = runBlocking<Unit> {
        val name = CommentName(Instant.parse("2026-12-27T10:15:30.123Z"), "alice")
        // the other device is a moment faster
        gitHub.beforeMove = { runBlocking { User("alice").tracker.addComment(NewComment("app-1", name), "Tablet") } }
        alice.tracker.addComment(NewComment("app-1", name), "Phone")
        assertEquals(listOf("Phone", "Tablet"), alice.repository.refresh().ticket("app-1")!!.comments.map { it.text }.sorted())
    }

    @Test
    fun onlyTheAuthorChangesAComment() = runBlocking<Unit> {
        val version = alice.tracker.addComment(NewComment("app-1"), "Hello")
        val name = version.ticket("app-1")!!.comments.single().name
        val base = version.blob(RepoPaths.comment("app-1", name))
        assertEquals(R.string.error_not_author, failsWith<UserError> { bob.tracker.editComment("app-1", name, "Bob's", base) }.text.id)

        val edited = alice.tracker.editComment("app-1", name, "Hello all", base).ticket("app-1")!!.comments.single()
        assertEquals("Hello all", edited.text)
        assertTrue(edited.edited != null)
        // from another device that still shows the old text
        failsWith<ConflictError> { User("alice").tracker.editComment("app-1", name, "Hi", base) }
        val newBase = alice.repository.version.value!!.blob(RepoPaths.comment("app-1", name))
        assertTrue(alice.tracker.editComment("app-1", name, "", newBase).ticket("app-1")!!.comments.single().deleted)
    }

    // Wrong hashes

    /** Changes the file without a right hash, and returns the version where the user sees the warning */
    private suspend fun User.seesDamage(path: String, text: String): Version {
        gitHub.push("bob", "By hand", mapOf(path to text))
        return repository.refresh().also { repository.damageShown(listOf(path), it) }
    }

    private fun Version.damaged() = ticket("app-1")!!.damaged

    @Test
    fun damagedValueCanBeCorrected() = runBlocking<Unit> {
        val path = "$app1/name"
        assertEquals(listOf(path), alice.seesDamage(path, gitHub.files.getValue(path).replace("First", "Hand")).damaged())
        val corrected = alice.set(path, "First")
        assertEquals("First" to emptyList<String>(), corrected.ticket("app-1")!!.name to corrected.damaged())
    }

    @Test
    fun damagedCommentKeepsItsWarningUntilItsAuthorChangesIt() = runBlocking<Unit> {
        val name = alice.tracker.addComment(NewComment("app-1"), "Hello").ticket("app-1")!!.comments.single().name
        val path = RepoPaths.comment("app-1", name)
        val seen = alice.seesDamage(path, "Bye")
        assertEquals(listOf(path), alice.set("$app1/name", "New").damaged())
        val edited = alice.tracker.editComment("app-1", name, "Hello again", seen.blob(path))
        assertEquals(listOf("Hello again" to true), edited.ticket("app-1")!!.comments.map { it.text to it.valid })
    }

    @Test
    fun damagedValueIsAcceptedAtTheNextSaveOfItsTicket() = runBlocking<Unit> {
        val path = "$app1/description"
        alice.seesDamage(path, "No hash")
        alice.tracker.createTicket(alice.newTicket(), mapOf("name" to "Another one"))
        assertEquals("not by saving something else", listOf(path), alice.repository.refresh().damaged())
        assertEquals("not by somebody who hasn't seen it", listOf(path), bob.set("$app1/name", "Bob's").damaged())
        val saved = alice.set("$app1/name", "New")
        assertEquals("No hash" to emptyList<String>(), saved.ticket("app-1")!!.description to saved.damaged())
        assertEquals(HashedFile("No hash", true), saved(path))
    }

    @Test
    fun damagedValueIsNotAcceptedIfItChangedAfterTheWarning() = runBlocking<Unit> {
        val path = "$app1/description"
        alice.seesDamage(path, "No hash")
        gitHub.push("bob", "By hand", mapOf(path to "Changed again"))
        val saved = alice.set("$app1/name", "New")
        assertEquals("New" to listOf(path), saved.ticket("app-1")!!.name to saved.damaged())
        alice.repository.damageShown(listOf(path), saved)
        val newer = alice.set("$app1/name", "Newer")
        assertEquals("Changed again" to emptyList<String>(), newer.ticket("app-1")!!.description to newer.damaged())
    }

    @Test
    fun sameDamageAgainNeedsANewWarning() = runBlocking<Unit> {
        val path = "$app1/description"
        alice.seesDamage(path, "Test")
        alice.set(path, "Right")
        gitHub.push("bob", "By hand", mapOf(path to "Test"))
        assertEquals(listOf(path), alice.set("$app1/name", "New").damaged())
        alice.repository.damageShown(listOf(path), alice.repository.refresh())
        assertEquals(emptyList<String>(), alice.set("$app1/name", "Newer").damaged())
    }

    // Files the app can't use

    @Test
    fun otherFilesAreIgnoredAndStay() = runBlocking<Unit> {
        val others = listOf("photo.png", "projects/photo.png", "projects/app/tickets/photo.png", "$app1/photo.png", "$app1/comments/photo.png", "$app1/fields/a/b")
        gitHub.tickets.push("bob", "By hand", others.associateWith { "PNG" })
        gitHub.settings.push("bob", "By hand", listOf("projects/app/photo.png", "projects/app/columns/done/icon.png").associateWith { "PNG" })
        val version = alice.repository.refresh()
        assertEquals(emptyList<String>(), version.damaged() + version.project("app")!!.damaged)
        assertEquals(listOf("app-1"), version.project("app")!!.tickets.keys.toList())
        alice.set("$app1/name", "New")
        assertEquals(others.toSet(), gitHub.tickets.files.filterValues { it == "PNG" }.keys)
    }

    @Test
    fun usedFilesAreExactlyTheOnesTheAppWrites() = runBlocking<Unit> {
        val app = ProjectTracker(alice.repository, "app")
        val field = NewItem(alice.tracker.newCreated())
        val sprint = NewItem(alice.tracker.newCreated())
        app.addField(field, "Device", FieldType.FREE_OPTIONS, setOf(TicketType.TASK), listOf("Phone"))
        app.addColumn(NewItem(alice.tracker.newCreated()), "Review")
        app.createSprint(sprint, mapOf("name" to "Sprint", "goal" to "Goal", "start" to "2026-12-01", "end" to "2026-12-02"))
        app.startSprint(sprint.id)
        app.completeSprint(sprint.id, null)
        app.reopenSprint(sprint.id)
        app.hideSprint(sprint.id, true, alice.repository.refresh())
        val names = listOf("description", "assignee", "parent", "sprint", "status", "fields/${field.id}")
        gitHub.tickets.push("bob", "By hand", names.associate { "$app1/$it" to HashedFile.encode("") })
        alice.tracker.addComment(NewComment("app-1"), "Hello")
        for (kind in RepoKind.entries) {
            val files = (if (kind == RepoKind.SETTINGS) gitHub.settings else gitHub.tickets).files.keys.filter { it.startsWith("projects/") }
            assertTrue(files.isNotEmpty())
            for (other in RepoKind.entries) assertEquals(if (kind == other) emptyList<String>() else files, files.filterNot { RepoPaths.isUsed(it, other) })
        }
    }

    @Test
    fun tooLongTextIsNotSaved() = runBlocking<Unit> {
        val path = "$app1/description"
        // the hash line has 65 bytes, and there is a line break at the end
        val longest = "ä".repeat((HashedFile.MAX_BYTES - 66) / 2)
        assertEquals(longest, alice.set(path, longest).ticket("app-1")!!.description)
        assertEquals("another user can load it", longest, bob.repository.refresh().ticket("app-1")!!.description)
        val error = failsWith<InvalidError> { alice.set(path, longest + "a") }
        assertEquals(setOf(path) to R.string.error_too_long, error.problems.keys to error.text.id)
        assertEquals(longest, saved(path)!!.value)
        failsWith<InvalidError> { alice.tracker.addComment(NewComment("app-1"), longest + "a") }
    }

    @Test
    fun tooLargeFileIsNeverReplacedByItself() = runBlocking<Unit> {
        val path = "$app1/description"
        val huge = "x".repeat(HashedFile.MAX_BYTES + 1)
        assertEquals(listOf(path), alice.seesDamage(path, huge).damaged())
        assertEquals(listOf(path), alice.set("$app1/name", "New").damaged())
        assertEquals(huge, gitHub.files[path])
        assertEquals("Short" to emptyList<String>(), alice.set(path, "Short").let { it.ticket("app-1")!!.description to it.damaged() })

        // small enough to be loaded, but not with a hash line
        val almost = "x".repeat(HashedFile.MAX_BYTES - 10)
        assertEquals(almost, alice.seesDamage(path, almost).ticket("app-1")!!.description)
        assertEquals("Newer" to listOf(path), alice.set("$app1/name", "Newer").let { it.ticket("app-1")!!.name to it.damaged() })
    }

    @Test
    fun commitMessagesHaveNoTextOfUsers() = runBlocking<Unit> {
        alice.set("$app1/name", "fixes acme/app#12")
        assertEquals("app-1: Change name", gitHub.commits.getValue(gitHub.tickets.head!!).message)
        assertTrue(gitHub.commits.values.none { "First" in it.message })
    }
}
