package com.just4apps.tickets.repo

import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** The name of a comment's file: when it was written and by whom, so comments made at the same time never conflict */
class CommentName(time: Instant, val user: String) {
    val time: Instant = time.truncatedTo(ChronoUnit.MILLIS)

    override fun toString() = "${format.format(time)}_$user"
    override fun equals(other: Any?) = other is CommentName && other.time == time && other.user == user
    override fun hashCode() = toString().hashCode()

    companion object {
        // Windows doesn't allow colons in file names
        private val format = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH-mm-ss.SSS'Z'", Locale.ROOT).withZone(ZoneOffset.UTC)

        /** Returns null if the file name isn't the name of a comment. User names can contain "_" too. */
        fun parse(name: String): CommentName? {
            val user = name.substringAfter('_', "").ifEmpty { return null }
            return try {
                CommentName(Instant.from(format.parse(name.substringBefore('_'))), user)
            } catch (_: DateTimeException) {
                null
            }
        }
    }
}

data class Comment(val name: CommentName, val text: String, val edited: Instant?, val valid: Boolean = true, val tooLarge: Boolean = false) {
    /** Deleting a comment only empties it */
    val deleted get() = text.isEmpty() && !tooLarge

    /** The value to store, without the hash line */
    fun toValue() = "$EDITED${edited?.let { " $it" }.orEmpty()}\n$text"

    companion object {
        private const val EDITED = "edited:"

        fun parse(name: CommentName, file: HashedFile): Comment {
            val first = file.value.substringBefore('\n')
            // possible after a change without the app
            if (!first.startsWith(EDITED)) return Comment(name, file.value, null, file.valid, file.tooLarge)
            val edited = try {
                Instant.parse(first.removePrefix(EDITED).trim())
            } catch (_: DateTimeException) {
                null
            }
            return Comment(name, file.value.substringAfter('\n', ""), edited, file.valid)
        }
    }
}

/**
 * Who created something and when. The random [id] makes this file different for everything new, otherwise Git would
 * combine two new tickets that got the same number.
 */
data class Created(val id: String, val time: String, val user: String) {
    fun toValue() = "id: $id\ntime: $time\nuser: $user"

    companion object {
        fun parse(value: String): Created {
            val lines = value.lines().associate { it.substringBefore(':') to it.substringAfter(':', "").trim() }
            return Created(lines["id"].orEmpty(), lines["time"].orEmpty(), lines["user"].orEmpty())
        }
    }
}
