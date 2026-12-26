package com.just4apps.tickets.model

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

/**
 * One user's edits to one document (ticket, sprint, project or comment), tracked per field.
 *
 * - [base] is what each field was when the user started changing it
 * - [draft] is what the user sees
 * - [latest] is the newest saved version the app knows of
 * - [previous] holds the user's own values of fields that conflicted and were refreshed
 *
 * A document may only be saved when [conflicts] is empty. Nothing of it is saved otherwise.
 */
data class EditSession(
    val base: JsonObject,
    val draft: JsonObject,
    val latest: JsonObject,
    val previous: Map<String, JsonElement> = emptyMap(),
) {
    /** Fields the user changed that are not saved yet */
    val changed: Set<String>
        get() = (base.keys + draft.keys).filterTo(sortedSetOf()) { draft.field(it) != base.field(it) }

    /** Changed fields that someone else saved a different value for in the meantime */
    val conflicts: Set<String>
        get() = changed.filterTo(sortedSetOf()) {
            it !in SET_FIELDS && latest.field(it) != base.field(it) && latest.field(it) != draft.field(it)
        }

    /** A conflicting field can't be edited until it is refreshed */
    fun edit(field: String, value: JsonElement): EditSession =
        if (field in conflicts) this else copy(draft = draft.with(field, value))

    /** Takes in a newer saved version. Fields the user didn't change follow it, conflicting ones are left alone. */
    fun withLatest(newLatest: JsonObject): EditSession {
        var newBase = base
        var newDraft = draft
        for (field in base.keys + draft.keys + newLatest.keys) {
            val mine = draft.field(field)
            val old = base.field(field)
            val theirs = newLatest.field(field)
            when {
                mine == old || mine == theirs -> {
                    newBase = newBase.with(field, theirs)
                    newDraft = newDraft.with(field, theirs)
                }
                field in SET_FIELDS -> {
                    newBase = newBase.with(field, theirs)
                    newDraft = newDraft.with(field, mergeSets(old, mine, theirs))
                }
            }
        }
        return copy(base = newBase, draft = newDraft, latest = newLatest)
    }

    /** Replaces a conflicting field with the saved value, and keeps the user's value aside to copy from */
    fun refresh(field: String): EditSession {
        if (field !in conflicts) return this
        val saved = latest.field(field)
        return copy(
            base = base.with(field, saved),
            draft = draft.with(field, saved),
            previous = previous + (field to draft.field(field)),
        )
    }

    companion object {
        /** Fields where every item counts separately, so additions and removals by different users are combined */
        val SET_FIELDS = setOf(F.LABELS)

        fun of(doc: JsonObject) = EditSession(doc, doc, doc)

        private fun mergeSets(old: JsonElement, mine: JsonElement, theirs: JsonElement): JsonElement {
            val oldItems = old.strings().toSet()
            val myItems = mine.strings().toSet()
            return stringsValue(theirs.strings() - (oldItems - myItems) + (myItems - oldItems))
        }
    }
}

/** A missing field and a null one mean the same */
fun JsonObject.field(name: String): JsonElement = this[name] ?: JsonNull

fun JsonObject.with(name: String, value: JsonElement): JsonObject = when {
    value == JsonNull -> if (name in this) JsonObject(this - name) else this
    else -> JsonObject(this + (name to value))
}

internal fun JsonElement.strings(): List<String> = (this as? JsonArray)?.map { it.asText() }.orEmpty()
