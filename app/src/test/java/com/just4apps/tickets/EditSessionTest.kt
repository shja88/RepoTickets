package com.just4apps.tickets

import com.just4apps.tickets.model.EditSession
import com.just4apps.tickets.model.F
import com.just4apps.tickets.model.docOf
import com.just4apps.tickets.model.field
import com.just4apps.tickets.model.strings
import com.just4apps.tickets.model.stringsValue
import com.just4apps.tickets.model.text
import com.just4apps.tickets.model.textValue
import com.just4apps.tickets.model.with
import org.junit.Assert.assertEquals
import org.junit.Test

class EditSessionTest {
    private val start = docOf(F.TITLE to textValue("Old"), F.STATUS to textValue("todo"), F.LABELS to stringsValue(listOf("a", "b")))
    private val session = EditSession.of(start)

    @Test
    fun differentFieldsAreCombined() {
        val merged = session.edit(F.TITLE, textValue("Mine")).withLatest(start.with(F.STATUS, textValue("done")))
        assertEquals(emptySet<String>(), merged.conflicts)
        assertEquals("Mine", merged.draft.text(F.TITLE))
        assertEquals("done", merged.draft.text(F.STATUS))
        assertEquals(setOf(F.TITLE), merged.changed)
    }

    @Test
    fun sameFieldConflictsUntilRefreshedAndEditedAgain() {
        val conflicting = session.edit(F.TITLE, textValue("Mine")).withLatest(start.with(F.TITLE, textValue("Theirs")))
        assertEquals(setOf(F.TITLE), conflicting.conflicts)
        assertEquals("Mine", conflicting.draft.text(F.TITLE))
        // locked until refreshed
        assertEquals(conflicting, conflicting.edit(F.TITLE, textValue("Again")))

        val refreshed = conflicting.refresh(F.TITLE)
        assertEquals("Theirs", refreshed.draft.text(F.TITLE))
        assertEquals("Mine", refreshed.previous.getValue(F.TITLE).let { docOf("x" to it).text("x") })
        assertEquals(emptySet<String>(), refreshed.changed)
        val edited = refreshed.edit(F.TITLE, textValue("Both"))
        assertEquals(setOf(F.TITLE), edited.changed)
        assertEquals(emptySet<String>(), edited.conflicts)
    }

    @Test
    fun refreshingOneFieldKeepsOtherEditsAndConflicts() {
        val theirs = start.with(F.TITLE, textValue("Theirs")).with(F.STATUS, textValue("done"))
        val refreshed = session.edit(F.TITLE, textValue("Mine")).edit(F.STATUS, textValue("review"))
            .edit(F.GOAL, textValue("g")).withLatest(theirs).refresh(F.TITLE)
        assertEquals(setOf(F.STATUS), refreshed.conflicts)
        assertEquals(setOf(F.STATUS, F.GOAL), refreshed.changed)
    }

    @Test
    fun conflictStaysWhenTheOtherUserSavesAgain() {
        val conflicting = session.edit(F.TITLE, textValue("Mine")).withLatest(start.with(F.TITLE, textValue("Theirs")))
            .withLatest(start.with(F.TITLE, textValue("Newer")))
        assertEquals(setOf(F.TITLE), conflicting.conflicts)
        assertEquals("Newer", conflicting.refresh(F.TITLE).draft.text(F.TITLE))
    }

    @Test
    fun clearingAFieldConflictsToo() {
        val cleared = session.edit(F.TITLE, textValue("")).withLatest(start.with(F.TITLE, textValue("Theirs")))
        assertEquals(setOf(F.TITLE), cleared.conflicts)
    }

    @Test
    fun labelsOfBothUsersAreKept() {
        val merged = session.edit(F.LABELS, stringsValue(listOf("b", "mine")))
            .withLatest(start.with(F.LABELS, stringsValue(listOf("a", "b", "theirs"))))
        assertEquals(emptySet<String>(), merged.conflicts)
        assertEquals(listOf("b", "mine", "theirs"), merged.draft.field(F.LABELS).strings())
        assertEquals(setOf(F.LABELS), merged.changed)
    }
}
