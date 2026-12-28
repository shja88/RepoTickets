package com.just4apps.tickets.repo

import com.just4apps.tickets.R
import com.just4apps.tickets.model.UiText
import com.just4apps.tickets.model.UserError
import kotlinx.coroutines.CancellationException
import java.time.DateTimeException
import java.time.LocalDate

/** There was a field with this name. The user can restore it with its values, or add a new one. */
class RemovedFieldQuestion(val removed: Field) : UserError(R.string.question_removed_field, removed.name)

/** The open tickets were moved, but the sprint wasn't completed because of the [cause]. Trying again is safe. */
class HalfCompletedError(override val cause: Exception) : UserError(R.string.error_sprint_half_completed)

/** A project, column, added field or sprint that a user is creating, kept like [NewTicket] */
class NewItem(val created: Created, sent: List<Map<String, String>> = emptyList()) {
    val id get() = created.id
    internal val sent = sent.toMutableList()

    /** See [NewTicket.beforeSending] */
    var beforeSending: () -> Unit = {}

    /** Has to be called with the values of each attempt, after they were checked */
    internal fun sending(values: Map<String, String>) {
        if (sent.lastOrNull() != values) sent += values
        beforeSending()
    }

    /**
     * What is left to save if an earlier attempt worked after all. What the user entered the same way each time was
     * saved then, so if it's different now, somebody else changed it later and that stays.
     */
    internal fun changesSince(newest: Version, path: String, values: Map<String, String>): Map<String, String> {
        val changed = values.filter { (name, value) -> sent.isEmpty() || sent.any { it[name].orEmpty() != value } }
        val base = baseOfRetry(newest, path, changed.keys, sent).mapKeys { "$path/${it.key}" }
        return changed.mapKeys { "$path/${it.key}" }.also { newest.requireNoConflicts(it, base) }
    }
}

/**
 * What admins can change in a project: its name, columns, added fields and sprints. Nothing is ever deleted.
 *
 * Functions with a `base` are for forms. It has [Version.blob] of the values as they were when the form was opened, by
 * the same names as `values`. Functions with `seen` get the version that the user was looking at.
 */
class ProjectTracker(private val repository: Repository, val key: String) {
    private val folder = RepoPaths.project(key)

    private suspend fun save(what: String, prepare: (Version, Project) -> Map<String, String>): Version = repository.save { newest ->
        Change(prepare(newest, newest.project(key) ?: throw UserError(R.string.error_gone)), "$key: $what")
    }

    /** Checks for conflicts before anything else, because the user has to look at the newest values first */
    private fun checked(newest: Version, path: String, values: Map<String, String>, base: Map<String, String>): Map<String, String> {
        require(base.keys.containsAll(values.keys)) { "Without the base, conflicts would not be noticed" }
        return values.mapKeys { "$path/${it.key}" }.also { newest.requireNoConflicts(it, base.mapKeys { (name, _) -> "$path/$name" }) }
    }

    private fun name(path: String, name: String, used: List<String>): String {
        val clean = TicketRules.oneLine(name)
        val problem = when {
            clean.isEmpty() -> UiText(R.string.error_required)
            used.any { it.equals(clean, ignoreCase = true) } -> UiText(R.string.error_name_used, clean)
            else -> return clean
        }
        throw InvalidError(mapOf("$path/${RepoPaths.NAME}" to problem))
    }

    suspend fun rename(name: String, base: String) = save("Change name") { newest, _ ->
        checked(newest, folder, mapOf(RepoPaths.NAME to name(folder, name, emptyList())), mapOf(RepoPaths.NAME to base))
    }

    // Columns

