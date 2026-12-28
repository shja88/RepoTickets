package com.just4apps.tickets.repo

import com.just4apps.tickets.FakeGitHub
import com.just4apps.tickets.R
import com.just4apps.tickets.data.Author
import com.just4apps.tickets.data.GitClient
import com.just4apps.tickets.data.Repo
import com.just4apps.tickets.model.UserError
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The rules for tickets, columns, added fields and sprints, with two users and a fake GitHub server */
class RulesTest {
    private val gitHub = FakeGitHub()
    private val url = gitHub.start()

    private inner class User(name: String) {
        val repository = Repository(GitClient("token-$name", url), Repo("alice", "work", "main", canWrite = true, archived = false), Repo("alice", "work-tickets", "main", canWrite = true, archived = false), Author(name, 1))
        val tracker = Tracker(repository, name)
        val app = ProjectTracker(repository, "app")

        suspend fun project() = repository.refresh().project("app")!!
        suspend fun ticket(id: String) = project().tickets.getValue(id)
        suspend fun create(type: TicketType, vararg values: Pair<String, String>, answers: Answers = Answers()) =
            tracker.createTicket(NewTicket("app", type, tracker.newCreated()), mapOf("name" to "New ${type.id}") + values, answers)

        suspend fun open(id: String, vararg names: String): Map<String, String> {
            val version = repository.refresh()
            return names.associateWith { version.blob("${RepoPaths.ticket(id)}/$it") }
        }

        suspend fun set(id: String, vararg values: Pair<String, String>, answers: Answers = Answers()) =
            tracker.saveTicket(id, values.toMap(), open(id, *values.map { it.first }.toTypedArray()), answers)

        suspend fun addField(name: String, type: FieldType, vararg options: String, usedBy: Set<TicketType> = TicketType.entries.toSet()): String =
            NewItem(tracker.newCreated()).also { app.addField(it, name, type, usedBy, options.toList()) }.id
    }

    private val alice = User("alice")
    private val bob = User("bob")

