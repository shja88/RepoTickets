package com.just4apps.tickets.data

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import okio.BufferedSource
import okio.ByteString.Companion.encodeUtf8
import okio.EOFException
import okio.Source
import okio.buffer
import java.io.ByteArrayOutputStream

/**
 * Reads and writes repositories with the Git protocol over HTTPS, without a Git library and without a copy of the
 * repository on the device. These requests don't count for the limit of GitHub's API.
 *
 * See https://git-scm.com/docs/protocol-v2 for reading, and https://git-scm.com/docs/pack-protocol for writing.
 */
class GitClient(token: String, baseUrl: String = DEFAULT_URL) {
    private val base = baseUrl.toHttpUrl()

    // GitHub ignores the user name
    private val requests = Requests("Basic " + "x-access-token:$token".encodeUtf8().base64())

    /** The newest commit of the branch, or null if there is none */
    suspend fun head(repo: Repo): String? {
        val body = PacketWriter().text("command=ls-refs").text(AGENT).delimiter().text("ref-prefix ${repo.ref}").end()
        val answer = try {
            send(repo, READ, body, ::readLines)
        } catch (e: ApiException) {
            if (e.code == 404) return null else throw e
        }
        return answer.map { it.split(' ') }.firstOrNull { it.getOrNull(1) == repo.ref }?.first()
    }

    /**
     * What is in a commit, by ID, never with its history. With [known], only what is different from that commit, and
     * [knownObject] has to return what it consists of. What it doesn't know may be missing in the result. So are files
     * with more than [MAX_FILE_BYTES].
     */
    suspend fun fetch(repo: Repo, commit: String, known: String?, knownObject: (String) -> GitObject?): Map<String, GitObject> {
        val request = fetchRequest(commit, known).text("deepen 1")
        // Only with "thin-pack" does Git compare the two commits, because neither has a parent here. It then also sends
        // differences to objects of the known commit.
        if (known != null) request.text("thin-pack")
        // Git leaves out files with this size too
        request.text("filter blob:limit=${MAX_FILE_BYTES + 1}")
        return send(repo, READ, request.text("done").end()) { readPack(it, knownObject) }
    }

    /** The IDs of the commits that lead to [commit], without those that lead to [known] */
    suspend fun commitsSince(repo: Repo, commit: String, known: String): Set<String> =
        send(repo, READ, fetchRequest(commit, known).text("filter tree:0").text("done").end()) { readPack(it) { null } }.keys

    /** The known commit counts as one without parents, because the app never has the history */
    private fun fetchRequest(commit: String, known: String?): PacketWriter {
        val request = PacketWriter().text("command=fetch").text(AGENT).delimiter().text("ofs-delta").text("no-progress").text("want $commit")
        if (known != null) request.text("shallow $known").text("have $known")
        return request
    }

    private fun readPack(source: BufferedSource, knownObject: (String) -> GitObject?): Map<String, GitObject> {
        do {
            val line = Packet.read(source).text
            failOnError(line)
        } while (line != "packfile")
        return GitPack.read(PackSource(source).buffer(), knownObject)
    }

    /**
     * Publishes a commit. [old] is its parent, or null if the branch doesn't exist yet. Git refuses if the branch isn't
     * there anymore, then the code of the exception is 422.
     */
    suspend fun push(repo: Repo, old: String?, commit: GitObject, others: Collection<GitObject>) {
        val body = PacketWriter()
            .text("${old ?: NO_COMMIT} ${commit.sha} ${repo.ref}\u0000report-status $AGENT").end()
            .raw(GitPack.write(listOf(commit) + others))
        send(repo, WRITE, body) { source ->
            val answer = readLines(source)
            if ("unpack ok" !in answer || "ok ${repo.ref}" !in answer) {
                val refused = answer.firstOrNull { it.startsWith("ng ") }?.split(' ', limit = 3)?.getOrNull(2)
                throw ApiException(422, refused ?: requireNotNull(answer.firstOrNull { it.startsWith("unpack ") }) { "Not an answer of Git" })
            }
        }
    }

    /** [read] gets the answer while it arrives. If it throws an IllegalArgumentException, that's an IOException here. */
    private suspend fun <T> send(repo: Repo, service: String, body: PacketWriter, read: (BufferedSource) -> T): T {
        val url = base.newBuilder().addPathSegments("${repo.owner}/${repo.name}.git/$service").build()
        val request = Request.Builder().url(url)
            .post(body.toByteArray().toRequestBody("application/x-$service-request".toMediaType()))
            .header("Accept", "application/x-$service-result")
        if (service == READ) request.header("Git-Protocol", "version=2")
        return requests.execute(request) { read(it.body.source()) }
    }

    private fun readLines(source: BufferedSource): List<String> = Packet.readAll(source).mapNotNull { it.text }.onEach(::failOnError)

    private fun failOnError(line: String?) {
        if (line?.startsWith("ERR ") == true) throw ApiException(500, line.removePrefix("ERR "))
    }

    private val Repo.ref get() = "refs/heads/$branch"

    companion object {
        const val DEFAULT_URL = "https://github.com/"
        private const val READ = "git-upload-pack"
        private const val WRITE = "git-receive-pack"
        private const val AGENT = "agent=RepoTickets"

        /** Without a limit, one file could use up the memory of the device. Much longer texts would also make the screens slow. */
        const val MAX_FILE_BYTES = 100_000
        const val NO_COMMIT = "0000000000000000000000000000000000000000"
    }
}

/** A part of a message of the Git protocol. It starts with its length as 4 hexadecimal digits. */
class Packet(val bytes: ByteArray?) {
    /** Null if this only separates others */
    val text: String? get() = bytes?.let { String(it).removeSuffix("\n") }

    companion object {
        /** Throws an IllegalArgumentException or IOException if there is no packet */
        fun read(source: BufferedSource): Packet {
            val length = readLength(source)
            return Packet(if (length < 0) null else source.readByteArray(length.toLong()))
        }

        fun readAll(source: BufferedSource): List<Packet> = buildList { while (!source.exhausted()) add(read(source)) }

        /** Without the 4 digits, so it's negative for a separator */
        fun readLength(source: BufferedSource): Int {
            val length = source.readUtf8(4).toInt(16) - 4
            require(length >= 0 || length in -4..-2) { "Not a packet" }
            return length
        }
    }
}

/** The pack inside the packets of an answer. Their first byte says what the rest is: 1 is data, 2 is progress and 3 is an error. */
private class PackSource(private val source: BufferedSource) : Source {
    private var left = 0L

    override fun read(sink: Buffer, byteCount: Long): Long {
        while (left == 0L) {
            val length = Packet.readLength(source)
            if (length < 0) return -1
            require(length > 0) { "Empty packet" }
            val channel = source.readByte().toInt()
            when (channel) {
                1 -> left = length - 1L
                3 -> throw ApiException(500, source.readUtf8(length - 1L).trim())
                else -> source.skip(length - 1L)
            }
        }
        val count = source.read(sink, minOf(byteCount, left))
        if (count < 0) throw EOFException()
        left -= count
        return count
    }

    override fun timeout() = source.timeout()
    override fun close() = source.close()
}

class PacketWriter {
    private val out = ByteArrayOutputStream()

    fun text(line: String) = data("$line\n".toByteArray())
    fun data(bytes: ByteArray) = raw("%04x".format(bytes.size + 4).toByteArray()).raw(bytes)
    fun delimiter() = raw("0001".toByteArray())
    fun end() = raw("0000".toByteArray())
    fun raw(bytes: ByteArray) = apply { out.write(bytes) }
    fun toByteArray(): ByteArray = out.toByteArray()
}