    /** The new column is the last open one. Trying again with the same [draft] is safe. */
    suspend fun addColumn(draft: NewItem, name: String) = save("Add column") { newest, project ->
        val path = RepoPaths.column(key, draft.id)
        val others = project.columns.filter { it.id != draft.id }
        val clean = name(path, name, others.filter { !it.hidden }.map { it.name })
        val values = mapOf(RepoPaths.NAME to clean, RepoPaths.HIDDEN to Folder.NO)
        create(newest, path, draft, values, exists = others.size < project.columns.size) {
            val ids = others.map { it.id }.toMutableList()
            ids.add(others.indexOfLast { !it.closed } + 1, draft.id)
            positions(RepoPaths.COLUMNS, ids)
        }
    }

    /** [more] has what else a new one needs, by path */
    private fun create(
        newest: Version, path: String, draft: NewItem, values: Map<String, String>, exists: Boolean, more: () -> Map<String, String>,
    ): Map<String, String> {
        val files = if (exists) draft.changesSince(newest, path, values) else values.mapKeys { "$path/${it.key}" } + more()
        draft.sending(values)
        return files
    }

    suspend fun renameColumn(id: String, name: String, base: String) = save("Rename column") { newest, project ->
        val path = RepoPaths.column(key, id)
        val clean = name(path, name, project.columns.filter { it.id != id && !it.hidden }.map { it.name })
        checked(newest, path, mapOf(RepoPaths.NAME to clean), mapOf(RepoPaths.NAME to base))
    }

    /** Tickets stay in a hidden column, but it can't be chosen anymore */
    suspend fun hideColumn(id: String, hidden: Boolean, seen: Version) = save(if (hidden) "Hide column" else "Show column") { newest, project ->
        val column = project.columns.firstOrNull { it.id == id } ?: throw UserError(R.string.error_gone)
        if (hidden && !column.canBeHidden) throw UserError(R.string.error_column_needed, column.name)
        val path = RepoPaths.column(key, id)
        if (!hidden) name(path, column.name, project.columns.filter { it.id != id && !it.hidden }.map { it.name })
        hide(newest, path, hidden, seen)
    }

    suspend fun orderColumns(ids: List<String>, seen: Version) = save("Reorder columns") { newest, project ->
        order(newest, RepoPaths.COLUMNS, ids, project.columns.map { it.id }, seen)
    }

    // Added fields

    /**
     * Throws [RemovedFieldQuestion] if a removed field had this name, unless [evenIfRemoved]. Trying again with the same
     * [draft] is safe.
     */
    suspend fun addField(
        draft: NewItem, name: String, type: FieldType, usedBy: Set<TicketType>, options: List<String> = emptyList(), evenIfRemoved: Boolean = false,
    ) = save("Add field") { newest, project ->
        val path = RepoPaths.field(key, draft.id)
        val others = project.fields.filter { it.id != draft.id }
        val clean = name(path, name, others.filter { !it.hidden }.map { it.name })
        others.firstOrNull { it.hidden && it.name.equals(clean, ignoreCase = true) }?.let { if (!evenIfRemoved) throw RemovedFieldQuestion(it) }
        if (usedBy.isEmpty()) throw UserError(R.string.error_used_by)
        val values = buildMap {
            put(RepoPaths.NAME, clean)
            put(RepoPaths.TYPE, type.id)
            put(RepoPaths.HIDDEN, Folder.NO)
            for (ticketType in TicketType.entries) put("${RepoPaths.USED_BY}/${ticketType.id}", Folder.flagText(ticketType in usedBy))
            if (type.hasOptions) for (option in options) putAll(TicketRules.optionFiles(key, draft.id, optionText(option)).mapKeys { it.key.removePrefix("$path/") })
        }
        create(newest, path, draft, values, exists = others.size < project.fields.size) {
            mapOf("$path/${RepoPaths.POSITION}" to "${(others.maxOfOrNull { it.position } ?: -1) + 1}")
        }
    }

