package com.just4apps.tickets.repo

import com.just4apps.tickets.R
import com.just4apps.tickets.model.UiText
import com.just4apps.tickets.model.UserError

/** Nothing was saved, because some values have a problem. [problems] maps paths to what is wrong, and [text] says it in general. */
class InvalidError(val problems: Map<String, UiText>, text: UiText = UiText(R.string.save_invalid)) : UserError(text)

/** What to do with the open tickets inside one that is being closed */
enum class ChildrenChoice {
    DONE, WONT_DO,

    /** Only for milestones, because a step can't be without a parent */
    UNLINK,
}

/**
 * What the user answered to [OpenChildrenQuestion] and [ClosedParentQuestion]. Each answer is for exactly the tickets
 * that the question showed. If these changed in the meantime, the question is asked again.
 */
class Answers(
    val children: ChildrenChoice? = null,
    val childrenShown: Set<String> = emptySet(),
    val reopen: Set<String> = emptySet(),
)

/** Nothing was saved yet, because the user has to decide what happens to the [open] tickets inside this one */
class OpenChildrenQuestion(val ticket: String, val open: List<Ticket>, val canUnlink: Boolean) :
    UserError(R.string.question_open_children, ticket, open.joinToString(", ") { it.id })

/** Nothing was saved yet, because an open ticket can't be in a closed one. The user can reopen [closed] or cancel. */
class ClosedParentQuestion(val closed: List<Ticket>) :
    UserError(R.string.question_closed_parent, closed.joinToString(", ") { it.id })

/** Works out what to write for a ticket. It always looks at the newest version. */
internal class TicketRules(private val newest: Version, private val project: Project, private val id: String, private val type: TicketType) {
    private val folder = RepoPaths.ticket(id)
    private val old = project.tickets[id]
    private val problems = mutableMapOf<String, UiText>()

    /** Files outside the ticket's folder */
    private val others = mutableMapOf<String, String>()

    /**
     * [values] and [base] map names of files in the ticket's folder to values, and to [Version.blob] as the user saw
     * them. Returns everything to write by path, or throws.
     */
    fun plan(values: Map<String, String>, base: Map<String, String>, answers: Answers): Map<String, String> {
        val all = if (old != null) values else NEW + (if (type.needsParent) mapOf(RepoPaths.PARENT to "") else emptyMap()) + values
        // what didn't change isn't checked, so an older problem never keeps the user from saving something else
        val clean = all.mapValues { (name, value) -> if (old != null && value == current(name)) value else check(name, value) }
        val own = clean.mapKeys { "$folder/${it.key}" }
        newest.requireNoConflicts(own, base.mapKeys { "$folder/${it.key}" })
        if (problems.isNotEmpty()) throw InvalidError(problems)
        checkHierarchy(clean, answers)
        return own + others
    }

    private fun current(name: String) = newest.file("$folder/$name")?.value.orEmpty()

    private fun problem(name: String, text: Int) {
        problems["$folder/$name"] = UiText(text)
    }

    /** Returns the value as it has to be stored */
    private fun check(name: String, value: String): String {
        when (name) {
            RepoPaths.NAME -> return oneLine(value).also { if (it.isEmpty()) problem(name, R.string.error_required) }
            RepoPaths.DESCRIPTION -> return cleanText(value)
            RepoPaths.ASSIGNEE -> return value.trim()
            RepoPaths.STATUS -> if (project.columns.none { it.id == value && !it.hidden }) problem(name, R.string.error_column_gone)
            RepoPaths.PARENT -> checkParent(value)
            RepoPaths.SPRINT -> {
                val open = project.sprints.any { it.id == value && it.isOpen }
                if (value.isNotEmpty() && !(type.hasSprint && open)) problem(name, R.string.error_sprint_over)
            }
            else -> {
                require(name.startsWith("${RepoPaths.FIELDS}/")) { "$name can't be changed" }
                return checkField(name, value)
            }
        }
        return value
    }

