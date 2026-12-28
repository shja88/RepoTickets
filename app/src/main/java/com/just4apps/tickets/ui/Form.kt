package com.just4apps.tickets.ui

import com.just4apps.tickets.repo.Version

/** A value in the repository, with [Version.blob] of its file */
class Saved(val value: String, val blob: String)

/** The values of one thing in the newest version, by the name of the file */
fun interface SavedValues {
    operator fun get(name: String): Saved

    companion object {
        /** For something that doesn't exist yet */
        val NONE = SavedValues { Saved("", Version.EMPTY_BLOB) }

        fun of(version: Version, folder: String) =
            SavedValues { name -> "$folder/$name".let { Saved(version.file(it)?.value.orEmpty(), version.blob(it)) } }
    }
}

/**
 * What a user entered into a form, compared with what is saved. Fields that weren't changed always show the newest
 * saved value.
 */
data class Form(
    val saved: SavedValues,
    /** What the user changed */
    val values: Map<String, String> = emptyMap(),
    /** [Saved.blob] of each of these from when the user began to change it */
    val base: Map<String, String> = emptyMap(),
    /** What the user had entered into fields that were refreshed because of a conflict */
    val previous: Map<String, String> = emptyMap(),
) {
    fun value(name: String): String = values[name] ?: saved[name].value

    /** Somebody else saved these since the user began to change them. The user has to refresh them before saving. */
    val conflicts: Set<String>
        get() = values.filter { (name, value) -> isConflict(name, value) }.keys

    private fun isConflict(name: String, value: String): Boolean {
        val now = saved[name]
        return base[name]?.let { it != now.blob } == true && value != now.value
    }

    fun edit(name: String, value: String): Form = when {
        name in conflicts -> this
        value == saved[name].value -> undo(name)
        else -> copy(values = values + (name to value), base = base + (name to (base[name] ?: saved[name].blob)))
    }

    fun undo(name: String) = copy(values = values - name, base = base - name)

    /** Shows the saved value, and keeps what the user had entered visible until they save */
    fun refresh(name: String): Form = values[name]?.let { undo(name).copy(previous = previous + (name to it)) } ?: this

    fun withSaved(new: SavedValues): Form {
        val left = values.filter { (name, value) -> value != new[name].value }
        return copy(saved = new, values = left, base = base.filterKeys { it in left })
    }
}