    /** [values] can have the name and whether each type of ticket uses the field, as `used-by/bug` */
    suspend fun saveField(id: String, values: Map<String, String>, base: Map<String, String>) = save("Change field") { newest, project ->
        val field = field(project, id)
        val path = RepoPaths.field(key, id)
        val clean = values.mapValues { (file, value) ->
            require(file == RepoPaths.NAME || TicketType.entries.any { file == "${RepoPaths.USED_BY}/${it.id}" }) { "$file can't be changed" }
            if (file != RepoPaths.NAME || value == field.name) value
            else name(path, value, project.fields.filter { it.id != id && !it.hidden }.map { it.name })
        }
        checked(newest, path, clean, base).also {
            val used = TicketType.entries.any { type -> clean["${RepoPaths.USED_BY}/${type.id}"]?.let { it == Folder.YES } ?: (type in field.usedBy) }
            if (!used) throw UserError(R.string.error_used_by)
        }
    }

    /** Removes a field from the app or restores it. The tickets keep its values. */
    suspend fun hideField(id: String, hidden: Boolean, seen: Version) = save(if (hidden) "Remove field" else "Restore field") { newest, project ->
        val path = RepoPaths.field(key, id)
        val field = field(project, id)
        if (!hidden) name(path, field.name, project.fields.filter { it.id != id && !it.hidden }.map { it.name })
        hide(newest, path, hidden, seen)
    }

    suspend fun orderFields(ids: List<String>, seen: Version) = save("Reorder fields") { newest, project ->
        order(newest, RepoPaths.FIELDS, ids, project.fields.map { it.id }, seen)
    }

    /** Only for the types in [FieldType.conversions], where no ticket has to be checked or changed */
    suspend fun convertField(id: String, to: FieldType, seen: Version) = save("Convert field") { newest, project ->
        val path = RepoPaths.field(key, id)
        val values = checked(newest, path, mapOf(RepoPaths.TYPE to to.id), mapOf(RepoPaths.TYPE to seen.blob("$path/${RepoPaths.TYPE}")))
        val from = field(project, id).type
        if (from == to) return@save emptyMap()
        if (from == null || to !in from.conversions) throw UserError(R.string.error_conversion)
        // what tickets have must stay valid
        val options = if (from == FieldType.FREE_OPTIONS) project.suggestionsFor(field(project, id)) else from.optionsAfterConversion
        options.takeIf { to.hasOptions }.orEmpty().fold(values) { all, option -> all + TicketRules.optionFiles(key, id, option) }
    }

    suspend fun addOption(field: String, text: String) = save("Add option") { _, project ->
        val clean = optionText(text)
        val known = field(project, field).also { if (it.type?.hasOptions != true) throw UserError(R.string.error_gone) }
        if (known.options.any { !it.hidden && it.text != clean && it.text.equals(clean, ignoreCase = true) }) throw UserError(R.string.error_name_used, clean)
        TicketRules.optionFiles(key, field, clean)
    }

    /**
     * Tickets keep a hidden option, but it can't be chosen anymore. A text that only tickets have can be hidden too, and
     * is copied to the settings for that.
     */
    suspend fun hideOption(field: String, text: String, hidden: Boolean, seen: Version) = save(if (hidden) "Hide option" else "Show option") { newest, project ->
        val known = field(project, field)
        val options = known.options
        if (options.none { it.text == text }) {
            if (!hidden || known.type != FieldType.FREE_OPTIONS || text !in project.textsOnlyInTickets(known)) throw UserError(R.string.error_gone)
            return@save TicketRules.optionFiles(key, field, text, hidden = true)
        }
        if (!hidden && options.any { !it.hidden && it.text != text && it.text.equals(text, ignoreCase = true) }) throw UserError(R.string.error_name_used, text)
        hide(newest, RepoPaths.option(key, field, text), hidden, seen)
    }

    // Sprints