    private fun checkParent(parent: String) {
        if (parent.isEmpty()) {
            if (type.needsParent) problem(RepoPaths.PARENT, R.string.error_step_parent)
        } else if (project.tickets[parent]?.type?.canContain(type) != true) {
            problem(RepoPaths.PARENT, R.string.error_parent_type)
        }
    }

    private fun checkField(name: String, value: String): String {
        val field = project.fieldsOf(type).firstOrNull { it.id == name.substringAfter('/') }
        if (field == null) problem(name, R.string.error_field_gone)
        val fieldType = field?.type ?: return value.also { if (field != null) problem(name, R.string.error_field_newer) }
        val stored = fieldType.normalize(value)
        if (stored == null || fieldType != FieldType.FREE_OPTIONS && !field.accepts(stored, current(name))) {
            problem(name, fieldType.problem)
            return value
        }
        if (fieldType != FieldType.FREE_OPTIONS || stored.isEmpty()) return stored
        // "high" is the same as "High" that is there already, but not if that is what the user is correcting
        return project.suggestionsFor(field, except = id).firstOrNull { it.equals(stored, ignoreCase = true) } ?: stored
    }

    private fun checkHierarchy(values: Map<String, String>, answers: Answers) {
        val status = values[RepoPaths.STATUS] ?: current(RepoPaths.STATUS)
        val closed = project.columns.firstOrNull { it.id == status }?.closed == true
        val wasClosed = old != null && project.isClosed(old)

        if (closed && !wasClosed) {
            val open = project.openInside(id)
            if (open.isNotEmpty()) {
                val choice = answers.children
                val canUnlink = type == TicketType.MILESTONE
                if (choice == null || answers.childrenShown != open.map { it.id }.toSet() || choice == ChildrenChoice.UNLINK && !canUnlink) {
                    throw OpenChildrenQuestion(id, open, canUnlink)
                }
                for (child in open) when (choice) {
                    ChildrenChoice.DONE -> others["${RepoPaths.ticket(child.id)}/${RepoPaths.STATUS}"] = Column.DONE
                    ChildrenChoice.WONT_DO -> others["${RepoPaths.ticket(child.id)}/${RepoPaths.STATUS}"] = Column.WONT_DO
                    // the steps inside stay where they are
                    ChildrenChoice.UNLINK -> if (child.parent == id) others["${RepoPaths.ticket(child.id)}/${RepoPaths.PARENT}"] = ""
                }
            }
        }

        val parent = values[RepoPaths.PARENT] ?: old?.parent
        if (!closed && (old == null || wasClosed || parent.orEmpty() != old.parent.orEmpty())) {
            val closedParents = generateSequence(project.tickets[parent]) { project.tickets[it.parent] }.takeWhile(project::isClosed).toList()
            if (closedParents.isNotEmpty()) {
                if (answers.reopen != closedParents.map { it.id }.toSet()) throw ClosedParentQuestion(closedParents)
                for (ticket in closedParents) others["${RepoPaths.ticket(ticket.id)}/${RepoPaths.STATUS}"] = Column.TO_DO
            }
        }
    }

    companion object {
        /** What every new ticket needs */
        private val NEW = mapOf(RepoPaths.NAME to "", RepoPaths.STATUS to Column.TO_DO)

        fun oneLine(text: String) = cleanText(text).replace('\n', ' ').trim()

        /** Adds an option to a field, or shows it again if it isn't [hidden] */
        fun optionFiles(project: String, field: String, text: String, hidden: Boolean = false): Map<String, String> {
            val path = RepoPaths.option(project, field, text)
            return mapOf("$path/${RepoPaths.TEXT}" to text, "$path/${RepoPaths.HIDDEN}" to Folder.flagText(hidden))
        }

        private val FieldType.problem
            get() = when (this) {
                FieldType.INT -> R.string.error_int
                FieldType.FLOAT -> R.string.error_float
                FieldType.DATE -> R.string.error_date
                FieldType.BOOLEAN, FieldType.PRE_SELECTED_OPTIONS -> R.string.error_option
                FieldType.FREE_OPTIONS, FieldType.STRING -> R.string.error_one_line
            }
    }
}
