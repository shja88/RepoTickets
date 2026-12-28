package com.just4apps.tickets.repo

import com.just4apps.tickets.R
import com.just4apps.tickets.model.UserError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class FileFormatTest {
    private val login = HashedFile.encode("Login fails")

    @Test
    fun firstLineIsTheHashOfTheRest() {
        // from: printf 'Login fails\n' | sha256sum
        assertEquals("$LOGIN_HASH\nLogin fails\n", login)
    }

    @Test
    fun valuesAreReadBackAsWritten() {
        for (value in listOf("", "5", "a\nb", "ends with empty lines\n\n", "\nstarts with one", " spaces ", "Tïcket ✓ 🖼", LOGIN_HASH)) {
            assertEquals(HashedFile(value, true), HashedFile.decode(HashedFile.encode(value)))
        }
        assertEquals(HashedFile("a\nb\nc", true), HashedFile.decode(HashedFile.encode("a\r\nb\rc")))
    }

    @Test
    fun changesWithoutTheAppAreNoticed() {
        assertEquals(HashedFile("Login works", false), HashedFile.decode(login.replace("fails", "works")))
        assertEquals(HashedFile("Login fails", false), HashedFile.decode("Login fails\n"))
        assertEquals(HashedFile("Login fails", false), HashedFile.decode("Login fails"))
        assertEquals(HashedFile("", false), HashedFile.decode(""))
        assertEquals(HashedFile("", false), HashedFile.decode(LOGIN_HASH))
        // what editors on Windows may do
        assertEquals(HashedFile("Login fails", false), HashedFile.decode(login.replace("\n", "\r\n")))
        assertEquals(HashedFile("Login fails", false), HashedFile.decode("\uFEFF$login"))
    }

    @Test
    fun commentNamesHaveTimeAndUser() {
        val name = CommentName(Instant.parse("2026-12-27T10:15:30.123456Z"), "jdoe_acme")
        assertEquals("2026-12-27T10-15-30.123Z_jdoe_acme", name.toString())
        assertEquals(name, CommentName.parse(name.toString()))
        assertEquals("2026-12-27T10-15-30.000Z_a", CommentName(Instant.parse("2026-12-27T10:15:30Z"), "a").toString())
        for (text in listOf("", "notes.txt", "2026-12-27T10-15-30.123Z", "2026-12-27T10-15-30.123Z_", "2026-13-27T10-15-30.123Z_a")) {
            assertNull(text, CommentName.parse(text))
        }
    }

    @Test
    fun commentsAreReadBackAsWritten() {
        val name = CommentName(Instant.parse("2026-12-27T10:15:30.123Z"), "alice")
        val new = Comment(name, "edited: not really\nHello", null)
        assertEquals("edited:\nedited: not really\nHello", new.toValue())
        val deleted = Comment(name, "", Instant.parse("2026-12-27T11:02:00Z"))
        assertTrue(deleted.deleted)
        for (comment in listOf(new, new.copy(edited = deleted.edited), deleted)) {
            assertEquals(comment, Comment.parse(name, HashedFile.decode(HashedFile.encode(comment.toValue()))))
        }
        assertEquals(Comment(name, "By hand", null, valid = false), Comment.parse(name, HashedFile.decode("By hand")))
    }

    @Test
    fun projectKeysWorkAsFolderNames() {
        for (key in listOf("app", "a1", "abcdefghij")) assertTrue(key, RepoPaths.isProjectKey(key))
        for (key in listOf("", "a", "1a", "App", "a-b", "abcdefghijk", "con", "com1", "../x")) assertFalse(key, RepoPaths.isProjectKey(key))
    }

    @Test
    fun markerHasTheFormatVersionAndTheKind() {
        for (kind in RepoKind.entries) {
            assertEquals(kind, RepoPaths.kindOfMarker(RepoPaths.marker(kind)))
            assertEquals(kind, RepoPaths.kindOfMarker(RepoPaths.marker(kind).replace("\n", "\r\n")))
        }
        fun message(marker: String) = assertThrows(UserError::class.java) { RepoPaths.kindOfMarker(marker) }.text.id
        assertEquals(R.string.error_repo_not_ours, message("something else"))
        assertEquals(R.string.error_repo_not_ours, message("format: 2\n"))
        assertEquals(R.string.error_repo_older, message("format: 1\n"))
        assertEquals(R.string.error_repo_newer, message("format: 3\ncontent: settings\n"))
    }

    private companion object {
        const val LOGIN_HASH = "9fe38668c5112117ffbb16c4a29ca22992d1c26635504501e8acae27f315e800"
    }
}
