package com.just4apps.tickets.repo

import com.just4apps.tickets.data.GitClient
import java.security.MessageDigest

/**
 * The content of one file in the repository. Its first line is the hash of everything after it.
 *
 * The hash makes Git report a conflict when two users change different lines of the same file, because both changed the
 * first line too. It also reveals changes made without the app. See DESIGN.md.
 */
data class HashedFile(
    val value: String,
    /** False if the hash is missing or wrong */
    val valid: Boolean,
    /** It has more than [MAX_BYTES], so it wasn't loaded and [value] is empty */
    val tooLarge: Boolean = false,
) {
    companion object {
        /** Of a whole file */
        const val MAX_BYTES = GitClient.MAX_FILE_BYTES
        val TOO_LARGE = HashedFile("", valid = false, tooLarge = true)
        private const val BYTE_ORDER_MARK = "\uFEFF"
        private val hashLine = Regex("[0-9a-fA-F]{64}")

        fun encode(value: String): String {
            val content = cleanText(value) + "\n"
            return sha256(content) + "\n" + content
        }

        fun decode(text: String): HashedFile {
            val clean = text.removePrefix(BYTE_ORDER_MARK)
            val first = clean.substringBefore('\n').removeSuffix("\r")
            // without a hash line, the whole file is the value
            val hasHash = hashLine.matches(first)
            val content = if (hasHash) clean.substringAfter('\n', "") else clean
            return HashedFile(
                cleanText(content).removeSuffix("\n"),
                valid = hasHash && '\n' in text && text.substringBefore('\n') == sha256(content),
            )
        }
    }
}

/** Text as it is stored: with LF line endings, and only characters that UTF-8 can represent */
fun cleanText(text: String): String = String(text.replace("\r\n", "\n").replace('\r', '\n').toByteArray())

fun sha256(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
