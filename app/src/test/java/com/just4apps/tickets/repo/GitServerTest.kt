package com.just4apps.tickets.repo

import com.just4apps.tickets.data.ApiException
import com.just4apps.tickets.data.Author
import com.just4apps.tickets.data.GitClient
import com.just4apps.tickets.data.GitObject
import com.just4apps.tickets.data.Repo
import com.just4apps.tickets.ui.AppViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Headers.Companion.headersOf
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** The app's own Git client with the server program of the real Git. Needs Git to be installed. */
class GitServerTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val server = MockWebServer()
    private val settings = Repo("alice", "work", "main", canWrite = true, archived = false)

    /** The one with the tickets, which is what most tests are about */
    private val repo = Repo("alice", "work-tickets", "main", canWrite = true, archived = false)
    private val alice = Author("alice", 1)
    private val app1 = RepoPaths.ticket("app-1")
    private lateinit var stored: File
    private lateinit var work: File
    private lateinit var client: GitClient
    private lateinit var tracker: Tracker

    /** Changes what Git answers, by the path of the request and its body */
    private var change: ((String, String, ByteArray) -> ByteArray)? = null

    @Before
    fun start() = runBlocking<Unit> {
        fun bare(name: String) = File(temporary.root, "alice/$name.git").apply {
            mkdirs()
            git(this, "init", "-q", "--bare", "-b", "main")
            git(this, "config", "http.receivepack", "true")
            git(this, "config", "uploadpack.allowFilter", "true")
            // as strict as Git can be
            git(this, "config", "receive.fsckObjects", "true")
            git(this, "config", "receive.unpackLimit", "1")
        }
        bare(settings.name)
        stored = bare(repo.name)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = serve(request)
        }
        server.start()
        client = GitClient("token", server.url("/").toString())
        tracker = Tracker(repository(), "alice")

        for ((repo, kind) in listOf(settings to RepoKind.SETTINGS, repo to RepoKind.TICKETS)) {
            // the first commit of an empty repository
            assertEquals(null, client.head(repo))
            val files = mapOf(RepoPaths.MARKER to RepoPaths.marker(kind), RepoPaths.GIT_ATTRIBUTES to RepoPaths.GIT_ATTRIBUTES_CONTENT).mapValues { GitObject.blob(it.value) }
            val tree = GitTree.EMPTY.with(files.mapValues { it.value.sha })
            client.push(repo, null, GitObject.commit(tree.sha, null, alice, 1_700_000_000, "Set up"), tree.changedSince(null) + files.values)
        }
        tracker.createProject(NewItem(tracker.newCreated()), "app", "App")
        tracker.createTicket(NewTicket("app", TicketType.TASK, tracker.newCreated()), mapOf("name" to "Fïrst ✓"))

        work = File(temporary.root, "copy")
        git(temporary.root, "clone", "-q", stored.path, work.path)
    }

    private fun repository() = Repository(client, settings, repo, alice)

    @After
    fun stop() = server.close()

    private fun run(folder: File, input: ByteArray, environment: Map<String, String>, vararg command: String): ByteArray {
        val output = File.createTempFile("output", null, temporary.root)
        val source = File.createTempFile("input", null, temporary.root).apply { writeBytes(input) }
        val errors = File.createTempFile("error", null, temporary.root)
        val process = ProcessBuilder(*command).directory(folder).redirectInput(source).redirectOutput(output)
            .redirectError(errors)
        process.environment() += mapOf("GIT_CONFIG_GLOBAL" to File(temporary.root, "none").path, "GIT_CONFIG_NOSYSTEM" to "1") + environment
        val running = process.start()
        assertTrue("Git takes too long", running.waitFor(30, TimeUnit.SECONDS))
        assertEquals("${command.toList()}: ${errors.readText()}", 0, running.exitValue())
        return output.readBytes()
    }

    private fun git(folder: File, vararg arguments: String) =
        String(run(folder, ByteArray(0), emptyMap(), "git", "-c", "user.name=bob", "-c", "user.email=bob@example.invalid", *arguments)).trim()

    /** Passes a request to Git, which answers with headers and a body */
    private fun serve(request: RecordedRequest): MockResponse {
        val body = request.body!!.toByteArray()
        val answer = run(
            temporary.root, body,
            mapOf(
                "GIT_PROJECT_ROOT" to temporary.root.path, "GIT_HTTP_EXPORT_ALL" to "1", "PATH_INFO" to request.url.encodedPath, "QUERY_STRING" to "",
                "REQUEST_METHOD" to request.method, "REMOTE_USER" to "alice", "CONTENT_TYPE" to request.headers["Content-Type"]!!,
                "CONTENT_LENGTH" to "${body.size}", "GIT_PROTOCOL" to request.headers["Git-Protocol"].orEmpty(),
            ),
            "git", "http-backend",
        )
        val text = String(answer, Charsets.ISO_8859_1)
        change?.let { change ->
            val content = change(request.url.encodedPath, String(body, Charsets.ISO_8859_1), text.substringAfter("\r\n\r\n").toByteArray(Charsets.ISO_8859_1))
            return MockResponse.Builder().body(Buffer().write(content)).build()
        }
        val code = Regex("Status: (\\d+)").find(text.substringBefore("\r\n\r\n"))?.groupValues?.get(1)?.toInt() ?: 200
        val start = text.indexOf("\r\n\r\n") + 4
        return MockResponse.Builder().code(code).headers(headersOf()).body(Buffer().write(answer, start, answer.size - start)).build()
    }

    private fun write(vararg files: Pair<String, String>) {
        for ((path, text) in files) File(work, path).apply { parentFile!!.mkdirs() }.writeText(text)
        git(work, "add", "-A")
        git(work, "commit", "-q", "-m", "By hand")
    }

    private fun writeSecond(name: String) =
        write("${RepoPaths.ticket("app-2")}/type" to HashedFile.encode("task"), "${RepoPaths.ticket("app-2")}/name" to HashedFile.encode(name))

    private fun push() = git(work, "push", "-q", "origin", "main")
    private suspend fun load() = tracker.repository.refresh()
    private suspend fun save(value: String) =
        load().let { tracker.saveTicket("app-1", mapOf("name" to value), mapOf("name" to it.blob("$app1/name"))) }

    @Test
    fun savedCommitsAreRight() = runBlocking<Unit> {
        save("Second")
        git(work, "pull", "-q")
        assertEquals(HashedFile("Second", true), HashedFile.decode(File(work, "$app1/name").readText()))
        assertEquals("app-1: Change name|alice|1+alice@users.noreply.github.com", git(work, "log", "-1", "--format=%s|%an|%ae"))
        assertEquals(tracker.repository.version.value!!.tickets.tree.sha, git(work, "rev-parse", "HEAD^{tree}"))
        assertEquals("3", git(work, "rev-list", "--count", "HEAD"))
        git(stored, "fsck", "--full", "--strict")
    }

    @Test
    fun otherFilesStayAsTheyAre() = runBlocking<Unit> {
        write("docs/ä.md" to "Guide", "a-b" to "1", "a.txt" to "2", "a/c" to "3", "projects/app/tickets/app-1.txt" to "4")
        git(work, "update-index", "--chmod=+x", "a.txt")
        git(work, "commit", "-q", "-m", "Mode")
        push()
        save("Second")
        git(work, "pull", "-q")
        assertEquals("$app1/name", git(work, "diff", "--name-only", "HEAD~1", "HEAD"))
        git(stored, "fsck", "--full", "--strict")
    }

    @Test
    fun loadsWhatGitCompressed() = runBlocking<Unit> {
        // similar files, so that Git sends only the differences between them
        val lines = (1..300).joinToString("\n") { "Line $it ${it * 7919}" }
        write(*(2..30).flatMap { listOf("${RepoPaths.ticket("app-$it")}/type" to HashedFile.encode("bug"), "${RepoPaths.ticket("app-$it")}/description" to HashedFile.encode("$lines $it")) }.toTypedArray())
        push()
        git(stored, "repack", "-adfq", "--depth=50", "--window=50")
        assertTrue("nothing is compressed", git(stored, "verify-pack", "-v", *File(stored, "objects/pack").listFiles { _, name -> name.endsWith(".idx") }!!.map { it.path }.toTypedArray()).contains("chain length = "))
        for (repository in listOf(tracker.repository, repository())) {
            val tickets = repository.refresh().project("app")!!.tickets
            assertEquals((2..30).map { "$lines $it" }, tickets.values.drop(1).map { it.description })
            assertTrue(tickets.values.all { it.damaged.isEmpty() })
        }
    }

    @Test
    fun loadsMergesAndReplacedHistory() = runBlocking<Unit> {
        git(work, "switch", "-q", "-c", "old", "HEAD~1")
        writeSecond("Web")
        save("Second")
        git(work, "switch", "-q", "main")
        git(work, "pull", "-q")
        git(work, "merge", "-q", "--no-edit", "old")
        push()
        assertEquals("Web", load().ticket("app-2")!!.name)
        assertEquals("Second", load().ticket("app-1")!!.name)

        writeSecond("Site")
        writeSecond("Shop")
        push()
        assertEquals("Shop", load().ticket("app-2")!!.name)
        // to a commit the app hasn't seen, because it takes one it has seen for an outdated answer
        git(work, "push", "-q", "-f", "origin", "HEAD~1:main")
        assertEquals("set back", "Site", load().ticket("app-2")!!.name)

        git(work, "checkout", "-q", "--orphan", "new")
        write("$app1/name" to HashedFile.encode("Third"))
        git(work, "push", "-q", "-f", "origin", "new:main")
        assertEquals("a new history", "Third", load().ticket("app-1")!!.name)
        assertEquals("Fourth", save("Fourth").ticket("app-1")!!.name)
    }

    @Test
    fun savesAtTheSameTimeAreAllKept() = runBlocking<Unit> {
        (1..4).map { n ->
            async(Dispatchers.IO) { Tracker(repository(), "alice").addComment(NewComment("app-1"), "Comment $n") }
        }.awaitAll()
        assertEquals((1..4).map { "Comment $it" }, load().ticket("app-1")!!.comments.map { it.text }.sorted())
        git(stored, "fsck", "--full", "--strict")
    }

    @Test
    fun gitRefusesToReplaceTheSaveOfSomebodyElse() = runBlocking<Unit> {
        val old = load()
        save("Second")
        val late = GitObject.commit(old.tickets.tree.sha, old.tickets.commit, alice, 1_700_000_000, "Late")
        assertEquals(422, assertThrows(ApiException::class.java) { runBlocking { client.push(repo, old.tickets.commit, late, emptyList()) } }.code)
        assertEquals("Second", load().ticket("app-1")!!.name)
    }

    @Test
    fun equalValuesAreSavedOnce() = runBlocking<Unit> {
        val id = tracker.createTicket(NewTicket("app", TicketType.TASK, tracker.newCreated()), mapOf("name" to "Same", "description" to "Same"))
        assertEquals("Same" to "Same", repository().refresh().ticket(id)!!.let { it.name to it.description })
        git(stored, "fsck", "--full", "--strict")
    }

    @Test
    fun namesThatAreNotUtf8StayAsTheyAre() = runBlocking<Unit> {
        fun list(commit: String) = String(run(stored, ByteArray(0), emptyMap(), "git", "ls-tree", "-r", "-z", commit), Charsets.ISO_8859_1)
        val blob = git(stored, "rev-parse", "main:${RepoPaths.MARKER}")
        // e with an accent in ISO-8859-1, once at the top and once next to the files of a ticket
        val names = list("main") + listOf("caf\u00e9", "caf\u00e8", "$app1/\u00e9").joinToString("") { "100644 blob $blob\t$it\u0000" }
        val index = mapOf("GIT_INDEX_FILE" to File(temporary.root, "index").path)
        run(stored, names.toByteArray(Charsets.ISO_8859_1), index, "git", "update-index", "-z", "--index-info")
        val tree = String(run(stored, ByteArray(0), index, "git", "write-tree")).trim()
        git(stored, "update-ref", "refs/heads/main", git(stored, "commit-tree", "-p", "main", "-m", "Names", tree))

        val before = list("main").split('\u0000').toSet()
        save("Second")
        val after = list("main").split('\u0000').toSet()
        assertEquals("only the name of the ticket", listOf(1, 1), listOf(before - after, after - before).map { it.size })
        assertTrue(after.any { it.endsWith("\tcaf\u00e9") } && after.any { it.endsWith("\t$app1/\u00e9") })
    }

    @Test
    fun historyIsNeverLoaded() = runBlocking<Unit> {
        git(work, "branch", "old")
        for (n in 1..12) write("$app1/name" to HashedFile.encode("Name $n"))
        push()
        val known = load()
        suspend fun loaded(): Collection<GitObject> = client.fetch(repo, client.head(repo)!!, known.tickets.commit) { null }.values
        fun assertFew(what: String, objects: Collection<GitObject>) {
            assertEquals(what, 1, objects.count { it.type == GitObject.Type.COMMIT })
            assertTrue("$what: ${objects.size}", objects.size <= 8)
        }

        git(work, "switch", "-q", "old")
        writeSecond("Web")
        git(work, "switch", "-q", "main")
        git(work, "merge", "-q", "--no-edit", "old")
        push()
        assertFew("merge", loaded())
        assertEquals("only the commits", setOf(GitObject.Type.COMMIT), client.commitsSince(repo, client.head(repo)!!, known.tickets.commit).map { sha ->
            GitObject.Type.valueOf(git(stored, "cat-file", "-t", sha).uppercase())
        }.toSet())
        assertEquals("Web", load().ticket("app-2")!!.name)

        git(work, "commit", "-q", "--amend", "-m", "Rewritten")
        git(work, "push", "-q", "-f", "origin", "main")
        assertFew("rewritten", loaded())
        assertEquals("Name 12", load().ticket("app-1")!!.name)
    }

    @Test
    fun damagedAnswersAreConnectionProblems() = runBlocking<Unit> {
        val head = client.head(repo)!!
        fun fails(change: (ByteArray) -> ByteArray) {
            this@GitServerTest.change = { _, _, answer -> change(answer) }
            assertThrows(IOException::class.java) { runBlocking { client.fetch(repo, head, null) { null } } }
        }
        fails { "<!DOCTYPE html>".toByteArray() }
        fails { ByteArray(0) }
        fails { it.copyOf(it.size / 2) }
        // the first object starts 12 bytes after the start of the pack
        val start = { answer: ByteArray -> String(answer, Charsets.ISO_8859_1).indexOf("PACK") }
        fails { answer -> answer.also { it[start(it)] = 'X'.code.toByte() } }
        fails { answer -> answer.also { it[start(it) + 12] = 0x50 } }
        // the last packet closes the answer, and before it is the checksum
        fails { answer -> answer.also { it[it.size - 5] = (it[it.size - 5] + 1).toByte() } }

        change = null
        load()
        change = { path, body, answer ->
            when {
                path.endsWith("receive-pack") -> "nothing".toByteArray()
                "command=fetch" in body -> answer.copyOf(answer.size / 2)
                else -> answer
            }
        }
        // somebody else saves right after the save whose answer got lost
        var pushes = 0
        val normal = change!!
        change = { path, body, answer ->
            if (path.endsWith("receive-pack") && pushes++ == 0) git(stored, "update-ref", "refs/heads/main", git(stored, "commit-tree", "-p", "main", "-m", "Other", "main^{tree}"))
            normal(path, body, answer)
        }
        assertThrows(UnknownOutcomeError::class.java) { runBlocking { save("Second") } }
        change = null
        assertEquals("Second", load().ticket("app-1")!!.name)
    }

    @Test
    fun largeFilesAreNeverLoaded() = runBlocking<Unit> {
        fun random(size: Int) = String(CharArray(size) { 'a' + Random.nextInt(26) })
        write("photo" to random(300_000), "largest" to random(HashedFile.MAX_BYTES), "larger" to random(HashedFile.MAX_BYTES + 1))
        push()
        val sizes = client.fetch(repo, client.head(repo)!!, null) { null }.values.map { it.content.size }
        assertEquals(HashedFile.MAX_BYTES, sizes.max())

        // with the hash line and the line break at the end
        val longest = random(HashedFile.MAX_BYTES - 66)
        write("$app1/description" to HashedFile.encode(longest))
        push()
        for (repository in listOf(tracker.repository, repository())) assertEquals(longest, repository.refresh().ticket("app-1")!!.description)
        write("$app1/description" to HashedFile.encode(longest + "a"))
        push()
        for (repository in listOf(tracker.repository, repository())) assertEquals(HashedFile.TOO_LARGE, repository.refresh().file("$app1/description"))
        save("Second")
        assertEquals("300000", git(stored, "cat-file", "-s", "main:photo"))
        assertEquals("${HashedFile.MAX_BYTES + 1}", git(stored, "cat-file", "-s", "main:$app1/description"))
    }

    @Test
    fun hugeFileDoesNotUseUpTheMemory() = runBlocking<Unit> {
        // Git compresses it to almost nothing, but the app would need all of it in memory
        val megabyte = ByteArray(1_000_000) { 'a'.code.toByte() }
        File(work, "projects/app/video").outputStream().use { out -> repeat(400) { out.write(megabyte) } }
        write("$app1/name" to HashedFile.encode("Second"))
        push()
        // the app crashes with everything that failureOf doesn't catch
        assertEquals(null, AppViewModel.failureOf { assertEquals("Second", repository().refresh().ticket("app-1")!!.name) })

        // the same in a file that the app uses
        assertTrue(File(work, "projects/app/video").renameTo(File(work, "$app1/description")))
        write("$app1/name" to HashedFile.encode("Third"))
        push()
        for (repository in listOf(tracker.repository, repository())) {
            val version = repository.refresh()
            assertEquals("Third" to listOf("$app1/description"), version.ticket("app-1")!!.let { it.name to it.damaged })
            assertEquals(HashedFile.TOO_LARGE, version.file("$app1/description"))
        }
        save("Fourth")
        assertEquals("400000000", git(stored, "cat-file", "-s", "main:$app1/description"))
    }

    @Test
    fun savingReplacesLinks()= runBlocking<Unit> {
        val blob = git(work, "rev-parse", "HEAD:${RepoPaths.MARKER}")
        val commit = git(work, "rev-parse", "HEAD")
        git(work, "update-index", "--add", "--cacheinfo", "120000,$blob,$app1/name", "--cacheinfo", "160000,$commit,$app1/description")
        git(work, "commit", "-q", "-m", "Links")
        push()
        val version = load()
        val names = listOf("name", "description")
        tracker.saveTicket("app-1", names.associateWith { "New" }, names.associateWith { version.blob("$app1/$it") })
        for (name in names) assertTrue(git(stored, "ls-tree", "main", "$app1/$name").startsWith("100644 blob"))
        assertEquals("New" to "New", repository().refresh().ticket("app-1")!!.let { it.name to it.description })
    }
}
