package com.just4apps.tickets.repo

import com.just4apps.tickets.data.GitObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

/** What Git itself does with the files of two users. Needs Git to be installed. */
class GitMergeTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private lateinit var folder: File
    private val description = (1..9).joinToString("\n") { "Line $it" }
    private val ticket = RepoPaths.ticket("app-1")

    @Before
    fun createRepository() {
        folder = temporary.newFolder("work")
        assertEquals(0, git("init", "-q", "-b", "main"))
        File(folder, RepoPaths.GIT_ATTRIBUTES).writeText(RepoPaths.GIT_ATTRIBUTES_CONTENT)
        commit(Project.newFiles("app", "App", Created("random", "", "alice")) + mapOf("$ticket/name" to "Login", "$ticket/description" to description))
    }

    /** Runs Git without the settings of this computer, and returns its exit code */
    private fun git(vararg arguments: String): Int {
        val process = ProcessBuilder("git", "-c", "user.name=test", "-c", "user.email=test@example.invalid", *arguments)
            .directory(folder).redirectErrorStream(true).redirectOutput(File(temporary.root, "output.txt"))
        process.environment() += mapOf("GIT_CONFIG_GLOBAL" to File(temporary.root, "none").path, "GIT_CONFIG_NOSYSTEM" to "1")
        val running = process.start()
        assertTrue("Git takes too long", running.waitFor(30, TimeUnit.SECONDS))
        return running.exitValue()
    }

    private fun commit(values: Map<String, String>) {
        for ((path, value) in values) File(folder, path).apply { parentFile!!.mkdirs() }.writeText(HashedFile.encode(value))
        assertEquals(0, git("add", "-A"))
        assertEquals(0, git("commit", "-q", "-m", "Change"))
    }

    /** Two users change the same version. Returns whether Git combines the changes without a conflict. */
    private fun combines(alice: Map<String, String>, bob: Map<String, String>): Boolean {
        assertEquals(0, git("switch", "-q", "-c", "alice"))
        commit(alice)
        assertEquals(0, git("switch", "-q", "-c", "bob", "main"))
        commit(bob)
        val exitCode = git("merge", "-q", "--no-edit", "alice")
        // 1 is a conflict, and other errors have higher codes
        assertTrue("Git failed: ${File(temporary.root, "output.txt").readText()}", exitCode in 0..1)
        return exitCode == 0
    }

    private fun value(path: String) = HashedFile.decode(File(folder, path).readText())

    @Test
    fun differentFieldsAreCombined() {
        assertTrue(combines(mapOf("$ticket/name" to "Alice's"), mapOf("$ticket/description" to "Bob's")))
        assertEquals(HashedFile("Alice's", true), value("$ticket/name"))
        assertEquals(HashedFile("Bob's", true), value("$ticket/description"))
    }

    @Test
    fun sameFieldConflicts() = assertEquals(false, combines(mapOf("$ticket/name" to "Alice's"), mapOf("$ticket/name" to "Bob's")))

    @Test
    fun differentLinesOfOneFieldConflict() = assertEquals(
        false,
        combines(mapOf("$ticket/description" to description.replace("Line 1", "Alice's")), mapOf("$ticket/description" to description.replace("Line 9", "Bob's"))),
    )

    @Test
    fun sameChangeIsNoConflict() {
        assertTrue(combines(mapOf("$ticket/name" to "Same", "$ticket/status" to "done"), mapOf("$ticket/name" to "Same", "$ticket/assignee" to "bob")))
        assertEquals(HashedFile("Same", true), value("$ticket/name"))
    }

    @Test
    fun newTicketsWithTheSameNumberConflict() {
        fun new(user: String) = mapOf("name" to "Crash", "type" to "bug", "created" to Created("random of $user", "", user).toValue())
            .mapKeys { "${RepoPaths.ticket("app-2")}/${it.key}" }
        assertEquals(false, combines(new("alice"), new("bob")))
    }

    @Test
    fun startingDifferentSprintsConflicts() =
        assertEquals(false, combines(mapOf("projects/app/active-sprint" to "s1"), mapOf("projects/app/active-sprint" to "s2")))

    @Test
    fun commentsMadeAtTheSameTimeAreCombined() {
        fun comment(user: String) = mapOf("$ticket/comments/2026-12-27T10-15-30.123Z_$user" to "edited:\nHello")
        assertTrue(combines(comment("alice"), comment("bob")))
        assertEquals(2, File(folder, "$ticket/comments").list()!!.size)
    }

    @Test
    fun editsOfTheSameCommentConflict() {
        val path = "$ticket/comments/2026-12-27T10-15-30.123Z_alice"
        commit(mapOf(path to "edited:\nHello"))
        assertEquals(false, combines(mapOf(path to "edited: 2026-12-27T11:00:00Z\nHello"), mapOf(path to "edited:\nHello\nyou")))
    }

    @Test
    fun sameNewOptionIsCombined() {
        val option = mapOf("${RepoPaths.option("app", "f1", "High")}/text" to "High")
        assertTrue(combines(option + ("$ticket/fields/f1" to "High"), option))
        assertEquals(1, File(folder, "${RepoPaths.field("app", "f1")}/options").list()!!.size)
    }

    /** The app works out the IDs of files and folders itself, and they must be the same as Git's */
    @Test
    fun idsAreTheSameAsInGit() {
        val values = listOf("a-b", "a.b", "a/b", "a/c/d", "a0", "B", "\u00e9", "z/\uD83D\uDDBC", "z/\uFF5E").associateWith { "In $it" }
        commit(values)
        assertEquals(0, git("rev-parse", "HEAD^{tree}"))
        val expected = File(temporary.root, "output.txt").readText().trim()
        val texts = folder.walkTopDown().onEnter { it.name != ".git" }.filter { it.isFile }
            .associate { it.relativeTo(folder).invariantSeparatorsPath to GitObject.blobSha(it.readBytes()) }
        assertTrue(texts.size > values.size)
        assertEquals(expected, GitTree.EMPTY.with(texts).sha)
        // changed step by step
        assertEquals(expected, texts.entries.fold(GitTree.EMPTY) { tree, (path, sha) -> tree.with(mapOf(path to sha)) }.sha)
    }
}
