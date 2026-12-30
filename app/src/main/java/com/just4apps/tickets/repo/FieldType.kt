package com.just4apps.tickets.repo

import java.math.BigDecimal
import java.time.DateTimeException
import java.time.LocalDate

/** The types of the fields admins can add */
enum class FieldType(val id: String) {
    INT("int"),
    FLOAT("float"),
    STRING("string"),
    BOOLEAN("boolean"),
    DATE("date"),

    /** One of a list of options */
    PRE_SELECTED_OPTIONS("pre-selected-options"),

    /** Like [PRE_SELECTED_OPTIONS], but users can also enter anything else. See [Project.suggestionsFor]. */
    FREE_OPTIONS("free-options");

    val hasOptions get() = this == PRE_SELECTED_OPTIONS || this == FREE_OPTIONS

    /**
     * The types this one can be converted to. Every possible value must be valid in the new type, because the tickets
     * are neither checked nor changed.
     */
    val conversions: Set<FieldType>
        get() = when (this) {
            INT -> setOf(FLOAT, STRING)
            FLOAT, DATE -> setOf(STRING)
            BOOLEAN -> setOf(PRE_SELECTED_OPTIONS, FREE_OPTIONS, STRING)
            PRE_SELECTED_OPTIONS -> setOf(FREE_OPTIONS, STRING)
            // the texts that tickets have become options
            FREE_OPTIONS -> setOf(PRE_SELECTED_OPTIONS, STRING)
            STRING -> emptySet()
        }

    /** The options a field needs after it was converted from this type to one with options */
    val optionsAfterConversion get() = if (this == BOOLEAN) listOf("true", "false") else emptyList()

    /**
     * The one way to store what the user entered, so equal values are never a conflict. Returns null if it doesn't fit
     * the type. An empty value fits every type. Whether an option exists is up to [Field.accepts].
     */
    fun normalize(input: String): String? {
        val text = input.trim()
        if (text.isEmpty() && this != STRING) return ""
        return when (this) {
            INT -> plainDigits(text).takeIf(intPattern::matches)?.toLongOrNull()?.toString()
            FLOAT -> plainDigits(text).takeIf { !thousands.matches(it) }?.replace(',', '.')?.takeIf(floatPattern::matches)?.let(::shortest)
            STRING -> cleanText(input)
            BOOLEAN -> text.takeIf { it == "true" || it == "false" }
            DATE -> text.takeIf(::isDate)
            PRE_SELECTED_OPTIONS, FREE_OPTIONS -> cleanText(text).takeIf { '\n' !in it }
        }
    }

    fun isValid(stored: String) = normalize(stored) == stored

    companion object {
        private val intPattern = Regex("[+-]?[0-9]+")
        private val floatPattern = Regex("[+-]?[0-9]{1,30}([.][0-9]{1,30})?")

        /** "1,000" is one thousand for some people and 1 for others, so it's refused. "0,125" can only be a decimal number. */
        private val thousands = Regex("[+-]?[1-9][0-9]{0,2},[0-9]{3}")
        private val datePattern = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")

        fun of(id: String) = entries.firstOrNull { it.id == id }

        /** Keyboards of some languages enter other digits than 0 to 9 */
        private fun plainDigits(text: String) =
            text.map { if (it.isDigit()) Character.digit(it, 10).digitToChar() else it }.joinToString("")

        private fun shortest(number: String) = BigDecimal(number).stripTrailingZeros().toPlainString()

        private fun isDate(text: String) = datePattern.matches(text) && try {
            LocalDate.parse(text)
            true
        } catch (_: DateTimeException) {
            false
        }
    }
}

data class FieldOption(val text: String, val hidden: Boolean) {
    companion object {
        /** Made from the text, so users who add the same option at the same time create the same file */
        fun idOf(text: String) = sha256(text).take(16)
    }
}

/** A field that was added to some types of tickets */
class Field(val id: String, folder: Folder) {
    val name = folder.value(RepoPaths.NAME)

    /** Null if this version of the app doesn't know the type */
    val type = FieldType.of(folder.value(RepoPaths.TYPE))
    val position = folder.value(RepoPaths.POSITION).toIntOrNull() ?: 0
    val hidden = folder.flag(RepoPaths.HIDDEN)
    val usedBy: Set<TicketType> = folder.folder(RepoPaths.USED_BY).let { used -> TicketType.entries.filterTo(mutableSetOf()) { used.flag(it.id) } }
    val options: List<FieldOption> = folder.folder(RepoPaths.OPTIONS).folders.values
        .map { FieldOption(it.value(RepoPaths.TEXT), it.flag(RepoPaths.HIDDEN)) }
        .filter { it.text.isNotEmpty() }
        .sortedBy { it.text.lowercase() }

    /** Whether a ticket may get this value. [current] is what it has now, and stays allowed if its option was hidden. */
    fun accepts(stored: String, current: String = ""): Boolean = when {
        stored == current || stored.isEmpty() -> true
        type == null || !type.isValid(stored) -> false
        type == FieldType.PRE_SELECTED_OPTIONS -> options.any { it.text == stored && !it.hidden }
        else -> true
    }
}
