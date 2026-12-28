package com.just4apps.tickets.data

import okio.BufferedSource
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.Inflater

/** An entry of a Git folder. Folders have the mode 40000. A name that isn't UTF-8 starts with [NOT_UTF_8]. */
data class TreeEntry(val path: String, val mode: String, val sha: String) {
    val isFolder get() = mode == FOLDER_MODE

    /** A link to a commit of another repository, which has no content here */
    val isSubmodule get() = mode == "160000"

    /** The name as Git stores it */
    fun nameBytes(): ByteArray = if (path.startsWith(NOT_UTF_8)) path.drop(1).toByteArray(Charsets.ISO_8859_1) else path.toByteArray()

    companion object {
        /** No text that was read as UTF-8 can contain this */
        private const val NOT_UTF_8 = '\uDC00'

        fun nameOf(bytes: ByteArray): String =
            String(bytes).takeIf { it.toByteArray().contentEquals(bytes) } ?: (NOT_UTF_8 + String(bytes, Charsets.ISO_8859_1))

        const val FILE_MODE = "100644"
        const val FOLDER_MODE = "40000"
    }
}

/** Something Git stores under the hash of its content */
class GitObject(val type: Type, val content: ByteArray) {
    enum class Type(val number: Int) { COMMIT(1), TREE(2), BLOB(3), TAG(4) }

    val sha: String by lazy {
        val digest = MessageDigest.getInstance("SHA-1")
        digest.update("${type.name.lowercase()} ${content.size}\u0000".toByteArray())
        digest.digest(content).toHex()
    }

    /** The ID of the top folder of a commit */
    fun treeOfCommit(): String = String(content).lineSequence().first().removePrefix("tree ")

    /** The entries of a folder */
    fun entries(): List<TreeEntry> = buildList {
        var at = 0
        while (at < content.size) {
            var end = at
            while (content[end] != 0.toByte()) end++
            val space = (at until end).first { content[it] == ' '.code.toByte() }
            add(TreeEntry(TreeEntry.nameOf(content.copyOfRange(space + 1, end)), String(content, at, space - at), content.copyOfRange(end + 1, end + 1 + ID_BYTES).toHex()))
            at = end + 1 + ID_BYTES
        }
    }

    companion object {
        const val ID_BYTES = 20

        fun blob(text: String) = GitObject(Type.BLOB, text.toByteArray())

        /** The ID Git gives to a file with this content */
        fun blobSha(content: ByteArray): String = GitObject(Type.BLOB, content).sha

        /** [entries] have to be in Git's order */
        fun tree(entries: List<TreeEntry>): GitObject {
            val out = ByteArrayOutputStream()
            for (entry in entries) {
                out.write("${entry.mode} ".toByteArray())
                out.write(entry.nameBytes())
                out.write(0)
                out.write(entry.sha.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
            }
            return GitObject(Type.TREE, out.toByteArray())
        }

        /** [parent] is null for the first commit of a repository, and [time] is in seconds */
        fun commit(tree: String, parent: String?, author: Author, time: Long, message: String): GitObject {
            val who = "${author.login} <${author.email}> $time +0000"
            val lines = listOfNotNull("tree $tree", parent?.let { "parent $it" }, "author $who", "committer $who", "", message)
            return GitObject(Type.COMMIT, (lines.joinToString("\n") + "\n").toByteArray())
        }
    }
}

private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

/** The format in which Git sends objects: https://git-scm.com/docs/pack-format */
object GitPack {
    private const val OFFSET_DELTA = 6
    private const val REFERENCE_DELTA = 7

    fun write(all: Collection<GitObject>): ByteArray {
        // two files can have the same content, but Git may refuse a pack that has something twice
        val objects = all.distinctBy { it.sha }
        val out = ByteArrayOutputStream()
        out.write("PACK".toByteArray())
        for (number in listOf(2, objects.size)) for (shift in listOf(24, 16, 8, 0)) out.write(number shr shift)
        val deflater = Deflater()
        for (item in objects) {
            // the type and 4 bits of the size, then 7 bits of the size at a time
            var next = item.type.number shl 4 or (item.content.size and 15)
            var size = item.content.size ushr 4
            while (size > 0) {
                out.write(next or 128)
                next = size and 127
                size = size ushr 7
            }
            out.write(next)
            deflater.reset()
            DeflaterOutputStream(out, deflater).apply { write(item.content) }.finish()
        }
        deflater.end()
        out.write(sha1(out.toByteArray()))
        return out.toByteArray()
    }

    /**
     * The objects by ID. [knownObject] returns those that aren't in the pack. An object that is based on one it doesn't
     * know is left out. Throws an IllegalArgumentException or IOException if something is wrong with the data.
     */
    fun read(pack: BufferedSource, knownObject: (String) -> GitObject?): Map<String, GitObject> = try {
        Reader(pack, knownObject).read()
    } catch (e: IndexOutOfBoundsException) {
        throw IllegalArgumentException("Damaged pack", e)
    } catch (e: DataFormatException) {
        throw IllegalArgumentException("Damaged pack", e)
    }

