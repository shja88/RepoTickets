package com.just4apps.tickets

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.just4apps.tickets.data.Author
import com.just4apps.tickets.data.GitClient
import com.just4apps.tickets.data.Repo
import com.just4apps.tickets.repo.FieldType
import com.just4apps.tickets.repo.HashedFile
import com.just4apps.tickets.repo.NewItem
import com.just4apps.tickets.repo.NewTicket
import com.just4apps.tickets.repo.ProjectTracker
import com.just4apps.tickets.repo.RepoPaths
import com.just4apps.tickets.repo.Repository
import com.just4apps.tickets.repo.TicketType
import com.just4apps.tickets.repo.Tracker
import com.just4apps.tickets.shared.database.KeyValueDal
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Alice uses the app on the device while Bob changes the same tickets. GitHub is a fake server on the device. */
@RunWith(AndroidJUnit4::class)
class TwoUsersTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val gitHub = FakeGitHub()
    private lateinit var url: String
    private lateinit var activity: ActivityScenario<MainActivity>

    @Before
    fun start() {
        KeyValueBl(context).run { getAccount()?.let { account -> getDrafts(account).forEach { removeDraft(account, it.key) } } }
        KeyValueDal(context).run { listOf(KeyValueBl.ACCOUNT_KEY, KeyValueBl.SECONDS_BETWEEN_CHECKS_KEY).forEach(::delete) }
        url = gitHub.start()
        (context.applicationContext as TicketsApp).run { apiUrl = url; gitUrl = url; accessCheckInterval = 10 * 60_000L }
        activity = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun stop() {
        activity.close()
        gitHub.stop()
    }

    private fun tag(tag: String) = compose.onNodeWithTag(tag)
    private fun text(text: String) = compose.onNodeWithText(text, substring = true)
    private fun SemanticsNodeInteraction.type(text: String) = closingKeyboard { performTextInput(text) }
    private fun SemanticsNodeInteraction.retype(text: String) = closingKeyboard { performTextReplacement(text) }

    /** While the keyboard slides in it moves the layout, and the next tap could miss */
    private fun closingKeyboard(action: () -> Unit) {
        action()
        Espresso.closeSoftKeyboard()
        compose.waitForIdle()
    }

    private fun waitFor(text: String) = compose.waitUntil(15_000) { compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }
    private fun waitForTag(tag: String) = compose.waitUntil(15_000) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }
    private fun button(description: String): SemanticsNodeInteraction = compose.onNodeWithContentDescription(description)
    private fun file(path: String) = gitHub.files[path]?.let(HashedFile::decode)
    private fun saved(name: String, ticket: String = "app-1") = file("${RepoPaths.ticket(ticket)}/$name")?.value

    /** The app hears a little later than the server that something was saved */
    private fun waitForSaved(name: String, value: String, ticket: String = "app-1") {
        compose.waitUntil(15_000) { saved(name, ticket) == value }
        waitUntilGone(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate))
    }

    private fun waitUntilGone(matcher: SemanticsMatcher) =
        compose.waitUntil(15_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isEmpty() }

    private fun screenshot(name: String) {
        compose.waitForIdle()
        val folder = File(context.getExternalFilesDir(null), "shots").apply { mkdirs() }
        File(folder, "$name.png").outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private val bob by lazy {
        Tracker(Repository(GitClient("token-bob", url), Repo("alice", "work", "main", canWrite = true, archived = false), Repo("alice", "work-tickets", "main", canWrite = true, archived = false), Author("bob", 1)), "bob")
    }

    private fun bobEdits(name: String, value: String, ticket: String = "app-1") = runBlocking {
        val version = bob.repository.refresh()
        bob.saveTicket(ticket, mapOf(name to value), mapOf(name to version.blob("${RepoPaths.ticket(ticket)}/$name")))
    }

    private fun bobCreates(type: TicketType, vararg values: Pair<String, String>) =
        runBlocking { bob.createTicket(NewTicket("app", type, bob.newCreated()), values.toMap()) }

    /** Closes the app and opens it again. The new activity knows only what is stored on the device. */
    private fun restart() {
        activity.close()
        activity = ActivityScenario.launch(MainActivity::class.java)
    }

    /** Starts the drag and doesn't wait for its end */
    private fun dragToInProgress(millis: Int) {
        compose.waitForIdle()
        fun target() = tag("column-in-progress").fetchSemanticsNode().boundsInWindow.left + 30
        // on a small screen almost nothing of the second column is visible
        val hidden = target() + 10 - compose.onRoot().fetchSemanticsNode().size.width
        if (hidden > 0) tag("board").performSemanticsAction(SemanticsActions.ScrollBy) { it(hidden, 0f) }
        compose.waitForIdle()
        val card = tag("card-app-1").fetchSemanticsNode().boundsInWindow.center
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("input draganddrop ${card.x} ${card.y} ${target()} ${card.y} $millis").close()
    }

    private fun createProject() {
        tag("url").type(REPO)
        tag("token").type("token-alice")
        tag("connect").performScrollTo().performClick()
        waitForTag("tickets-name")
        tag("tickets-name").performScrollTo().assertTextContains("work-tickets")
        tag("create").performScrollTo().performClick()
        waitFor("No projects yet")
        button("New project").performClick()
        tag("input-name").type("App")
        tag("input-key").type("APP")
        tag("save").performClick()
        waitFor("To do (0)")
    }

    private fun createFirstTicket() {
        createProject()
        button("New ticket").performClick()
        tag("input-name").type("Login fails")
        tag("save").performClick()
        waitFor("Created by alice")
        dismissMessage()
    }

    /** The message at the bottom would cover buttons for a few seconds */
    private fun dismissMessage() {
        val message = SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss)
        compose.waitUntil(15_000) { compose.onAllNodes(message).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(message).performSemanticsAction(SemanticsActions.Dismiss)
        waitUntilGone(message)
    }

    private fun openBoard() {
        createFirstTicket()
        button("Back").performClick()
        waitForTag("card-app-1")
    }

    /** On a small screen only one column is visible */
    private fun waitForColumn(id: String, title: String) {
        tag("board").performScrollToNode(hasTestTag("column-$id"))
        waitFor(title)
    }

    private fun choose(field: String, option: String) {
        tag("input-$field").performScrollTo().performClick()
        waitFor(option)
        // a long menu has to be scrolled on a small screen
        compose.onAllNodesWithText(option).onLast().performScrollTo().performClick()
        compose.waitForIdle()
    }

    @Test
    fun conflictingEditIsNotSavedUntilTheFieldIsRefreshed() {
        createFirstTicket()
        assertEquals(setOf(FakeGitHub.SETTINGS, FakeGitHub.TICKETS), gitHub.privateRepos)

        tag("input-name").performScrollTo().retype("Login fails on tablets")
        tag("input-description").performScrollTo().type("Steps to reproduce")
        text("Not saved yet: Description, Name").assertIsDisplayed()
        screenshot("1-unsaved")
        bobEdits("name", "Login fails on phones")
        tag("save").performClick()

        waitFor("Refresh first: Name")
        text("Nothing was saved").assertIsDisplayed()
        text("Not saved yet: Description, Name").assertIsDisplayed()
        tag("save").assertIsNotEnabled()
        assertEquals("Login fails on phones" to "", saved("name") to saved("description").orEmpty())
        tag("field-name").performScrollTo()
        screenshot("2-conflict")

        tag("refresh-name").performClick()
        // the keyboard can move the layout for a moment
        compose.waitUntil(15_000) { runCatching { text("What you had entered").performScrollTo().assertIsDisplayed() }.isSuccess }
        screenshot("3-refreshed")
        tag("input-name").retype("Login fails on phones and tablets")
        tag("save").assertIsEnabled().performClick()
        waitForSaved("description", "Steps to reproduce")
        assertEquals("Login fails on phones and tablets", saved("name"))
    }

    // Drafts

    @Test
    fun unsavedChangesSurviveARestartAndStillConflict() {
        createFirstTicket()
        tag("input-name").performScrollTo().retype("Mine")
        tag("comment").performScrollTo().type("Half a comment")
        bobEdits("name", "Bob's")
        restart()
        // directly on the ticket, without tapping anything
        waitFor("Saved value: Bob's")
        tag("input-name").assertTextContains("Mine")
        tag("comment").performScrollTo().assertTextContains("Half a comment")
        tag("refresh-name").performScrollTo().performClick()
        restart()
        waitFor("What you had entered")
        text("Mine").assertExists()

        button("Back").performClick()
        text("Discard them?").assertIsDisplayed()
        compose.onNodeWithText("Discard").performClick()
        waitForTag("card-app-1")
        restart()
        waitFor("Open tickets: 1")
    }

    @Test
    fun newTicketIsNotCreatedTwiceWhenTheAppIsClosedWhileSaving() {
        createProject()
        button("New ticket").performClick()
        tag("input-name").type("Only once")
        gitHub.goOfflineAfterMove = true
        tag("save").performClick()
        waitFor("Maybe not saved")
        restart()
        gitHub.offline = false
        // the first attempt to load may have failed
        waitFor("Retry")
        compose.onNodeWithText("Retry").performClick()
        waitForTag("input-name")
        tag("input-name").assertTextContains("Only once")
        tag("save").performClick()
        waitFor("Created by alice")
        assertEquals(setOf("app-1"), gitHub.files.keys.filter { "/tickets/" in it }.map { it.split('/')[3] }.toSet())
    }

    @Test
    fun editedCommentSurvivesARestart() {
        createFirstTicket()
        tag("comment").performScrollTo().type("Hello")
        tag("post").performScrollTo().performClick()
        waitFor("Edit")
        // the keyboard can come back for a moment and push the button away, so the first tap may miss
        Espresso.closeSoftKeyboard()
        compose.waitUntil(15_000) {
            runCatching { compose.onNodeWithText("Edit").performScrollTo().assertIsDisplayed().performClick() }
            compose.onAllNodes(hasTestTag("input-text")).fetchSemanticsNodes().isNotEmpty()
        }
        tag("input-text").retype("Hello everybody")
        restart()
        waitForTag("input-text")
        tag("input-text").assertTextContains("Hello everybody")
        tag("save-comment").performClick()
        compose.waitUntil(15_000) { gitHub.files.any { "Hello everybody" in it.value } }
        waitFor("edited")
    }

    /** The device can't decrypt the stored token anymore, so the app asks for a new one when it's opened */
    private fun connectAgainWithADraft(whileClosed: () -> Unit) {
        createFirstTicket()
        tag("input-name").performScrollTo().retype("Mine")
        text("Not saved yet: Name").assertIsDisplayed()
        activity.close()
        KeyValueDal(context).run { upsertJsonObj(KeyValueBl.ACCOUNT_KEY, getJsonObj(KeyValueBl.ACCOUNT_KEY)!!.put("token", "AAAA")) }
        whileClosed()
        activity = ActivityScenario.launch(MainActivity::class.java)
        waitForTag("token")
        tag("token").type("token-alice")
        tag("connect").performScrollTo().performClick()
        waitUntilGone(hasTestTag("connect"))
        waitForTag("input-name")
        tag("input-name").assertTextContains("Mine")
    }

    @Test
    fun draftSurvivesConnectingAgain() = connectAgainWithADraft {}

    @Test
    fun draftSurvivesConnectingAgainAfterTheRepositoryWasRenamed() =
        connectAgainWithADraft { gitHub.rename(FakeGitHub.SETTINGS, "alice/planning") }

    // Two quick taps

    /** The second tap arrives before the screen has changed */
    private fun SemanticsNodeInteraction.tapTwice() {
        val tap = fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnUiThread { repeat(2) { tap() } }
    }

    @Test
    fun secondTapOnDiscardKeepsTheFormBelow() {
        createFirstTicket()
        tag("input-name").performScrollTo().retype("Mine")
        compose.onNodeWithText("Add: Step").performScrollTo().performClick()
        waitFor("New ticket")
        tag("input-name").type("Not needed")
        button("Back").performClick()
        text("Discard them?").assertIsDisplayed()
        compose.onNodeWithText("Discard").tapTwice()
        waitFor("Not saved yet: Name")
        tag("input-name").assertTextContains("Mine")
    }

    @Test
    fun secondTapOnBackIsIgnored() {
        createProject()
        button("Back").tapTwice()
        waitForTag("project-app")
    }

    // Board

    @Test
    fun conflictingMoveOnTheBoardIsMarkedOnTheCard() {
        openBoard()
        bobEdits("status", "done")
        button("Move to").performClick()
        compose.onNodeWithText("In progress").performClick()
        waitFor("Somebody else changed Status to: Done")
        assertEquals("done", saved("status"))
        screenshot("4-board-conflict")
        waitForColumn("in-progress", "In progress (1)")
        text("Refresh this field").performClick()
        waitForColumn("in-progress", "In progress (0)")
        waitForColumn("to-do", "To do (0)")
        waitForColumn("done", "Done (1)")
    }

    @Test
    fun draggingACardToAnotherColumnSavesItsStatus() {
        openBoard()
        dragToInProgress(millis = 1_500)
        waitForSaved("status", "in-progress")
        waitFor("In progress (1)")
        screenshot("5-board-dragged")
    }

    @Test
    fun changeThatArrivesDuringADragIsNotOverwritten() {
        openBoard()
        dragToInProgress(millis = 8_000)
        // unlike sleeping, this lets the app notice the long press
        val start = System.nanoTime()
        compose.waitUntil(5_000) { System.nanoTime() - start > 1_500_000_000 }
        bobEdits("status", "done")
        button("Refresh").performClick()
        // the app knows Bob's change before the card is dropped
        waitFor("To do (0)")
        text("Somebody else changed").assertDoesNotExist()
        waitFor("Somebody else changed Status to: Done")
        assertEquals("done", saved("status"))
    }

    @Test
    fun cardAndStepOpenTheirTickets() {
        openBoard()
        bobCreates(TicketType.STEP, "name" to "Find the cause", "parent" to "app-1")
        button("Refresh").performClick()
        waitForTag("step-app-2")
        screenshot("6-board-steps")
        tag("step-app-2").performClick()
        waitForTag("input-name")
        tag("input-name").assertTextContains("Find the cause")
        button("Back").performClick()
        waitForTag("card-app-1")
        // below the middle there is the step
        tag("card-app-1").performTouchInput { click(topCenter + Offset(0f, 60f)) }
        waitForTag("input-name")
        tag("input-name").assertTextContains("Login fails")
    }

    // Questions

    @Test
    fun closingAParentAsksWhatToDoWithItsChildren() {
        openBoard()
        bobCreates(TicketType.STEP, "name" to "Find the cause", "parent" to "app-1")
        button("Refresh").performClick()
        waitForTag("step-app-2")
        fun moveToDone() {
            compose.onAllNodesWithContentDescription("Move to").onFirst().performClick()
            compose.onAllNodesWithText("Done").onLast().performClick()
            waitFor("are still open: app-2")
        }
        moveToDone()
        screenshot("7-question")
        compose.onNodeWithText("Unlink them").assertDoesNotExist()
        compose.onNodeWithText("Cancel").performClick()
        waitFor("To do (1)")
        assertEquals("to-do", saved("status"))

        moveToDone()
        compose.onNodeWithText("Move them to won't do").performClick()
        waitForSaved("status", "done")
        assertEquals("wont-do", saved("status", "app-2"))
        waitFor("To do (0)")

        // a new step in the closed task
        tag("board").performScrollToNode(hasTestTag("column-done"))
        tag("card-app-1").performTouchInput { click(topCenter + Offset(0f, 60f)) }
        waitFor("Created by alice")
        compose.onNodeWithText("Add: Step").performScrollTo().performClick()
        tag("input-name").type("One more")
        tag("save").performClick()
        waitFor("The parent is closed: app-1")
        compose.onNodeWithText("Reopen the parent").performClick()
        waitForSaved("name", "One more", "app-3")
        assertEquals("to-do", saved("status"))
    }

    @Test
    fun twoQuestionsAreAskedOneAfterTheOther() {
        openBoard()
        bobCreates(TicketType.TASK, "name" to "Second")
        for (parent in listOf("app-1", "app-2")) bobCreates(TicketType.STEP, "name" to "Step", "parent" to parent)
        button("Refresh").performClick()
        waitForTag("step-app-4")
        fun card(id: String) = hasAnyAncestor(hasTestTag("card-$id"))
        // both saves have to run before the first question covers the board
        val answer = CountDownLatch(1)
        gitHub.beforeAnswer = { answer.await(20, TimeUnit.SECONDS) }
        for (id in listOf("app-1", "app-2")) {
            // the second one belongs to the step inside
            compose.onAllNodes(hasContentDescription("Move to") and card(id)).onFirst().performClick()
            compose.onAllNodesWithText("Done").onLast().performClick()
        }
        gitHub.beforeAnswer = null
        answer.countDown()
        repeat(2) {
            waitFor("are still open")
            compose.onNodeWithText("Move them to done").performClick()
            compose.waitForIdle()
        }
        waitForSaved("status", "done", "app-1")
        waitForSaved("status", "done", "app-2")
        assertEquals("done" to "done", saved("status", "app-3") to saved("status", "app-4"))
    }

    @Test
    fun valueOfARemovedFieldIsNotDroppedFromANewTicket() {
        createProject()
        val app = ProjectTracker(bob.repository, "app")
        val field = NewItem(bob.newCreated())
        runBlocking { app.addField(field, "Steps to reproduce", FieldType.STRING, setOf(TicketType.TASK)) }
        button("Refresh").performClick()
        button("New ticket").performClick()
        val name = "fields/${field.id}"
        waitForTag("input-$name")
        tag("input-name").type("Crash")
        tag("input-$name").performScrollTo().type("Open the app")
        runBlocking { app.hideField(field.id, true, bob.repository.refresh()) }
        tag("save").performClick()
        waitFor("This field was removed")
        tag("input-$name").performScrollTo().assertTextContains("Open the app")
        assertEquals(null, saved("name"))
        tag("input-$name").performTextReplacement("")
        Espresso.closeSoftKeyboard()
        tag("save").performClick()
        waitForSaved("name", "Crash")
    }

    @Test
    fun milestoneFiltersTheBoardAndCanBeClosedWithoutItsTickets() {
        openBoard()
        compose.onNodeWithText("Milestones").performClick()
        compose.onNodeWithText("New milestone").performClick()
        tag("input-name").type("Version 1")
        screenshot("12-new-ticket")
        tag("save").performClick()
        waitForSaved("name", "Version 1", "app-2")
        waitFor("Created by alice")
        bobEdits("parent", "app-2")
        button("Back").performClick()
        button("Refresh").performClick()
        waitFor("Closed: 0 of 1")
        screenshot("13-milestones")

        compose.onNodeWithText("Board").performClick()
        waitFor("To do (1)")
        fun filter(name: String) {
            tag("milestone-filter").performClick()
            compose.onAllNodesWithText(name).onLast().performClick()
        }
        filter("No milestone")
        waitFor("To do (0)")
        filter("Version 1")
        waitFor("To do (1)")

        compose.onNodeWithText("Milestones").performClick()
        button("Move to").performClick()
        compose.onNodeWithText("Done").performClick()
        waitFor("are still open: app-1")
        compose.onNodeWithText("Unlink them").performClick()
        waitForSaved("status", "done", "app-2")
        assertEquals("to-do" to "", saved("status") to saved("parent").orEmpty())
    }

    // Project settings and sprints

    @Test
    fun addedFieldCanBeUsedConvertedAndRemoved() {
        openBoard()
        button("Project settings").performClick()
        compose.onNodeWithText("New field").performScrollTo().performClick()
        tag("input-name").type("Device")
        choose("type", "List that anybody can add to")
        tag("input-options").performScrollTo().type("Phone")
        tag("input-used-by/task").performScrollTo().performClick()
        tag("save").performClick()
        waitFor("List that anybody can add to · Task")
        screenshot("8-project-settings")
        val id = gitHub.files.keys.first { it.startsWith("projects/app/fields/") }.split('/')[3]

        button("Back").performClick()
        tag("card-app-1").performClick()
        waitForTag("input-fields/$id")
        tag("input-fields/$id").performScrollTo().type("Tablet")
        tag("save").performClick()
        waitForSaved("fields/$id", "Tablet")
        dismissMessage()

        // what tickets have is suggested
        bobCreates(TicketType.TASK, "name" to "Second")
        button("Refresh").performClick()
        tag("input-fields/$id").performScrollTo().performTextReplacement("")
        waitFor("Phone")
        waitFor("Tablet")
        tag("undo-fields/$id").performScrollTo().performClick()
        Espresso.closeSoftKeyboard()

        button("Back").performClick()
        button("Project settings").performClick()
        compose.onNodeWithText("Edit").performScrollTo().performClick()
        waitForTag("convert")
        screenshot("11-field")
        tag("input-used-by/task").performScrollTo().performClick()
        tag("undo-used-by/task").performScrollTo().performClick()
        tag("convert").performScrollTo().performClick()
        compose.onNodeWithText("Text").performClick()
        text("can't convert it back").assertIsDisplayed()
        compose.onNodeWithText("Convert").performClick()
        waitFor("Type: Text")
        compose.onNodeWithText("Remove field").performScrollTo().performClick()
        compose.onNodeWithText("Remove").performClick()
        waitFor("This field was removed")
        button("Back").performClick()
        waitFor("Removed fields")
        assertEquals("Tablet", saved("fields/$id"))

        compose.onNodeWithText("New field").performScrollTo().performClick()
        tag("input-name").type("device")
        choose("type", "Date")
        tag("input-used-by/bug").performScrollTo().performClick()
        tag("save").performClick()
        waitFor("There was a field called Device before")
        compose.onNodeWithText("Restore the old field").performClick()
        waitFor("Text · Task")
    }

    @Test
    fun columnsCanBeAddedAndHidden() {
        createProject()
        button("Project settings").performClick()
        compose.onNodeWithText("New column").performScrollTo().performClick()
        tag("input-name").type("Review")
        tag("save").performClick()
        waitForTag("settings-column-in-progress")
        waitFor("Review")
        tag("settings-column-in-progress").performScrollTo()
        compose.onAllNodesWithText("Hide").onFirst().performClick()
        waitFor("Show")
        button("Back").performClick()
        waitFor("Review (0)")
        text("In progress (").assertDoesNotExist()
    }

    @Test
    fun completingASprintMovesItsOpenTickets() {
        openBoard()
        compose.onNodeWithText("Backlog").performClick()
        compose.onNodeWithText("New sprint").performClick()
        tag("input-name").type("First sprint")
        tag("save").performClick()
        waitFor("First sprint · Planned")
        button("Move to").performClick()
        compose.onAllNodesWithText("First sprint").onLast().performClick()
        compose.waitUntil(15_000) { !saved("sprint").isNullOrEmpty() }
        compose.onNodeWithText("Start").performClick()
        waitFor("First sprint · Active")
        screenshot("9-backlog")
        compose.onNodeWithText("Complete").performClick()
        waitFor("Unfinished tickets: 1")
        compose.onAllNodesWithText("Complete").onLast().performClick()
        waitForSaved("sprint", "")
        waitFor("First sprint · Completed")
    }

    @Test
    fun sprintCanBeStoppedRemovedAndReopened() {
        openBoard()
        compose.onNodeWithText("Backlog").performClick()
        compose.onNodeWithText("New sprint").performClick()
        tag("input-name").type("First sprint")
        tag("save").performClick()
        waitFor("First sprint · Planned")
        compose.onNodeWithText("Start").performClick()
        waitFor("First sprint · Active")
        compose.onNodeWithText("Remove").assertDoesNotExist()
        compose.onNodeWithText("Stop").performClick()
        waitFor("First sprint · Planned")

        compose.onNodeWithText("Remove").performClick()
        waitFor("First sprint · Removed")
        text("First sprint").performClick()
        compose.onNodeWithText("Restore").performClick()
        waitFor("First sprint · Planned")

        compose.onNodeWithText("Start").performClick()
        waitFor("First sprint · Active")
        compose.onNodeWithText("Complete").performClick()
        waitFor("Unfinished tickets: 0")
        compose.onAllNodesWithText("Complete").onLast().performClick()
        waitFor("First sprint · Completed")

        // damage in a completed sprint is reported when it's opened, also if it happens again
        val path = gitHub.files.keys.single { "/sprints/" in it && it.endsWith("/name") }
        fun damage(old: String, new: String) = gitHub.push("bob", "By hand", mapOf(path to gitHub.files.getValue(path).replace(old, new)))
        damage("First sprint", "Broken")
        button("Refresh").performClick()
        waitFor("Broken · Completed")
        waitFor("This sprint was changed without the app")
        // the list is still expanded
        screenshot("15-completed-sprint")
        compose.onNodeWithText("Edit").performClick()
        waitFor("Now: Broken")
        damage("Broken", "Worse")
        button("Back").performClick()
        waitFor("Broken · Completed")
        button("Refresh").performClick()
        waitFor("Worse · Completed")
        compose.onNodeWithText("Edit").performClick()
        waitFor("Now: Worse")
        tag("input-name").retype("First sprint")
        tag("save").performClick()
        compose.waitUntil(15_000) { file(path) == HashedFile("First sprint", true) }

        waitFor("First sprint · Completed")
        text("This sprint was changed without the app").assertDoesNotExist()
        compose.onNodeWithText("Reopen").performClick()
        waitFor("First sprint · Planned")

        damage("First sprint", "Broken")
        button("Refresh").performClick()
        waitFor("Broken · Planned")
        waitFor("This sprint was changed without the app")
    }

    // Admins and regular users

    @Test
    fun publicSettingsNeedTheUsersConsent() {
        tag("url").type(REPO)
        tag("token").type("token-alice")
        tag("connect").performScrollTo().performClick()
        waitForTag("tickets-name")
        text("all of them will be admins").assertExists()
        tag("public-warning").assertDoesNotExist()
        tag("create").assertIsEnabled()
        screenshot("16-private-settings")

        tag("public").performScrollTo().performClick()
        waitFor("Public can't be undone")
        text("Everybody on the internet can read the settings, not only your users").assertExists()
        tag("public-warning").performScrollTo()
        screenshot("17-public-warning")
        tag("create").assertIsNotEnabled()
        tag("understood").performScrollTo().performClick()
        tag("create").assertIsEnabled()
        // the consent doesn't stay when the user changes the toggle
        tag("public").performScrollTo().performClick()
        tag("public").performClick()
        tag("create").assertIsNotEnabled()
        assertEquals(emptySet<String>(), gitHub.repos)

        tag("understood").performScrollTo().performClick()
        screenshot("18-understood")
        tag("create").performScrollTo().performClick()
        waitFor("No projects yet")
        assertEquals(setOf(FakeGitHub.TICKETS), gitHub.privateRepos)
        button("New project").performClick()
        tag("public-notice").assertIsDisplayed()
        screenshot("19-public-notice")
    }

    @Test
    fun consentIsOnlyForOneRepositoryAndOneVisit() {
        for ((address, name) in listOf(REPO to "work-tickets", "https://github.com/alice/other" to "other-tickets", REPO to "work-tickets")) {
            tag("url").performScrollTo().retype(address)
            // it isn't kept when the user leaves the screen
            tag("token").type("token-alice")
            tag("connect").performScrollTo().performClick()
            waitForTag("tickets-name")
            text("The app can't see this repository").assertExists()
            tag("tickets-name").performScrollTo().assertTextContains(name)
            tag("public-warning").assertDoesNotExist()
            tag("public").performScrollTo().performClick()
            tag("create").assertIsNotEnabled()
            tag("understood").performScrollTo().performClick()
            tag("create").assertIsEnabled()
            tag("tickets-name").performScrollTo().retype("mine")
            // turning the device keeps what the user entered
            activity.recreate()
            waitForTag("tickets-name")
            tag("tickets-name").performScrollTo().assertTextContains("mine")
            tag("create").assertIsEnabled()
            button("Back").performClick()
            waitForTag("url")
        }
        assertEquals(emptySet<String>(), gitHub.repos)
    }

    @Test
    fun creatingTheRepositoriesCannotBeLeft() {
        tag("url").type(REPO)
        tag("token").type("token-alice")
        tag("connect").performScrollTo().performClick()
        waitForTag("tickets-name")
        val finish = CountDownLatch(1)
        gitHub.beforeMove = { finish.await(20, TimeUnit.SECONDS) }
        tag("create").performScrollTo().performClick()
        button("Back").performClick()
        waitFor("Still saving")
        tag("tickets-name").assertExists()
        finish.countDown()
        waitFor("No projects yet")
    }

    @Test
    fun organizationGetsItsOwnExplanation() {
        gitHub.organizations += "acme"
        tag("url").type("https://github.com/acme/work")
        tag("token").type("token-alice")
        tag("connect").performScrollTo().performClick()
        waitForTag("tickets-name")
        text("Give regular users Read access to the settings repository").assertExists()
        tag("public").performScrollTo().performClick()
        waitForTag("public-warning")
        text("This isn't needed in an organization").assertExists()
        tag("create").assertIsNotEnabled()
        assertEquals(emptySet<String>(), gitHub.repos)
    }

    @Test
    fun publishingTextsOfTicketsNeedsAWarning() {
        gitHub.setUp()
        gitHub.privateRepos -= FakeGitHub.SETTINGS
        val field = NewItem(bob.newCreated())
        runBlocking {
            bob.createProject(NewItem(bob.newCreated()), "app", "App")
            ProjectTracker(bob.repository, "app").addField(field, "Device", FieldType.FREE_OPTIONS, setOf(TicketType.BUG))
        }
        bobCreates(TicketType.BUG, "name" to "First", "fields/${field.id}" to "Tablet")
        tag("url").type(REPO)
        tag("token").type("token-alice")
        tag("connect").performScrollTo().performClick()
        waitForTag("project-app")
        tag("project-app").performClick()
        waitFor("To do (1)")
        dismissMessage()
        button("Project settings").performClick()
        compose.onNodeWithText("Edit").performScrollTo().performClick()
        waitForTag("convert")
        tag("convert").performScrollTo().performClick()
        compose.onNodeWithText("One of a list").performClick()
        waitFor("everybody on the internet can then read these texts from your tickets")
        assertTrue(gitHub.settings.files.values.none { "Tablet" in it })
        compose.onNodeWithText("Convert").performClick()
        compose.waitUntil(15_000) { gitHub.settings.files.values.any { "Tablet" in it } }
    }

    @Test
    fun repositoriesThatBecomePublicAreNoticed() {
        gitHub.setUp()
        val field = NewItem(bob.newCreated())
        runBlocking {
            bob.createProject(NewItem(bob.newCreated()), "app", "App")
            ProjectTracker(bob.repository, "app").addField(field, "Device", FieldType.FREE_OPTIONS, setOf(TicketType.BUG))
        }
        for (text in listOf("Tablet", "Fone")) bobCreates(TicketType.BUG, "name" to "Bug", "fields/${field.id}" to text)
        fun published(text: String) = gitHub.settings.files.values.any { text in it }
        tag("url").type(REPO)
        tag("token").type("token-alice")
        tag("connect").performScrollTo().performClick()
        waitForTag("project-app")
        tag("project-app").performClick()
        waitFor("To do (2)")
        dismissMessage()
        button("Project settings").performClick()
        compose.onNodeWithText("Edit").performScrollTo().performClick()
        waitForTag("convert")
        tag("hide-text-Fone").performScrollTo()
        screenshot("21-texts-in-tickets")
        tag("hide-text-Fone").performClick()
        waitFor("Stop suggesting Fone?")
        tag("public-notice").assertDoesNotExist()
        compose.onAllNodesWithText("Hide").onLast().performClick()
        compose.waitUntil(15_000) { published("Fone") }
        waitUntilGone(hasTestTag("hide-text-Fone"))

        // the app doesn't know it yet when the user converts the field
        gitHub.privateRepos -= FakeGitHub.SETTINGS
        fun convert() {
            tag("convert").performScrollTo().performClick()
            compose.onNodeWithText("One of a list").performClick()
            waitFor("become options that only admins can change")
        }
        convert()
        text("can then read these texts").assertDoesNotExist()
        compose.onNodeWithText("Convert").performClick()
        waitFor("The settings repository has become public")
        assertTrue(!published("Tablet"))
        tag("public-notice").assertExists()
        dismissMessage()
        convert()
        text("can then read these texts").assertExists()
        compose.onNodeWithText("Convert").performClick()
        compose.waitUntil(15_000) { published("Tablet") }

        // the user was on GitHub and made a mistake there
        text("is public, so everybody on the internet can read your tickets").assertDoesNotExist()
        gitHub.privateRepos -= FakeGitHub.TICKETS
        activity.moveToState(Lifecycle.State.CREATED)
        activity.moveToState(Lifecycle.State.RESUMED)
        waitFor("is public, so everybody on the internet can read your tickets")
        screenshot("22-public-tickets")
        gitHub.privateRepos += FakeGitHub.TICKETS
        button("Back").performClick()
        button("Back").performClick()
        button("Refresh").performClick()
        waitUntilGone(hasText("is public, so everybody on the internet can read your tickets", substring = true))
    }

    @Test
    fun accessIsCheckedMoreOftenThanChanges() {
        (context.applicationContext as TicketsApp).accessCheckInterval = 1_000
        KeyValueBl(context).setSecondsBetweenChecks(7200)
        createProject()
        // without an account, the app only looks again after a minute
        restart()
        waitForTag("project-app")
        tag("project-app").performClick()
        waitFor("To do (0)")
        button("Project settings").assertExists()
        val warning = "is public, so everybody on the internet can read your tickets"
        text(warning).assertDoesNotExist()
        // from here on nothing is loaded
        val loads = { gitHub.requests.toList().count { "git-upload-pack" in it } }
        val before = loads()
        gitHub.privateRepos -= FakeGitHub.TICKETS
        gitHub.access["alice" to FakeGitHub.SETTINGS] = FakeGitHub.Access.READ
        waitFor(warning)
        waitUntilGone(hasContentDescription("Project settings"))
        assertEquals(before, loads())
    }

    @Test
    fun regularUserOnlySeesWhatTheyCanDo() {
        gitHub.setUp()
        gitHub.access["alice" to FakeGitHub.SETTINGS] = FakeGitHub.Access.READ
        runBlocking {
            bob.createProject(NewItem(bob.newCreated()), "app", "App")
            val sprint = NewItem(bob.newCreated())
            ProjectTracker(bob.repository, "app").run { createSprint(sprint, mapOf("name" to "First sprint")); startSprint(sprint.id) }
        }
        tag("url").type(REPO)
        tag("token").type("token-alice")
        tag("connect").performScrollTo().performClick()
        waitForTag("project-app")
        button("New project").assertDoesNotExist()
        tag("project-app").performClick()
        waitFor("To do (0)")
        button("Project settings").assertDoesNotExist()
        compose.onNodeWithText("Backlog").performClick()
        waitFor("First sprint · Active")
        for (action in listOf("New sprint", "Edit", "Stop", "Complete")) compose.onNodeWithText(action).assertDoesNotExist()
        screenshot("20-regular-user")

        button("New ticket").performClick()
        tag("input-name").type("From a regular user")
        tag("save").performClick()
        waitForSaved("name", "From a regular user")
        button("Back").performClick()
        // moving tickets between sprints is allowed
        button("Move to").performClick()
        compose.onAllNodesWithText("First sprint").onLast().performClick()
        compose.waitUntil(15_000) { !saved("sprint").isNullOrEmpty() }
    }

    @Test
    fun userWhoIsNoAdminAnymoreKeepsTheirText() {
        createProject()
        button("Project settings").performClick()
        tag("input-name").retype("Better name")
        gitHub.access["alice" to FakeGitHub.SETTINGS] = FakeGitHub.Access.READ
        tag("save").performClick()
        waitFor("GitHub doesn't let you write to the settings repository")
        waitFor("Only admins can change this.")
        tag("input-name").assertTextContains("Better name")
        compose.onNodeWithText("New column").assertIsNotEnabled()
        assertEquals("App", file("projects/app/name")?.value)
        restart()
        waitFor("Only admins can change this.")
        tag("input-name").assertTextContains("Better name")

        // and an admin again
        gitHub.access.clear()
        restart()
        waitForTag("input-name")
        waitUntilGone(hasText("Only admins can change this."))
        tag("save").performClick()
        compose.waitUntil(15_000) { file("projects/app/name")?.value == "Better name" }
    }

    // The rest

    @Test
    fun valueChangedWithoutTheAppIsShownAndCanBeCorrected() {
        createFirstTicket()
        tag("comment").performScrollTo().type("Hello")
        tag("post").performScrollTo().performClick()
        compose.waitUntil(15_000) { gitHub.files.keys.any { "/comments/" in it } }
        val path = "${RepoPaths.ticket("app-1")}/name"
        val comment = gitHub.files.keys.single { "/comments/" in it }
        gitHub.push("bob", "By hand", mapOf(path to gitHub.files.getValue(path).replace("Login fails", "Broken"), comment to "Bye"))
        button("Refresh").performClick()
        waitFor("Name was changed without the app")
        waitFor("Now: Broken")
        waitFor("This comment was changed without the app")
        tag("damage-name").performScrollTo()
        screenshot("10-damaged")
        tag("input-name").performScrollTo().retype("Login fails")
        tag("save").performClick()
        compose.waitUntil(15_000) { file(path) == HashedFile("Login fails", true) }
        waitUntilGone(hasText("Name was changed without the app"))
        text("This comment was changed without the app").assertExists()
    }

    @Test
    fun tooLargeFileIsReportedAndCanBeReplaced() {
        createFirstTicket()
        tag("comment").performScrollTo().type("Hello")
        tag("post").performScrollTo().performClick()
        compose.waitUntil(15_000) { gitHub.files.keys.any { "/comments/" in it } }
        val huge = "x".repeat(HashedFile.MAX_BYTES + 1)
        val path = "${RepoPaths.ticket("app-1")}/description"
        gitHub.push("bob", "By hand", mapOf(path to huge, gitHub.files.keys.single { "/comments/" in it } to huge, "projects/app/video" to huge))
        button("Refresh").performClick()
        waitFor("Description is too large to be shown")
        waitFor("This comment is too large to be shown")
        text("This comment was deleted").assertDoesNotExist()
        tag("damage-description").performScrollTo()
        screenshot("23-too-large")
        // saving something else must not empty it
        tag("input-name").performScrollTo().retype("New name")
        tag("save").performClick()
        waitForSaved("name", "New name")
        assertEquals(huge, gitHub.files[path])
        tag("input-description").performScrollTo().type("Short")
        tag("save").performClick()
        waitForSaved("description", "Short")
        waitUntilGone(hasText("Description is too large to be shown"))
    }

    @Test
    fun ticketWithVeryManyLinesCanBeOpened() {
        openBoard()
        // more than Compose can show in one text field
        val lines = "Line\n".repeat(6_000)
        val folder = RepoPaths.ticket("app-1")
        val names = listOf("name", "description", "status", "assignee", "parent", "comments/2026-12-27T10-15-30.123Z_bob")
        gitHub.push("bob", "By hand", names.associate { "$folder/$it" to HashedFile.encode(lines) })
        button("Refresh").performClick()
        waitFor("Line")
        tag("card-app-1").performTouchInput { click(topCenter + Offset(0f, 60f)) }
        waitFor("Created by alice")
        tag("input-description").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun manyUnreadableTicketsDoNotFillTheScreen() {
        openBoard()
        fun push(numbers: IntRange) = gitHub.push("bob", "By hand", numbers.associate { "${RepoPaths.ticket("app-$it")}/name" to HashedFile.encode("No type") })
        push(2..6)
        button("Refresh").performClick()
        waitFor("(5 in total): app-2, app-3, app-4, app-5, app-6")
        text("app-6, …").assertDoesNotExist()
        push(7..400)
        button("Refresh").performClick()
        waitFor("(399 in total): app-2, app-3, app-4, app-5, app-6, …")
        tag("card-app-1").assertIsDisplayed()
        screenshot("24-unreadable")
    }

    @Test
    fun runningSaveCannotBeDiscarded() {
        createFirstTicket()
        val finish = CountDownLatch(1)
        gitHub.beforeMove = { finish.await(20, TimeUnit.SECONDS) }
        tag("input-name").performScrollTo().retype("Slow")
        tag("save").performClick()
        button("Back").performClick()
        waitFor("Still saving")
        text("Discard").assertDoesNotExist()
        finish.countDown()
        waitForSaved("name", "Slow")
    }

    @Test
    fun newlyInvitedUserCanBeAssigned() {
        createFirstTicket()
        choose("assignee", "bob")
        gitHub.users += "carol"
        choose("assignee", "carol")
        tag("save").performClick()
        waitForSaved("assignee", "carol")
    }

    @Test
    fun reachedLimitOfRequestsIsShown() {
        openBoard()
        gitHub.limit = mapOf("retry-after" to "3")
        button("Refresh").performClick()
        waitFor("limit of requests is reached")
        gitHub.limit = null
        Thread.sleep(3_100)
        bobEdits("name", "Changed")
        button("Refresh").performClick()
        waitFor("Changed")
        waitUntilGone(hasText("limit of requests is reached", substring = true))
    }

    @Test
    fun secondsBetweenChecksAreKept() {
        createProject()
        button("Back").performClick()
        button("Settings").performClick()
        tag("seconds").performScrollTo().retype("5")
        waitFor("at least 60")
        tag("seconds").retype("90")
        screenshot("14-settings")
        restart()
        button("Settings").performClick()
        tag("seconds").performScrollTo().assertTextContains("90")
    }

    private companion object {
        const val REPO = "https://github.com/alice/work"
    }
}