    @Before
    fun createProject() = runBlocking<Unit> {
        gitHub.setUp()
        alice.tracker.createProject(NewItem(alice.tracker.newCreated()), "app", " App ")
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

    private suspend fun message(block: suspend () -> Unit) = failsWith<UserError>(block).text.id

    /** The problems by the name of the file */
    private suspend fun problems(block: suspend () -> Unit) =
        failsWith<InvalidError>(block).problems.map { (path, text) -> path.substringAfterLast('/') to text.id }.toMap()

    /** app-1 is a milestone with the task app-2, which has the step app-3, and the bug app-4 */
    private suspend fun createMilestone() {
        alice.create(TicketType.MILESTONE)
        alice.create(TicketType.TASK, "parent" to "app-1")
        alice.create(TicketType.STEP, "parent" to "app-2")
        alice.create(TicketType.BUG, "parent" to "app-1")
    }

    private suspend fun columnsOf(user: User) = user.project().tickets.values.associate { it.id to it.status }

    // Parents and children

    @Test
    fun parentsHaveToFit() = runBlocking<Unit> {
        createMilestone()
        assertEquals(mapOf("parent" to R.string.error_step_parent), problems { alice.create(TicketType.STEP) })
        for ((type, parent) in listOf(
            TicketType.STEP to "app-1", TicketType.STEP to "app-3", TicketType.TASK to "app-2", TicketType.BUG to "app-9",
            TicketType.MILESTONE to "app-1",
        )) assertEquals("$type in $parent", mapOf("parent" to R.string.error_parent_type), problems { alice.create(type, "parent" to parent) })
        assertEquals(mapOf("parent" to R.string.error_step_parent), problems { alice.set("app-3", "parent" to "") })
        assertEquals("app-4", alice.set("app-3", "parent" to "app-4").ticket("app-3")!!.parent)
        assertEquals(null, alice.set("app-2", "parent" to "").ticket("app-2")!!.parent)
        failsWith<IllegalArgumentException> { alice.set("app-2", "type" to "bug") }
    }

    @Test
    fun newTicketHasANameAndIsInToDo() = runBlocking<Unit> {
        assertEquals(mapOf("name" to R.string.error_required), problems { alice.create(TicketType.TASK, "name" to " \n") })
        alice.create(TicketType.TASK, "name" to " Two\nlines ")
        assertEquals("Two lines" to "to-do", alice.ticket("app-1").let { it.name to it.status })
        assertEquals("App", alice.project().name)
    }

    @Test
    fun closingAParentAsksAboutOpenTicketsInside() = runBlocking<Unit> {
        createMilestone()
        val question = failsWith<OpenChildrenQuestion> { alice.set("app-1", "status" to "done") }
        assertEquals(listOf("app-2", "app-3", "app-4") to true, question.open.map { it.id } to question.canUnlink)
        assertEquals("nothing moved", setOf("to-do"), columnsOf(alice).values.toSet())

        val head = gitHub.tickets.head
        val all = setOf("app-2", "app-3", "app-4")
        alice.set("app-1", "status" to "done", answers = Answers(ChildrenChoice.WONT_DO, all))
        assertEquals(mapOf("app-1" to "done", "app-2" to "wont-do", "app-3" to "wont-do", "app-4" to "wont-do"), columnsOf(alice))
        assertEquals("one commit", head, gitHub.commits.getValue(gitHub.tickets.head!!).parent)
    }

    @Test
    fun childrenCanBeUnlinkedOnlyFromAMilestone() = runBlocking<Unit> {
        createMilestone()
        alice.set("app-4", "status" to "done")
        val unlinked = alice.set("app-1", "status" to "done", answers = Answers(ChildrenChoice.UNLINK, setOf("app-2", "app-3"))).project("app")!!.tickets
        assertEquals(listOf(null, "app-2", "app-1"), listOf("app-2", "app-3", "app-4").map { unlinked.getValue(it).parent })
        assertEquals("to-do", unlinked.getValue("app-2").status)

        val answer = Answers(ChildrenChoice.UNLINK, setOf("app-3"))
        assertFalse(failsWith<OpenChildrenQuestion> { alice.set("app-2", "status" to "done", answers = answer) }.canUnlink)
        alice.set("app-2", "status" to "done", answers = Answers(ChildrenChoice.DONE, setOf("app-3")))
        assertEquals("done", alice.ticket("app-3").status)
    }

    @Test
    fun questionIsAskedAgainIfTheChildrenChanged() = runBlocking<Unit> {
        createMilestone()
        val answers = Answers(ChildrenChoice.DONE, failsWith<OpenChildrenQuestion> { alice.set("app-1", "status" to "done") }.open.map { it.id }.toSet())
        // Bob adds a bug in the very last moment
        gitHub.beforeMove = { runBlocking { bob.create(TicketType.BUG, "parent" to "app-1") } }
        assertTrue("app-5" in failsWith<OpenChildrenQuestion> { alice.set("app-1", "status" to "done", answers = answers) }.open.map { it.id })
        assertEquals(setOf("to-do"), columnsOf(alice).values.toSet())
    }

    @Test
    fun openTicketInAClosedParentAsksToReopenIt() = runBlocking<Unit> {
        createMilestone()
        alice.set("app-1", "status" to "done", answers = Answers(ChildrenChoice.DONE, setOf("app-2", "app-3", "app-4")))
        assertEquals(listOf("app-1"), failsWith<ClosedParentQuestion> { alice.create(TicketType.BUG, "parent" to "app-1") }.closed.map { it.id })
        assertEquals("closed ones are fine", "app-5", alice.create(TicketType.BUG, "parent" to "app-1", "status" to "wont-do"))

        // a step in a closed task in a closed milestone
        val question = failsWith<ClosedParentQuestion> { alice.set("app-3", "status" to "in-progress") }
        assertEquals(listOf("app-2", "app-1"), question.closed.map { it.id })
        alice.set("app-3", "status" to "in-progress", answers = Answers(reopen = setOf("app-1", "app-2")))
        assertEquals(mapOf("app-1" to "to-do", "app-2" to "to-do", "app-3" to "in-progress", "app-4" to "done", "app-5" to "wont-do"), columnsOf(alice))
    }

    @Test
    fun olderProblemsDoNotBlockOtherChanges() = runBlocking<Unit> {
        gitHub.push("bob", "By hand", mapOf("type" to "step", "status" to "gone", "parent" to "app-9").map { (name, value) ->
            "${RepoPaths.ticket("app-1")}/$name" to HashedFile.encode(value)
        }.toMap())
        assertEquals("New", alice.set("app-1", "name" to "New", "status" to "gone", "parent" to "app-9").ticket("app-1")!!.name)
    }

    @Test
    fun conflictIsShownBeforeQuestionsAndProblems() = runBlocking<Unit> {
        createMilestone()
        val base = alice.open("app-1", "name", "status")
        bob.set("app-1", "name" to "Bob's")
        failsWith<ConflictError> { alice.tracker.saveTicket("app-1", mapOf("name" to "Alice's", "status" to "done"), base) }
        failsWith<ConflictError> { alice.tracker.saveTicket("app-1", mapOf("name" to "Alice's", "status" to "gone"), base) }
    }

    // Columns

    @Test
    fun columnsCanBeAddedRenamedMovedAndHidden() = runBlocking<Unit> {
        fun column(id: String) = NewItem(Created(id, "2026-12-27T10:00:00Z", "alice"))
        val review = column("review")
        alice.app.addColumn(review, "Review")
        alice.app.addColumn(review, "Review")
        assertEquals(listOf("to-do", "in-progress", "review", "done", "wont-do"), alice.project().columns.map { it.id })
        assertEquals(mapOf("name" to R.string.error_name_used), problems { bob.app.addColumn(column("other"), " review ") })

        val seen = bob.repository.refresh()
        alice.app.orderColumns(listOf("done", "review", "to-do", "in-progress", "wont-do"), alice.repository.refresh())
        assertEquals("done", alice.project().columns.first().id)
        failsWith<ConflictError> { bob.app.orderColumns(listOf("wont-do", "done", "review", "to-do", "in-progress"), seen) }
        alice.app.addColumn(column("testing"), "Testing")
        assertEquals(listOf("done", "review", "to-do", "in-progress", "testing", "wont-do"), alice.project().columns.map { it.id })
        assertFalse(alice.project().columns.first { it.id == "testing" }.closed)

        alice.app.renameColumn("done", "Finished", alice.repository.refresh().blob("${RepoPaths.column("app", "done")}/name"))
        assertEquals("Finished" to true, alice.project().columns.first().let { it.name to it.closed })
        for (id in listOf("to-do", "done", "wont-do")) assertEquals(R.string.error_column_needed, message { alice.app.hideColumn(id, true, alice.repository.refresh()) })
    }

    private suspend fun loseConnection(save: suspend () -> Unit) {
        gitHub.goOfflineAfterMove = true
        failsWith<UnknownOutcomeError>(save)
        gitHub.offline = false
    }

    @Test
    fun tryingAgainToAddAColumnKeepsChangesByOthers() = runBlocking<Unit> {
        val draft = NewItem(alice.tracker.newCreated())
        val path = "${RepoPaths.column("app", draft.id)}/name"
        suspend fun column() = alice.project().columns.first { it.id == draft.id }
        loseConnection { alice.app.addColumn(draft, "Reveiw") }
        alice.app.addColumn(draft, "Review")
        assertEquals("a corrected name is saved", "Review", column().name)

        bob.app.renameColumn(draft.id, "Testing", bob.repository.refresh().blob(path))
        bob.app.hideColumn(draft.id, true, bob.repository.refresh())
        assertEquals(setOf(path), failsWith<ConflictError> { alice.app.addColumn(draft, "Check") }.paths)
        assertEquals("Testing" to true, column().let { it.name to it.hidden })
    }

    @Test
    fun tryingAgainToAddAFieldKeepsChangesByOthers() = runBlocking<Unit> {
        val draft = NewItem(alice.tracker.newCreated())
        val path = RepoPaths.field("app", draft.id)
        suspend fun add(name: String, type: FieldType = FieldType.INT, usedBy: Set<TicketType> = setOf(TicketType.BUG)) =
            alice.app.addField(draft, name, type, usedBy)
        suspend fun field() = alice.project().fields.single()
        loseConnection { add("Points") }
        bob.app.saveField(draft.id, mapOf("name" to "Size"), mapOf("name" to bob.repository.refresh().blob("$path/name")))
        bob.app.convertField(draft.id, FieldType.STRING, bob.repository.refresh())

        val head = gitHub.settings.head
        add("Points")
        assertEquals("nothing to save", head, gitHub.settings.head)
        add("Points", usedBy = setOf(TicketType.BUG, TicketType.TASK))
        assertEquals(Triple("Size", FieldType.STRING, setOf(TicketType.BUG, TicketType.TASK)), field().let { Triple(it.name, it.type, it.usedBy) })
        assertEquals(setOf("$path/name", "$path/type"), failsWith<ConflictError> { add("Effort", FieldType.FLOAT) }.paths)
        assertEquals("Size" to FieldType.STRING, field().let { it.name to it.type })
    }

    @Test
    fun hiddenColumnStaysUntilItIsEmpty() = runBlocking<Unit> {
        alice.create(TicketType.TASK, "status" to "in-progress")
        alice.app.hideColumn("in-progress", true, alice.repository.refresh())
        assertTrue(alice.project().boardColumns.any { it.id == "in-progress" })
        assertEquals(mapOf("status" to R.string.error_column_gone), problems { bob.create(TicketType.TASK, "status" to "in-progress") })
        alice.set("app-1", "status" to "to-do")
        assertFalse(alice.project().boardColumns.any { it.id == "in-progress" })
        alice.app.hideColumn("in-progress", false, alice.repository.refresh())
        assertEquals(4, alice.project().boardColumns.size)
    }

    // Added fields

    @Test
    fun valuesHaveToFitTheField() = runBlocking<Unit> {
        val points = alice.addField("Points", FieldType.FLOAT, usedBy = setOf(TicketType.TASK, TicketType.BUG))
        val severity = alice.addField("Severity", FieldType.PRE_SELECTED_OPTIONS, "Low", " High ")
        alice.create(TicketType.TASK, "fields/$points" to "0,50", "fields/$severity" to "High")
        assertEquals("0.5" to "High", alice.ticket("app-1").let { it.valueOf(points) to it.valueOf(severity) })
        assertEquals(
            mapOf(points to R.string.error_float, severity to R.string.error_option),
            problems { alice.set("app-1", "fields/$points" to "many", "fields/$severity" to "Medium") },
        )
        assertEquals(mapOf(points to R.string.error_field_gone), problems { alice.create(TicketType.MILESTONE, "fields/$points" to "1") })
        // the same number in another form is no change
        val head = gitHub.tickets.head
        alice.set("app-1", "fields/$points" to "0.500")
        assertEquals(head, gitHub.tickets.head)
    }

    @Test
    fun removedFieldKeepsItsValues() = runBlocking<Unit> {
        val id = alice.addField("Points", FieldType.INT)
        alice.create(TicketType.TASK, "fields/$id" to "5")
        val base = bob.open("app-1", "fields/$id")
        alice.app.hideField(id, true, alice.repository.refresh())
        assertEquals(emptyList<Field>(), alice.project().fieldsOf(TicketType.TASK))
        assertEquals("5", alice.ticket("app-1").valueOf(id))
        assertEquals(mapOf(id to R.string.error_field_gone), problems { bob.tracker.saveTicket("app-1", mapOf("fields/$id" to "6"), base) })

        assertEquals(id, failsWith<RemovedFieldQuestion> { bob.addField("points", FieldType.INT) }.removed.id)
        bob.app.hideField(id, false, bob.repository.refresh())
        assertEquals("Points", alice.project().fieldsOf(TicketType.TASK).single().name)
        assertEquals(mapOf("name" to R.string.error_name_used), problems { bob.addField("points", FieldType.INT) })

        // or a new one, and then the old one can't come back under the same name
        alice.app.hideField(id, true, alice.repository.refresh())
        alice.app.addField(NewItem(alice.tracker.newCreated()), "Points", FieldType.STRING, setOf(TicketType.BUG), evenIfRemoved = true)
        assertEquals(mapOf("name" to R.string.error_name_used), problems { alice.app.hideField(id, false, alice.repository.refresh()) })
    }

    @Test
    fun fieldCanBeChangedForSomeTypes() = runBlocking<Unit> {
        val id = alice.addField("Points", FieldType.INT, usedBy = setOf(TicketType.TASK))
        suspend fun save(user: User, vararg values: Pair<String, String>, seen: Version) =
            user.app.saveField(id, values.toMap(), values.associate { (name, _) -> name to seen.blob("${RepoPaths.field("app", id)}/$name") })
        val seen = alice.repository.refresh()
        assertEquals(R.string.error_used_by, message { alice.addField("Nowhere", FieldType.INT, usedBy = emptySet()) })
        assertEquals(R.string.error_used_by, message { save(alice, "used-by/task" to "no", seen = seen) })
        save(alice, "used-by/bug" to "yes", seen = seen)
        save(bob, "name" to "Size", seen = seen)
        assertEquals("Size" to setOf(TicketType.TASK, TicketType.BUG), alice.project().fields.single().let { it.name to it.usedBy })
        failsWith<ConflictError> { save(alice, "name" to "Effort", seen = seen) }
    }

    @Test
    fun conversionsChangeNoTicket() = runBlocking<Unit> {
        val id = alice.addField("Flag", FieldType.BOOLEAN)
        alice.create(TicketType.TASK, "fields/$id" to "true")
        val form = bob.open("app-1", "fields/$id")
        suspend fun convert(to: FieldType) = alice.app.convertField(id, to, alice.repository.refresh())

        assertEquals(R.string.error_conversion, message { convert(FieldType.INT) })
        val before = alice.ticket("app-1")
        convert(FieldType.PRE_SELECTED_OPTIONS)
        assertEquals(listOf("false", "true"), alice.project().fields.single().options.map { it.text })
        assertEquals(before.valueOf(id), alice.ticket("app-1").valueOf(id))
        // Bob's form was opened before the conversion
        bob.tracker.saveTicket("app-1", mapOf("fields/$id" to "false"), form)

        convert(FieldType.FREE_OPTIONS)
        alice.set("app-1", "fields/$id" to "Maybe")
        convert(FieldType.PRE_SELECTED_OPTIONS)
        bob.create(TicketType.BUG, "fields/$id" to "Maybe")
        convert(FieldType.STRING)
        for (type in FieldType.entries - FieldType.STRING) assertEquals(R.string.error_conversion, message { convert(type) })
        assertEquals("Maybe", alice.ticket("app-2").valueOf(id))
    }

    @Test
    fun freeOptionsSuggestWhatTicketsHave() = runBlocking<Unit> {
        val id = alice.addField("Device", FieldType.FREE_OPTIONS, "Phone")
        val head = gitHub.settings.head
        suspend fun suggestions() = alice.project().let { it.suggestionsFor(it.fields.single()) }
        alice.create(TicketType.BUG, "fields/$id" to " Tablet ")
        bob.create(TicketType.BUG, "fields/$id" to "tablet")
        assertEquals("Tablet", bob.ticket("app-2").valueOf(id))
        assertEquals(listOf("Phone", "Tablet"), suggestions())
        assertEquals("users can't write there", head, gitHub.settings.head)
        assertEquals(mapOf(id to R.string.error_one_line), problems { alice.create(TicketType.BUG, "fields/$id" to "a\nb") })

        assertEquals(R.string.error_name_used, message { alice.app.addOption(id, "phone") })
        alice.app.hideOption(id, "Phone", true, alice.repository.refresh())
        // it can still be entered, but isn't suggested
        alice.set("app-1", "fields/$id" to "Phone")
        assertEquals("Phone" to listOf("Tablet"), alice.ticket("app-1").valueOf(id) to suggestions())

        alice.app.convertField(id, FieldType.PRE_SELECTED_OPTIONS, alice.repository.refresh())
        assertEquals(listOf("Phone" to true, "Tablet" to false), alice.project().fields.single().options.map { it.text to it.hidden })
        bob.create(TicketType.BUG, "fields/$id" to "Tablet")
    }

    @Test
    fun upperAndLowerCaseOfAFreeOptionCanBeCorrected() = runBlocking<Unit> {
        val id = alice.addField("Device", FieldType.FREE_OPTIONS)
        alice.create(TicketType.BUG, "fields/$id" to "iphone")
        alice.set("app-1", "fields/$id" to "iPhone")
        assertEquals("iPhone", bob.ticket("app-1").valueOf(id))
        // the text of another ticket still counts
        bob.create(TicketType.BUG, "fields/$id" to "IPHONE")
        assertEquals("iPhone", bob.ticket("app-2").valueOf(id))
    }

    @Test
    fun textThatOnlyTicketsHaveCanBeHidden() = runBlocking<Unit> {
        val id = alice.addField("Device", FieldType.FREE_OPTIONS, "Phone")
        for (text in listOf("Phone", "Tablte")) bob.create(TicketType.BUG, "fields/$id" to text)
        suspend fun texts() = alice.project().let { it.textsOnlyInTickets(it.fields.single()) }
        assertEquals(listOf("Tablte"), texts())
        val seen = alice.repository.refresh()
        assertEquals(R.string.error_gone, message { alice.app.hideOption(id, "Watch", true, seen) })
        assertEquals(R.string.error_gone, message { alice.app.hideOption(id, "Tablte", false, seen) })
        alice.app.hideOption(id, "Tablte", true, seen)
        val project = alice.project()
        assertEquals(emptyList<String>() to listOf("Phone"), texts() to project.suggestionsFor(project.fields.single()))
        assertEquals("Tablte", project.tickets.getValue("app-2").valueOf(id))
        // it can be suggested again like every hidden option
        alice.app.hideOption(id, "Tablte", false, alice.repository.refresh())
        assertEquals(listOf("Phone", "Tablte"), alice.project().let { it.suggestionsFor(it.fields.single()) })
    }

    @Test
    fun hiddenOptionCannotBeChosenAnymore() = runBlocking<Unit> {
        val id = alice.addField("Severity", FieldType.PRE_SELECTED_OPTIONS, "Low", "High")
        alice.create(TicketType.BUG, "fields/$id" to "High")
        alice.app.hideOption(id, "High", true, alice.repository.refresh())
        assertEquals("High", alice.set("app-1", "name" to "Other", "fields/$id" to "High").ticket("app-1")!!.valueOf(id))
        assertEquals(mapOf(id to R.string.error_option), problems { bob.create(TicketType.BUG, "fields/$id" to "High") })
        alice.app.addOption(id, "High")
        bob.create(TicketType.BUG, "fields/$id" to "High")
    }

    // Sprints

    private suspend fun createSprint(name: String, vararg values: Pair<String, String>): String {
        val draft = NewItem(alice.tracker.newCreated())
        alice.app.createSprint(draft, mapOf("name" to name) + values)
        return draft.id
    }

    @Test
    fun completingASprintMovesOpenTickets() = runBlocking<Unit> {
        val (one, two) = listOf(createSprint("One"), createSprint("Two"))
        alice.create(TicketType.TASK, "sprint" to one)
        alice.create(TicketType.BUG, "sprint" to one, "status" to "done")
        alice.create(TicketType.STEP, "parent" to "app-1")
        assertEquals(mapOf("sprint" to R.string.error_sprint_over), problems { alice.create(TicketType.MILESTONE, "sprint" to one) })
        alice.app.startSprint(one)
        assertEquals(R.string.error_sprint_active, message { bob.app.startSprint(two) })
        assertEquals(R.string.error_sprint_changed, message { bob.app.completeSprint(two, null) })
        assertEquals("One", alice.project().let { it.sprintOf(it.tickets.getValue("app-3")) }?.name)

        val heads = gitHub.settings.head to gitHub.tickets.head
        alice.app.completeSprint(one, two)
        fun parent(repo: FakeGitHub.Stored) = gitHub.commits.getValue(repo.head!!).parent
        assertEquals("one commit in each", heads, parent(gitHub.settings) to parent(gitHub.tickets))
        val project = bob.project()
        assertEquals(listOf(two, one), listOf("app-1", "app-2").map { project.tickets.getValue(it).sprint })
        assertEquals(null, project.activeSprint)
        assertEquals(mapOf("sprint" to R.string.error_sprint_over), problems { bob.create(TicketType.TASK, "sprint" to one) })

        // a reopened ticket of a completed sprint is in the backlog again
        assertFalse(project.isUnplanned(project.tickets.getValue("app-2")))
        val reopened = alice.set("app-2", "status" to "to-do").project("app")!!
        assertTrue(reopened.isUnplanned(reopened.tickets.getValue("app-2")))

        bob.app.startSprint(two)
        bob.app.completeSprint(two, null)
        assertTrue(bob.project().let { it.isUnplanned(it.tickets.getValue("app-1")) })
        assertEquals(R.string.error_sprint_over, message { bob.app.startSprint(two) })
    }

    @Test
    fun completingASprintCanGoOnAfterItsFirstHalf() = runBlocking<Unit> {
        val one = createSprint("One")
        alice.create(TicketType.TASK, "sprint" to one)
        alice.app.startSprint(one)
        gitHub.access["alice" to FakeGitHub.SETTINGS] = FakeGitHub.Access.READ
        assertTrue(failsWith<HalfCompletedError> { alice.app.completeSprint(one, null) }.cause is NotAdminError)
        assertEquals(one to null, alice.project().let { it.activeSprint?.id to it.tickets.getValue("app-1").sprint })
        failsWith<NotAdminError> { alice.app.completeSprint(one, null) }

        gitHub.access.clear()
        // added in between
        bob.create(TicketType.TASK, "sprint" to one)
        alice.app.completeSprint(one, null)
        val project = bob.project()
        assertEquals(true to null, project.sprints.single().completed to project.activeSprint)
        assertTrue(project.tickets.values.all(project::isUnplanned))
        val heads = gitHub.settings.head to gitHub.tickets.head
        bob.app.completeSprint(one, null)
        assertEquals("nothing is left to do", heads, gitHub.settings.head to gitHub.tickets.head)
    }

    @Test
    fun stoppingASprintUndoesItsStart() = runBlocking<Unit> {
        val (one, two) = listOf(createSprint("One"), createSprint("Two"))
        alice.create(TicketType.TASK, "sprint" to one)
        alice.app.startSprint(one)
        bob.app.stopSprint(one)
        val project = alice.project()
        assertEquals(null, project.activeSprint)
        assertEquals(true to one, project.sprints.first { it.id == one }.isOpen to project.tickets.getValue("app-1").sprint)

        // somebody else stopped it already and started another one, which stays active
        alice.app.startSprint(two)
        bob.app.stopSprint(one)
        assertEquals(two, bob.project().activeSprint?.id)
        alice.app.completeSprint(two, null)
        assertEquals(R.string.error_sprint_changed, message { bob.app.stopSprint(two) })
    }

    @Test
    fun reopenedSprintIsPlannedAndKeepsWhatIsLeftInIt() = runBlocking<Unit> {
        val (one, two) = listOf(createSprint("One"), createSprint("Two"))
        alice.create(TicketType.TASK, "sprint" to one)
        alice.create(TicketType.BUG, "sprint" to one, "status" to "done")
        alice.app.startSprint(one)
        alice.app.completeSprint(one, two)
        alice.app.startSprint(two)

        val seen = bob.repository.refresh().blob("${RepoPaths.sprint("app", one)}/goal")
        bob.app.saveSprint(one, mapOf("goal" to "Corrected"), mapOf("goal" to seen))
        assertEquals("Corrected" to true, bob.project().sprints.first { it.id == one }.let { it.goal to it.completed })

        bob.app.reopenSprint(one)
        val project = alice.project()
        assertEquals(two, project.activeSprint?.id)
        assertEquals(listOf(two, one), listOf("app-1", "app-2").map { project.tickets.getValue(it).sprint })
        assertEquals(R.string.error_sprint_active, message { bob.app.startSprint(one) })
        val head = gitHub.settings.head
        alice.app.reopenSprint(one)
        assertEquals("nothing is left to do", head, gitHub.settings.head)
        alice.app.stopSprint(two)
        alice.app.startSprint(one)
    }

    @Test
    fun removedSprintCanBeRestoredWithItsTickets() = runBlocking<Unit> {
        val (one, two) = listOf(createSprint("One"), createSprint("Two"))
        alice.create(TicketType.TASK, "sprint" to one)
        val seen = alice.repository.refresh()
        bob.app.startSprint(one)
        assertEquals("started by somebody else", R.string.error_sprint_stop_first, message { alice.app.hideSprint(one, true, seen) })
        bob.app.stopSprint(one)
        alice.app.hideSprint(one, true, seen)

        var project = bob.project()
        assertEquals(true, project.isUnplanned(project.tickets.getValue("app-1")))
        assertEquals(R.string.error_sprint_over, message { bob.app.startSprint(one) })
        assertEquals(mapOf("sprint" to R.string.error_sprint_over), problems { bob.create(TicketType.TASK, "sprint" to one) })
        bob.app.startSprint(two)
        assertEquals(R.string.error_sprint_over, message { bob.app.completeSprint(two, one) })

        bob.app.hideSprint(one, false, bob.repository.refresh())
        project = alice.project()
        assertEquals(false, project.isUnplanned(project.tickets.getValue("app-1")))
        assertEquals(two, project.activeSprint?.id)
        alice.app.completeSprint(two, null)
        assertEquals("a completed one can't be removed", R.string.error_sprint_changed, message { bob.app.hideSprint(two, true, bob.repository.refresh()) })
    }

    @Test
    fun repeatedRestoreDoesNotStopTheSprint() = runBlocking<Unit> {
        val one = createSprint("One")
        alice.app.hideSprint(one, true, alice.repository.refresh())
        val seen = alice.repository.refresh()
        bob.app.hideSprint(one, false, bob.repository.refresh())
        bob.app.startSprint(one)
        val head = gitHub.settings.head
        alice.app.hideSprint(one, false, seen)
        assertEquals("nothing is left to do", head, gitHub.settings.head)
        assertEquals(one, alice.project().activeSprint?.id)
    }

    @Test
    fun sprintNeverBecomesActiveByItself() = runBlocking<Unit> {
        val one = createSprint("One")
        // the result of merging with Git: one user started the sprint, the other one completed and removed it
        val path = RepoPaths.sprint("app", one)
        gitHub.push("bob", "Merge", mapOf("projects/app/active-sprint" to one, "$path/completed" to "yes", "$path/hidden" to "yes").mapValues { HashedFile.encode(it.value) })
        alice.app.hideSprint(one, false, alice.repository.refresh())
        alice.app.reopenSprint(one)
        val project = bob.project()
        assertEquals(true to null, project.sprints.single().isOpen to project.activeSprint)
    }

    @Test
    fun sprintNeedsANameAndValidDates() = runBlocking<Unit> {
        assertEquals(mapOf("name" to R.string.error_required), problems { createSprint(" ") })
        assertEquals(mapOf("start" to R.string.error_date), problems { createSprint("One", "start" to "2026-1-5") })
        val id = createSprint("One", "start" to "2026-01-05", "end" to "2026-01-05")
        val path = RepoPaths.sprint("app", id)
        val seen = alice.repository.refresh()
        assertEquals(mapOf("end" to R.string.error_end_date), problems { alice.app.saveSprint(id, mapOf("end" to "2026-01-04"), mapOf("end" to seen.blob("$path/end"))) })
        // Alice moves the start while Bob moves the end, which only fits the old start
        alice.app.saveSprint(id, mapOf("start" to "2026-01-10", "end" to "2026-01-20"), listOf("start", "end").associateWith { seen.blob("$path/$it") })
        failsWith<ConflictError> { bob.app.saveSprint(id, mapOf("end" to "2026-01-07"), mapOf("end" to seen.blob("$path/end"))) }
    }

    @Test
    fun tryingAgainCreatesNoSecondSprint() = runBlocking<Unit> {
        val draft = NewItem(alice.tracker.newCreated())
        gitHub.goOfflineAfterMove = true
        failsWith<UnknownOutcomeError> { alice.app.createSprint(draft, mapOf("name" to "One")) }
        gitHub.offline = false
        alice.app.createSprint(draft, mapOf("name" to "One", "goal" to "Finish"))
        assertEquals("One" to "Finish", alice.project().sprints.single().let { it.name to it.goal })
    }
}
