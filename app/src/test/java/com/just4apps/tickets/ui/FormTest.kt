package com.just4apps.tickets.ui

import com.just4apps.tickets.repo.Draft
import com.just4apps.tickets.repo.DraftKind
import com.just4apps.tickets.repo.TicketType
import com.just4apps.tickets.repo.Created
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FormTest {
    private fun saved(vararg values: Pair<String, String>) = SavedValues { name -> values.toMap()[name].orEmpty().let { Saved(it, "blob of $it") } }

    @Test
    fun onlyChangedFieldsCanConflict() {
        val form = Form(saved("name" to "A", "status" to "to-do")).edit("name", "B")
        val newer = form.withSaved(saved("name" to "A", "status" to "done"))
        assertEquals("done", newer.value("status"))
        assertEquals(emptySet<String>(), newer.conflicts)

        val conflict = form.withSaved(saved("name" to "C", "status" to "to-do"))
        assertEquals(setOf("name"), conflict.conflicts)
        assertEquals("B", conflict.value("name"))
        assertEquals("not editable before the refresh", conflict, conflict.edit("name", "D"))
    }

    @Test
    fun refreshKeepsWhatTheUserHadEntered() {
        val refreshed = Form(saved("name" to "A")).edit("name", "B").withSaved(saved("name" to "C")).refresh("name")
        assertEquals("C" to mapOf("name" to "B"), refreshed.value("name") to refreshed.previous)
        val again = refreshed.edit("name", "B and C")
        assertEquals(emptySet<String>(), again.conflicts)
        assertEquals("a second conflict is noticed too", setOf("name"), again.withSaved(saved("name" to "D")).conflicts)
    }

    @Test
    fun sameValueIsNeitherAChangeNorAConflict() {
        val form = Form(saved("name" to "A")).edit("name", "B")
        assertTrue(form.withSaved(saved("name" to "B")).values.isEmpty())
        assertTrue(form.edit("name", "A").values.isEmpty())
        assertTrue(form.undo("name").values.isEmpty())
    }

    @Test
    fun editorIsRestoredFromItsDraft() {
        val key = FormKey.ticket("app-1")
        val editor = Editor(key, Form(saved("name" to "A", "description" to "Old")))
        assertFalse(editor.hasUnsaved)
        editor.edit("name", "B")
        editor.form = editor.form.withSaved(saved("name" to "C", "description" to "Old"))
        editor.refresh("name")
        editor.edit("description", "")
        val restored = Editor.of(Draft.listFromText(Draft.listToText(listOf(editor.toDraft()))).single())
        restored.form = restored.form.withSaved(saved("name" to "C", "description" to "Other"))
        assertEquals(key, restored.key)
        assertTrue(restored.hasUnsaved)
        assertEquals("B", restored.form.previous["name"])
        assertEquals("a cleared field conflicts too", setOf("description"), restored.form.conflicts)
    }

    @Test
    fun newTicketStartsWithoutUnsavedChanges() {
        val created = Created("random", "2026-12-27T10:00:00Z", "alice")
        val editor = Editor(FormKey(DraftKind.NEW_TICKET, "app", "random"), Form(SavedValues.NONE, mapOf("parent" to "app-1")), created, TicketType.STEP)
        assertFalse(editor.hasUnsaved)
        editor.edit("name", "A")
        assertTrue(editor.hasUnsaved)
        val restored = Editor.of(editor.toDraft())
        assertEquals(editor.key to TicketType.STEP, restored.key to restored.type)
        assertEquals(editor.form.values, restored.form.values)
    }
}