    /** [values] can have the name, goal, start and end. Trying again with the same [draft] is safe. */
    suspend fun createSprint(draft: NewItem, values: Map<String, String>) = save("Create sprint") { newest, project ->
        val path = RepoPaths.sprint(key, draft.id)
        val existing = project.sprints.firstOrNull { it.id == draft.id }
        val clean = sprintValues(path, mapOf(RepoPaths.NAME to "") + values, existing)
        if (existing == null) {
            draft.sent += clean
            draft.beforeSending()
            clean.mapKeys { "$path/${it.key}" } + ("$path/${RepoPaths.CREATED}" to draft.created.toValue())
        } else {
            checked(newest, path, clean, baseOfRetry(newest, path, clean.keys, draft.sent))
        }
    }

    suspend fun saveSprint(id: String, values: Map<String, String>, base: Map<String, String>) = save("Change sprint") { newest, project ->
        val sprint = sprint(project, id)
        val path = RepoPaths.sprint(key, id)
        // conflicts first, a date of somebody else could be the problem
        checked(newest, path, values, base)
        checked(newest, path, sprintValues(path, values, sprint), base)
    }

    private fun sprintValues(path: String, values: Map<String, String>, current: Sprint?): Map<String, String> {
        val problems = mutableMapOf<String, UiText>()
        fun date(file: String, currentValue: String?): LocalDate? {
            val text = (values[file] ?: currentValue.orEmpty()).ifEmpty { return null }
            if (FieldType.DATE.isValid(text)) return LocalDate.parse(text)
            problems["$path/$file"] = UiText(R.string.error_date)
            return null
        }
        val clean = values.mapValues { (file, value) ->
            require(file in setOf(RepoPaths.NAME, RepoPaths.GOAL, RepoPaths.START, RepoPaths.END)) { "$file can't be changed" }
            when (file) {
                RepoPaths.NAME -> TicketRules.oneLine(value)
                RepoPaths.GOAL -> cleanText(value)
                else -> value
            }
        }
        if (clean[RepoPaths.NAME]?.isEmpty() == true) problems["$path/${RepoPaths.NAME}"] = UiText(R.string.error_required)
        val start = date(RepoPaths.START, current?.start)
        val end = date(RepoPaths.END, current?.end)
        if (start != null && end != null && end < start) problems["$path/${RepoPaths.END}"] = UiText(R.string.error_end_date)
        if (problems.isNotEmpty()) throw InvalidError(problems)
        return clean
    }

    suspend fun startSprint(id: String) = save("Start sprint") { _, project ->
        if (!sprint(project, id).isOpen) throw UserError(R.string.error_sprint_over)
        val active = project.activeSprint
        if (active != null && active.id != id) throw UserError(R.string.error_sprint_active, active.name)
        mapOf("$folder/${RepoPaths.ACTIVE_SPRINT}" to id)
    }

    /** The sprint is planned again and keeps its tickets */
    suspend fun stopSprint(id: String) = save("Stop sprint") { _, project ->
        if (!sprint(project, id).isOpen) throw UserError(R.string.error_sprint_changed)
        // an earlier attempt, or somebody else, may have done it already
        if (project.activeSprint?.id == id) mapOf("$folder/${RepoPaths.ACTIVE_SPRINT}" to "") else emptyMap()
    }

    /** A completed sprint is planned again. Tickets that were moved out of it stay where they are. */
    suspend fun reopenSprint(id: String) = save("Reopen sprint") { newest, project ->
        if (!sprint(project, id).completed) emptyMap()
        else mapOf("${RepoPaths.sprint(key, id)}/${RepoPaths.COMPLETED}" to Folder.NO) + withoutActive(newest, id)
    }

    /** Only planned sprints can be removed. The tickets aren't changed, so they are in the sprint again after restoring it. */
    suspend fun hideSprint(id: String, hidden: Boolean, seen: Version) = save(if (hidden) "Remove sprint" else "Restore sprint") { newest, project ->
        val sprint = sprint(project, id)
        // an earlier attempt, or somebody else, did it already, and the sprint may even be active again
        if (sprint.hidden == hidden) return@save emptyMap()
        if (hidden && sprint.completed) throw UserError(R.string.error_sprint_changed)
        if (hidden && project.activeSprint?.id == id) throw UserError(R.string.error_sprint_stop_first, sprint.name)
        hide(newest, RepoPaths.sprint(key, id), hidden, seen) + withoutActive(newest, id)
    }