    private fun sha1(bytes: ByteArray) = MessageDigest.getInstance("SHA-1").digest(bytes)

    /** Reads the pack while it arrives, so it's never in memory as a whole */
    private class Reader(private val pack: BufferedSource, private val knownObject: (String) -> GitObject?) {
        private var at = 0L
        private val digest = MessageDigest.getInstance("SHA-1")
        private val inflater = Inflater()
        private val chunk = ByteArray(8192)
        private val byOffset = HashMap<Long, GitObject>()
        private val bySha = HashMap<String, GitObject>()

        private fun bytes(count: Int): ByteArray = pack.readByteArray(count.toLong()).also {
            digest.update(it)
            at += count
        }

        private fun next(): Int {
            val byte = pack.readByte()
            digest.update(byte)
            at++
            return byte.toInt() and 255
        }

        private fun number() = (1..4).fold(0) { number, _ -> number shl 8 or next() }

        fun read(): Map<String, GitObject> = try {
            require(String(bytes(4)) == "PACK" && number() == 2) { "Not a pack" }
            repeat(number()) {
                val start = at
                readObject(start)?.let {
                    byOffset[start] = it
                    bySha[it.sha] = it
                }
            }
            require(digest.digest().contentEquals(pack.readByteArray(GitObject.ID_BYTES.toLong()))) { "Damaged pack" }
            bySha
        } finally {
            inflater.end()
        }

        private fun readObject(start: Long): GitObject? {
            var byte = next()
            val type = byte shr 4 and 7
            var size = (byte and 15).toLong()
            var shift = 4
            while (byte and 128 != 0) {
                byte = next()
                size = size or ((byte and 127).toLong() shl shift)
                shift += 7
            }
            require(size in 0..Int.MAX_VALUE) { "Too large" }
            val base = when (type) {
                OFFSET_DELTA -> byOffset[start - readOffset()]
                REFERENCE_DELTA -> bytes(GitObject.ID_BYTES).toHex().let { bySha[it] ?: knownObject(it) }
                else -> {
                    val found = requireNotNull(GitObject.Type.entries.firstOrNull { it.number == type }) { "Unknown type" }
                    return GitObject(found, inflate(size.toInt()))
                }
            }
            val delta = inflate(size.toInt())
            return base?.let { GitObject(it.type, applyDelta(it.content, delta)) }
        }

        private fun readOffset(): Long {
            var byte = next()
            var offset = (byte and 127).toLong()
            while (byte and 128 != 0) {
                byte = next()
                offset = offset + 1 shl 7 or (byte and 127).toLong()
            }
            return offset
        }

        private fun inflate(size: Int): ByteArray {
            inflater.reset()
            // one more byte, so that the end is read too
            val content = ByteArray(size + 1)
            var done = 0
            while (!inflater.finished()) {
                // the next object starts right behind this one, so only what belongs to this one is taken
                val count = pack.peek().read(chunk)
                require(count > 0) { "Incomplete pack" }
                inflater.setInput(chunk, 0, count)
                while (!inflater.finished() && !inflater.needsInput()) {
                    val new = inflater.inflate(content, done, content.size - done)
                    done += new
                    require(done <= size && (new > 0 || inflater.finished() || inflater.needsInput())) { "Wrong size" }
                }
                val used = count - inflater.remaining
                digest.update(chunk, 0, used)
                pack.skip(used.toLong())
                at += used
            }
            require(done == size) { "Wrong size" }
            return content.copyOf(size)
        }
    }

    /** A delta consists of parts to copy from [base] and of new bytes */
    private fun applyDelta(base: ByteArray, delta: ByteArray): ByteArray {
        var at = 0
        fun next() = delta[at++].toInt() and 255
        fun size(): Int {
            var size = 0
            var shift = 0
            do {
                val byte = next()
                size = size or (byte and 127 shl shift)
                shift += 7
            } while (byte and 128 != 0)
            return size
        }
        require(size() == base.size) { "Wrong base" }
        val result = ByteArray(size())
        var done = 0
        while (at < delta.size) {
            val command = next()
            if (command and 128 == 0) {
                require(command > 0) { "Unknown command" }
                delta.copyInto(result, done, at, at + command)
                at += command
                done += command
            } else {
                var offset = 0
                var length = 0
                for (bit in 0..3) if (command shr bit and 1 != 0) offset = offset or (next() shl 8 * bit)
                for (bit in 0..2) if (command shr 4 + bit and 1 != 0) length = length or (next() shl 8 * bit)
                if (length == 0) length = 65536
                base.copyInto(result, done, offset, offset + length)
                done += length
            }
        }
        require(done == result.size) { "Wrong size" }
        return result
    }
}
