package com.just4apps.tickets.repo

import com.just4apps.tickets.FakeGitHub
import com.just4apps.tickets.FakeGitHub.Access
import com.just4apps.tickets.R
import com.just4apps.tickets.data.ApiException
import com.just4apps.tickets.data.GitClient
import com.just4apps.tickets.data.GitHubApi
import com.just4apps.tickets.data.RepoConnector
import com.just4apps.tickets.model.UserError
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectorTest {
    private val gitHub = FakeGitHub()
    private val url = gitHub.start()

    @After
    fun close() = gitHub.stop()

    private fun connector(user: String = "alice") = Connector(GitHubApi("token-$user", url), GitClient("token-$user", url))
    private suspend fun find(user: String = "alice", address: String = ADDRESS) = connector(user).find(address)
    private suspend fun needsSetup(user: String = "alice", address: String = ADDRESS) = find(user, address) as NeedsSetup
    private suspend fun create(user: String = "alice", name: String = "work-tickets", isPublic: Boolean = false) =
        connector(user).create(needsSetup(user), name, isPublic)

    private fun message(action: suspend () -> Unit) = assertThrows(UserError::class.java) { runBlocking { action() } }.text.id

    private fun assertSetUp() {
        assertEquals(gitHub.contentOf(RepoKind.SETTINGS), gitHub.settings.files)
        assertEquals(gitHub.contentOf(RepoKind.TICKETS), gitHub.tickets.files)
    }

    @Test
    fun missingRepositoriesAreCreatedAndUsable() = runBlocking<Unit> {
        val setup = needsSetup()
        assertEquals(Triple("work-tickets", false, null), Triple(setup.suggestedTicketsName, setup.isOrganization, setup.existing))
        assertEquals("nothing is created before the user decided", emptySet<String>(), gitHub.repos)

        val connection = create()
        assertEquals(setOf(FakeGitHub.SETTINGS, FakeGitHub.TICKETS), gitHub.privateRepos)
        assertSetUp()
        assertEquals(emptyList<Project>(), Repository(GitClient("token-alice", url), connection.settings, connection.tickets, connection.user).refresh().projects)

        val heads = gitHub.settings.head to gitHub.tickets.head
        val found = find("bob") as Connection
        assertEquals(FakeGitHub.SETTINGS to FakeGitHub.TICKETS, found.settings.fullName to found.tickets.fullName)
        assertEquals("nothing is written the second time", heads, gitHub.settings.head to gitHub.tickets.head)
    }

    @Test
    fun onlyTheSettingsCanBePublic() = runBlocking<Unit> {
        val connection = create(isPublic = true)
        assertEquals(setOf(FakeGitHub.TICKETS), gitHub.privateRepos)
        assertEquals(true to false, connection.settings.isPublic to connection.tickets.isPublic)
    }

    @Test
    fun refusedPublicRepositoryIsNeverCreatedAsAPrivateOne() = runBlocking<Unit> {
        gitHub.refusesPublicRepos = true
        assertEquals(R.string.error_repo_create_public, message { create(isPublic = true) })
        assertEquals(emptySet<String>(), gitHub.repos)
        // the user can still decide for a private one
        create()
        assertSetUp()
    }

    @Test
    fun regularUserCanConnect() = runBlocking<Unit> {
        gitHub.setUp()
        gitHub.access["bob" to FakeGitHub.SETTINGS] = Access.READ
        assertFalse((find("bob") as Connection).settings.canWrite)
        assertTrue((find("alice") as Connection).settings.canWrite)
        for (access in listOf(Access.READ, Access.NONE)) {
            gitHub.access["bob" to FakeGitHub.TICKETS] = access
            assertEquals(R.string.error_tickets_no_access, message { find("bob") })
        }
        assertEquals(R.string.error_is_tickets_repo, message { find(address = "github.com/${FakeGitHub.TICKETS}") })
    }

    @Test
    fun twoAdminsCanSetItUpAtTheSameTime() = runBlocking<Unit> {
        gitHub.repos += listOf(FakeGitHub.SETTINGS, FakeGitHub.TICKETS, "alice/other")
        gitHub.privateRepos += gitHub.repos
        gitHub.organizations += "alice"
        gitHub.beforeMove = { runBlocking { create("bob") } }
        create()
        assertSetUp()

        // with another tickets repository, the first one to finish counts for both
        gitHub.settings.head = null
        gitHub.tickets.head = null
        val setup = needsSetup()
        create("bob")
        assertEquals(FakeGitHub.TICKETS, connector().create(setup, "other", false).tickets.fullName)
        assertSetUp()
    }

    @Test
    fun interruptedSetupGoesOn() = runBlocking<Unit> {
        // the tickets repository is ready, and the settings repository is still missing
        gitHub.repos += FakeGitHub.TICKETS
        gitHub.privateRepos += FakeGitHub.TICKETS
        gitHub.tickets.push("alice", "Set up", gitHub.contentOf(RepoKind.TICKETS))
        create()
        assertSetUp()
        // the settings repository exists, but is empty, and the tickets repository is missing
        gitHub.settings.head = null
        gitHub.tickets.head = null
        gitHub.repos -= FakeGitHub.TICKETS
        create()
        assertSetUp()
        // both exist
        gitHub.settings.head = null
        assertEquals(FakeGitHub.SETTINGS, needsSetup().existing?.fullName)
        create()
        assertSetUp()
    }

    @Test
    fun gitHubMayNeedAMomentToShowWhatIsNew() = runBlocking<Unit> {
        gitHub.lateAnswers = 2
        assertEquals(FakeGitHub.TICKETS, create().tickets.fullName)
        assertSetUp()
    }

    @Test
    fun apiMayNotKnowTheNewCommitsYet() = runBlocking<Unit> {
        gitHub.lateApiAnswers = 1
        assertEquals(FakeGitHub.TICKETS, create().tickets.fullName)
        assertSetUp()
        assertNull("the API was asked too early", gitHub.settings.unknown)
        assertNull(gitHub.tickets.unknown)
    }

    @Test
    fun waitingForTheApiEnds() = runBlocking<Unit> {
        gitHub.lateApiAnswers = 100
        val setup = needsSetup()
        val failure = runCatching { connector().create(setup, "work-tickets", false) }.exceptionOrNull()
        assertEquals(404, (failure as ApiException).code)
        // everything is set up, so trying again only has to find it
        gitHub.settings.unknown = null
        gitHub.tickets.unknown = null
        assertEquals(FakeGitHub.TICKETS, connector().create(setup, "work-tickets", false).tickets.fullName)
        assertSetUp()
    }

    @Test
    fun nothingIsCreatedWithoutAccessToTheSettings() = runBlocking<Unit> {
        gitHub.organizations += "acme"
        gitHub.hiddenRepos += "acme/work"
        val setup = needsSetup(address = "github.com/acme/work")
        assertEquals(R.string.error_repo_no_access, message { connector().create(setup, "work-tickets", false) })
        assertEquals(emptySet<String>(), gitHub.repos)
    }

    @Test
    fun setupFinishedBySomebodyElseIsUsed() = runBlocking<Unit> {
        val setup = needsSetup()
        gitHub.setUp()
        assertEquals(FakeGitHub.TICKETS, connector().create(setup, "other", false).tickets.fullName)
        assertEquals(setOf(FakeGitHub.SETTINGS, FakeGitHub.TICKETS), gitHub.repos)
    }

    @Test
    fun publicTicketsAreRefused() = runBlocking<Unit> {
        gitHub.setUp()
        gitHub.privateRepos -= FakeGitHub.TICKETS
        assertEquals(R.string.error_tickets_are_public, message { find() })
        gitHub.privateRepos += FakeGitHub.TICKETS
        gitHub.privateRepos -= FakeGitHub.SETTINGS
        assertTrue((find() as Connection).settings.isPublic)
    }

    @Test
    fun repositoryCreatedInBetweenMustBeAsTheUserWanted() = runBlocking<Unit> {
        val setup = needsSetup()
        gitHub.repos += FakeGitHub.SETTINGS
        assertEquals(R.string.error_settings_public, message { connector().create(setup, "work-tickets", false) })
        gitHub.privateRepos += FakeGitHub.SETTINGS
        assertEquals(R.string.error_settings_private, message { connector().create(setup, "work-tickets", true) })
        assertNull(gitHub.settings.head)
    }

    @Test
    fun visibilityThatChangedSinceTheUserDecidedIsNoticed() = runBlocking<Unit> {
        gitHub.repos += FakeGitHub.SETTINGS
        gitHub.privateRepos += FakeGitHub.SETTINGS
        val private = needsSetup()
        gitHub.privateRepos -= FakeGitHub.SETTINGS
        assertEquals(R.string.error_settings_changed, message { connector().create(private, "work-tickets", false) })
        val public = needsSetup()
        gitHub.privateRepos += FakeGitHub.SETTINGS
        assertEquals(R.string.error_settings_changed, message { connector().create(public, "work-tickets", true) })
        assertNull(gitHub.settings.head)
        assertEquals("the tickets repository isn't created either", setOf(FakeGitHub.SETTINGS), gitHub.repos)
        create()
        assertSetUp()
    }

    @Test
    fun oldNameOfTheSettingsIsNoTicketsRepository() = runBlocking<Unit> {
        gitHub.repos += FakeGitHub.SETTINGS
        gitHub.privateRepos += FakeGitHub.SETTINGS
        gitHub.renamedRepos[FakeGitHub.TICKETS] = FakeGitHub.SETTINGS
        assertEquals(R.string.error_old_name, message { create() })
        assertNull(gitHub.settings.head)
        create(name = "other")
        assertEquals("https://github.com/alice/other\n", gitHub.settings.files[RepoPaths.TICKETS_REPOSITORY])
    }

    @Test
    fun ticketsRepositoryBelongsToOneSettingsRepository() = runBlocking<Unit> {
        create()
        val other = needsSetup(address = "github.com/alice/other")
        assertEquals(R.string.error_tickets_other_settings, message { connector().create(other, "work-tickets", false) })
        assertNull(gitHub.stored("alice/other").head)
        assertSetUp()

        // both are set up at the same moment
        gitHub.settings.head = null
        gitHub.tickets.head = null
        val setup = needsSetup()
        gitHub.beforeMove = { gitHub.tickets.push("bob", "Set up", mapOf(RepoPaths.MARKER to RepoPaths.marker(RepoKind.TICKETS, "alice/other"))) }
        assertEquals(R.string.error_tickets_other_settings, message { connector().create(setup, "work-tickets", false) })
        assertNull(gitHub.settings.head)

        // it isn't known whose it is
        gitHub.tickets.head = null
        gitHub.tickets.push("bob", "Set up", mapOf(RepoPaths.MARKER to RepoPaths.marker(RepoKind.TICKETS)))
        assertEquals(R.string.error_tickets_other_settings, message { create() })
    }

    @Test
    fun unsuitableTicketsRepositoriesAreRefused() = runBlocking<Unit> {
        for (name in listOf("", "a b", "..", "x.git")) assertEquals(name, R.string.error_repo_name, message { create(name = name) })
        assertEquals(R.string.error_same_name, message { create(name = "Work") })
        gitHub.repos += FakeGitHub.TICKETS
        assertEquals("everybody could read the tickets", R.string.error_tickets_public, message { create() })
        gitHub.privateRepos += FakeGitHub.TICKETS
        gitHub.tickets.push("alice", "Start", gitHub.contentOf(RepoKind.TICKETS) + ("${RepoPaths.ticket("app-1")}/type" to HashedFile.encode("task")))
        assertEquals(R.string.error_tickets_used, message { create() })
        gitHub.tickets.head = null
        gitHub.tickets.push("alice", "Start", mapOf("README.md" to "Hi"))
        assertEquals(R.string.error_repo_not_ours, message { create() })
        assertNull("the settings repository stays empty", gitHub.settings.head)
        // so the user can go on with another name
        create(name = "other")
        assertEquals("https://github.com/alice/other\n", gitHub.settings.files[RepoPaths.TICKETS_REPOSITORY])
    }

    @Test
    fun otherRepositoriesAreLeftAlone() {
        gitHub.repos += FakeGitHub.SETTINGS
        for ((files, message) in listOf(
            mapOf("README.md" to "Hi") to R.string.error_repo_not_ours,
            mapOf(RepoPaths.GIT_ATTRIBUTES to "*.png binary\n") to R.string.error_repo_not_ours,
            mapOf(RepoPaths.MARKER to "Mine") to R.string.error_repo_not_ours,
            // the formats of the first version of this app, and with one repository
            mapOf("repo-tickets.json" to "{}") to R.string.error_repo_not_ours,
            mapOf(RepoPaths.MARKER to "Created by the Repo Tickets app\nformat: 1\n") to R.string.error_repo_older,
            mapOf(RepoPaths.MARKER to "format: 3\n") to R.string.error_repo_newer,
            mapOf(RepoPaths.MARKER to RepoPaths.marker(RepoKind.SETTINGS)) to R.string.error_repo_not_ours,
        )) {
            gitHub.settings.head = null
            gitHub.settings.push("alice", "Start", files)
            assertEquals("$files", message, message { find() })
            assertEquals(files, gitHub.settings.files)
        }
    }

    @Test
    fun repositoryOfSomebodyElseIsNotCreated() = runBlocking<Unit> {
        assertEquals(R.string.error_repo_other_user, message { find(address = "github.com/bob/missing") })
        assertEquals(R.string.error_owner_missing, message { find(address = "github.com/nobody/missing") })
        assertEquals(R.string.error_url, message { find(address = "https://gitlab.com/a/b") })
        gitHub.hiddenRepos += FakeGitHub.TICKETS
        assertEquals(R.string.error_repo_no_access, message { create() })
        // an empty one can only be set up by its owner
        gitHub.repos += FakeGitHub.SETTINGS
        assertEquals(R.string.error_repo_empty, message { find("bob") })
    }

    @Test
    fun organizationCanOwnTheRepositories() = runBlocking<Unit> {
        gitHub.organizations += "acme"
        val setup = needsSetup(address = "github.com/acme/work")
        assertTrue(setup.isOrganization)
        connector().create(setup, "work-tickets", false)
        assertEquals(setOf("acme/work", "acme/work-tickets"), gitHub.privateRepos)
        assertEquals("https://github.com/acme/work-tickets\n", gitHub.stored("acme/work").files[RepoPaths.TICKETS_REPOSITORY])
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
    fun wrongTokenIsReported() {
        assertEquals(401, assertThrows(ApiException::class.java) { runBlocking { find("mallory") } }.code)
    }

    private companion object {
        const val ADDRESS = "https://github.com/${FakeGitHub.SETTINGS}"
    }
}