    /** `active-sprint` can still name a sprint that isn't open, after a merge with Git. It must not become active by itself. */
    private fun withoutActive(newest: Version, id: String): Map<String, String> {
        val path = "$folder/${RepoPaths.ACTIVE_SPRINT}"
        return if (newest.file(path)?.value == id) mapOf(path to "") else emptyMap()
    }

    /**
     * Moves the open tasks and bugs to the planned sprint [target], or to the backlog if it's null. The tickets are in
     * another repository than the sprint, so these are two commits. If only the first one works, the sprint stays active,
     * and trying again does the rest.
     */
    suspend fun completeSprint(id: String, target: String?): Version {
        /** Returns false if an earlier attempt, or somebody else, did it already */
        fun isLeft(project: Project): Boolean {
            if (sprint(project, id).completed) return false
            if (project.activeSprint?.id != id) throw UserError(R.string.error_sprint_changed)
            if (target != null && (target == id || project.sprints.none { it.id == target && it.isOpen })) throw UserError(R.string.error_sprint_over)
            return true
        }

        var moved = false
        save("Move open tickets out of a sprint") { _, project ->
            if (!isLeft(project)) return@save emptyMap()
            project.tickets.values.filter { it.sprint == id && !project.isClosed(it) }
                .associate { "${RepoPaths.ticket(it.id)}/${RepoPaths.SPRINT}" to target.orEmpty() }.also { moved = it.isNotEmpty() }
        }
        return try {
            save("Complete sprint") { _, project ->
                if (!isLeft(project)) emptyMap()
                else mapOf("${RepoPaths.sprint(key, id)}/${RepoPaths.COMPLETED}" to Folder.YES, "$folder/${RepoPaths.ACTIVE_SPRINT}" to "")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw if (moved) HalfCompletedError(e) else e
        }
    }

    private fun sprint(project: Project, id: String) = project.sprints.firstOrNull { it.id == id } ?: throw UserError(R.string.error_gone)

    private fun field(project: Project, id: String) = project.fields.firstOrNull { it.id == id } ?: throw UserError(R.string.error_gone)

    private fun optionText(text: String) =
        FieldType.FREE_OPTIONS.normalize(text)?.ifEmpty { null } ?: throw UserError(R.string.error_one_line)

    private fun hide(newest: Version, path: String, hidden: Boolean, seen: Version) =
        checked(newest, path, mapOf(RepoPaths.HIDDEN to Folder.flagText(hidden)), mapOf(RepoPaths.HIDDEN to seen.blob("$path/${RepoPaths.HIDDEN}")))

    private fun positions(kind: String, ids: List<String>) =
        ids.withIndex().associate { (index, id) -> "$folder/$kind/$id/${RepoPaths.POSITION}" to "$index" }

    /** What was added since the user saw the list goes to the end. If somebody else reordered it, that's a conflict. */
    private fun order(newest: Version, kind: String, ids: List<String>, known: List<String>, seen: Version): Map<String, String> {
        val values = positions(kind, ids.filter { it in known } + (known - ids.toSet()))
        newest.requireNoConflicts(values, values.keys.associateWith(seen::blob))
        return values
    }
}

/**
 * The base for trying to create something again that is already there: what the earlier attempts sent. So only what the
 * user changed since then is saved, and changes by others stay.
 */
internal fun baseOfRetry(newest: Version, folder: String, names: Set<String>, sent: List<Map<String, String>>) = names.associateWith { name ->
    val blobs = sent.map { Version.blobOf(it[name].orEmpty()) }
    blobs.firstOrNull { it == newest.blob("$folder/$name") } ?: blobs.lastOrNull() ?: Version.EMPTY_BLOB
}
