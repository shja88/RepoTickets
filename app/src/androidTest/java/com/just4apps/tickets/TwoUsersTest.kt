package com.just4apps.tickets

import android.app.NotificationManager
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.testing.TestListenableWorkerBuilder
import com.just4apps.tickets.data.GitHubApi
import com.just4apps.tickets.data.RepoConnector
import com.just4apps.tickets.data.RepoStore
import com.just4apps.tickets.data.Tickets
import com.just4apps.tickets.model.EditSession
import com.just4apps.tickets.model.F
import com.just4apps.tickets.model.Paths
import com.just4apps.tickets.model.parseDoc
import com.just4apps.tickets.model.text
import com.just4apps.tickets.model.textValue
import com.just4apps.tickets.notify.CheckWorker
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS").close()
        context.getSharedPreferences("settings", 0).edit().clear().commit()
        url = gitHub.start()
        (context.applicationContext as TicketsApp).apiUrl = url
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
    private fun saved(key: String) = parseDoc(gitHub.files.getValue(Paths.ticket(key)))

    private fun screenshot(name: String) {
        compose.waitForIdle()
        val folder = File(context.getExternalFilesDir(null), "shots").apply { mkdirs() }
        File(folder, "$name.png").outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private fun asBob(action: suspend (RepoStore, Tickets) -> Unit) = runBlocking {
        val api = GitHubApi("token-bob", url)
        val store = RepoStore(api, RepoConnector.connect(api, REPO).repo)
        action(store, Tickets(store, "bob"))
    }

    private fun bobEdits(field: String, value: String) = asBob { store, tickets ->
        val doc = store.refresh().tickets.getValue("APP-1").doc
        tickets.save(Paths.ticket("APP-1"), EditSession.of(doc).edit(field, textValue(value)))
    }

    private fun check() = runBlocking { TestListenableWorkerBuilder<CheckWorker>(context.applicationContext).build().doWork() }

    /** Starts the drag and doesn't wait for its end */
    private fun dragToInProgress(millis: Int) {
        compose.waitForIdle()
        val card = tag("card-APP-1").fetchSemanticsNode().boundsInWindow.center
        val target = tag("column-in-progress").fetchSemanticsNode().boundsInWindow
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("input draganddrop ${card.x} ${card.y} ${target.left + 60} ${card.y} $millis").close()
    }

    private fun createFirstTicket() {
        tag("url").type(REPO)
        tag("token").type("token-alice")
        tag("connect").performScrollTo().performClick()
        waitFor("No projects yet")
        button("New project").performClick()
        tag("project-name").type("App")
        tag("project-key").type("APP")
        compose.onNodeWithText("Create").performClick()
        waitFor("Open tickets: 0")
        text("Open tickets: 0").performClick()
        waitFor("To Do (0)")
        button("New ticket").performClick()
        tag("input-title").type("Login fails")
        tag("save").performClick()
        waitFor("Reported by alice")
    }

    @Test
    fun conflictingEditIsNotSavedUntilTheFieldIsRefreshed() {
        createFirstTicket()
        assertEquals(setOf("alice/work"), gitHub.privateRepos)

        tag("input-title").performScrollTo().retype("Login fails on tablets")
        tag("input-description").performScrollTo().type("Steps to reproduce")
        text("Not saved yet: Description, Title").assertIsDisplayed()
        screenshot("1-unsaved")
        bobEdits(F.TITLE, "Login fails on phones")
        tag("save").performClick()

        waitFor("Refresh first: Title")
        text("Nothing was saved").assertIsDisplayed()
        text("Not saved yet: Description, Title").assertIsDisplayed()
        tag("save").assertIsNotEnabled()
        assertEquals("", saved("APP-1").text(F.DESCRIPTION))
        assertEquals("Login fails on phones", saved("APP-1").text(F.TITLE))
        tag("field-title").performScrollTo()
        screenshot("2-conflict")

        tag("refresh-title").performClick()
        text("What you had entered").assertIsDisplayed()
        screenshot("3-refreshed")
        tag("input-title").retype("Login fails on phones and tablets")
        tag("save").assertIsEnabled().performClick()
        compose.waitUntil(15_000) { saved("APP-1").text(F.DESCRIPTION) == "Steps to reproduce" }
        assertEquals("Login fails on phones and tablets", saved("APP-1").text(F.TITLE))
    }

    @Test
    fun conflictingMoveOnTheBoardIsMarkedOnTheCard() {
        createFirstTicket()
        button("Back").performClick()
        waitForTag("card-APP-1")
        bobEdits(F.STATUS, "done")
        button("Move to").performClick()
        compose.onNodeWithText("In Progress").performClick()
        waitFor("Somebody else changed Status to: Done")
        assertEquals("done", saved("APP-1").text(F.STATUS))
        screenshot("4-board-conflict")
        text("Refresh this field").performClick()
        waitFor("To Do (0)")
        waitFor("In Progress (0)")
    }

    @Test
    fun draggingACardToAnotherColumnSavesItsStatus() {
        createFirstTicket()
        button("Back").performClick()
        waitForTag("card-APP-1")
        dragToInProgress(millis = 1_500)
        compose.waitUntil(15_000) { saved("APP-1").text(F.STATUS) == "in-progress" }
        waitFor("In Progress (1)")
        screenshot("5-board-dragged")
    }

    @Test
    fun backgroundCheckNotifiesAboutChangesByOthersOnce() {
        createFirstTicket()
        button("Back").performClick()
        waitForTag("card-APP-1")
        val manager = context.getSystemService(NotificationManager::class.java)
        fun shown() = manager.activeNotifications.map { it.notification.extras.getString("android.text") }
        manager.cancelAll()
        check()
        assertEquals(emptyList<String>(), shown())
        bobEdits(F.PRIORITY, "high")
        check()
        compose.waitUntil(5_000) { shown() == listOf("Changed by bob") }
        manager.cancelAll()
        compose.waitUntil(5_000) { shown().isEmpty() }
        check()
        assertEquals(emptyList<String>(), shown())

        // a change that was on screen isn't news anymore
        tag("card-APP-1").performClick()
        waitFor("Reported by alice")
        bobEdits(F.TITLE, "Seen by Alice")
        button("Refresh").performClick()
        waitFor("Seen by Alice")
        check()
        Thread.sleep(1_000)
        assertEquals(emptyList<String>(), shown())
    }

    @Test
    fun expiredTokenIsReportedAndNothingIsMissedAfterReplacingIt() {
        createFirstTicket()
        button("Back").performClick()
        waitForTag("card-APP-1")
        val manager = context.getSystemService(NotificationManager::class.java)
        fun shown() = manager.activeNotifications.map { it.notification.extras.getString("android.text").orEmpty() }
        manager.cancelAll()
        check()
        gitHub.users -= "alice"
        check()
        compose.waitUntil(5_000) { shown().size == 1 && "token" in shown().single() }
        manager.cancelAll()
        compose.waitUntil(5_000) { shown().isEmpty() }
        check()
        Thread.sleep(1_000)
        assertEquals(emptyList<String>(), shown())

        bobEdits(F.PRIORITY, "high")
        gitHub.users += "alice"
        val settings = (context.applicationContext as TicketsApp).settings
        val seen = settings.notifiedCommit
        settings.saveAccount(settings.account()!!)
        assertEquals(seen, settings.notifiedCommit)
        check()
        compose.waitUntil(5_000) { shown() == listOf("Changed by bob") }
    }

    @Test
    fun changeThatArrivesDuringADragIsNotOverwritten() {
        createFirstTicket()
        button("Back").performClick()
        waitForTag("card-APP-1")
        dragToInProgress(millis = 8_000)
        // unlike sleeping, this lets the app notice the long press
        val start = System.nanoTime()
        compose.waitUntil(5_000) { System.nanoTime() - start > 1_500_000_000 }
        bobEdits(F.STATUS, "done")
        button("Refresh").performClick()
        // the app knows Bob's change before the card is dropped
        waitFor("To Do (0)")
        text("Somebody else changed").assertDoesNotExist()
        waitFor("Somebody else changed Status to: Done")
        assertEquals("done", saved("APP-1").text(F.STATUS))
    }

    @Test
    fun tappingACardOpensTheTicket() {
        createFirstTicket()
        button("Back").performClick()
        waitForTag("card-APP-1")
        tag("card-APP-1").performClick()
        waitFor("Reported by alice")
    }

    @Test
    fun conflictInAFieldThatDoesNotFitTheTypeCanBeResolved() {
        createFirstTicket()
        asBob { _, tickets ->
            for (title in listOf("Big", "Huge")) {
                tickets.createTicket("APP", EditSession.of(Tickets.newTicket("todo", "epic", null)).edit(F.TITLE, textValue(title)))
            }
        }
        bobEdits(F.PARENT, "APP-2")
        button("Refresh").performClick()
        waitFor("APP-2 Big")
        tag("input-type").performScrollTo().performClick()
        compose.onNodeWithText("Epic").performClick()
        tag("input-parent").performScrollTo().performClick()
        tag("search").type("non")
        compose.onAllNodesWithText("None").onLast().performClick()
        bobEdits(F.PARENT, "APP-3")
        tag("save").performClick()
        waitFor("Refresh first: Parent")
        tag("refresh-parent").performScrollTo().performClick()
        tag("input-parent").performScrollTo().performClick()
        tag("search").type("non")
        compose.onAllNodesWithText("None").onLast().performClick()
        tag("save").performClick()
        compose.waitUntil(15_000) { saved("APP-1").text(F.TYPE) == "epic" }
        assertEquals("", saved("APP-1").text(F.PARENT))
    }

    @Test
    fun editedCommentSurvivesRecreatingTheActivity() {
        createFirstTicket()
        tag("comment").performScrollTo().type("Hello")
        // the message at the bottom covers the button for a few seconds
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("Created APP-1")).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("Post").performScrollTo().performClick()
        waitFor("Edit")
        compose.onNodeWithText("Edit").performScrollTo().performClick()
        tag("input-body").retype("Hello everybody")
        activity.recreate()
        waitForTag("input-body")
        tag("input-body").assertTextContains("Hello everybody")
        compose.onAllNodesWithText("Save").onLast().performClick()
        compose.waitUntil(15_000) { gitHub.files.any { "Hello everybody" in it.value } }
    }

    @Test
    fun runningSaveCannotBeDiscarded() {
        createFirstTicket()
        val finish = CountDownLatch(1)
        gitHub.beforeMove = { finish.await(20, TimeUnit.SECONDS) }
        tag("input-title").performScrollTo().retype("Slow")
        tag("save").performClick()
        button("Back").performClick()
        waitFor("Still saving")
        text("Discard").assertDoesNotExist()
        finish.countDown()
        compose.waitUntil(15_000) { saved("APP-1").text(F.TITLE) == "Slow" }
    }

    @Test
    fun newlyInvitedUserCanBeAssigned() {
        createFirstTicket()
        tag("input-assignee").performScrollTo().performClick()
        waitFor("bob")
        compose.onNodeWithText("bob").performClick()
        gitHub.users += "carol"
        tag("input-assignee").performScrollTo().performClick()
        waitFor("carol")
        compose.onNodeWithText("carol").performClick()
        tag("save").performClick()
        compose.waitUntil(15_000) { saved("APP-1").text(F.ASSIGNEE) == "carol" }
    }

    private companion object {
        const val REPO = "https://github.com/alice/work"
    }
}
