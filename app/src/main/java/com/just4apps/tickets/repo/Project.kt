package com.just4apps.tickets.repo

/** The type of a ticket, which never changes */
enum class TicketType(val id: String) {
    MILESTONE("milestone"), TASK("task"), BUG("bug"), STEP("step");

    /** Steps follow the sprint of their parent, and milestones are not in sprints */
    val hasSprint get() = this == TASK || this == BUG
    val needsParent get() = this == STEP

    fun canContain(child: TicketType) = when (this) {
        MILESTONE -> child == TASK || child == BUG
        TASK, BUG -> child == STEP
        STEP -> false
    }

    companion object {
        fun of(id: String) = entries.firstOrNull { it.id == id }
    }
}

/** [parent] is the ID of another ticket. Parents never form a circle. */
class Ticket(val id: String, val type: TicketType, val parent: String?, private val folder: Folder) {
    val project = RepoPaths.projectOf(id)
    val number = RepoPaths.numberOf(id)
    val name = folder.value(RepoPaths.NAME)
    val description = folder.value(RepoPaths.DESCRIPTION)
    val assignee = folder.valueOrNull(RepoPaths.ASSIGNEE)

    /** ID of a column. [Project.columnOf] also works if that column doesn't exist. */
    val status = folder.value(RepoPaths.STATUS)

    val sprint = folder.valueOrNull(RepoPaths.SPRINT).takeIf { type.hasSprint }
    val created = Created.parse(folder.value(RepoPaths.CREATED))
    val comments: List<Comment> by lazy {
        folder.folder(RepoPaths.COMMENTS).files
            .mapNotNull { (name, file) -> CommentName.parse(name)?.let { Comment.parse(it, file) } }
            .sortedWith(compareBy({ it.name.time }, { it.name.user }))
    }

    /** The stored value of an added field, also if the field was removed or isn't used by this type anymore */
    fun valueOf(field: String): String = folder.folder(RepoPaths.FIELDS).value(field)

    /** Paths of the files whose hash is wrong */
    val damaged: List<String> by lazy { folder.damaged() }
}

/** A status that tickets can have */
data class Column(val id: String, val name: String, val position: Int, val hidden: Boolean) {
    /** Added columns are always open */
    val closed get() = id in CLOSED
    val canBeHidden get() = id !in ALWAYS_SHOWN

    companion object {
        const val TO_DO = "to-do"
        const val IN_PROGRESS = "in-progress"
        const val DONE = "done"
        const val WONT_DO = "wont-do"
        private val CLOSED = setOf(DONE, WONT_DO)
        private val ALWAYS_SHOWN = CLOSED + TO_DO

        val DEFAULTS = listOf(TO_DO to "To do", IN_PROGRESS to "In progress", DONE to "Done", WONT_DO to "Won't do")
            .mapIndexed { index, (id, name) -> Column(id, name, index, false) }
    }
}

class Sprint(val id: String, folder: Folder) {
    val name = folder.value(RepoPaths.NAME)
    val goal = folder.value(RepoPaths.GOAL)
    val start = folder.valueOrNull(RepoPaths.START)
    val end = folder.valueOrNull(RepoPaths.END)
    val completed = folder.flag(RepoPaths.COMPLETED)

    /** Removed by a user, who can restore it */
    val hidden = folder.flag(RepoPaths.HIDDEN)

    /** Planned or active, so tickets can be added */
    val isOpen get() = !completed && !hidden
    val created = Created.parse(folder.value(RepoPaths.CREATED))
}

class Project(val key: String, folder: Folder) {
    val name = folder.value(RepoPaths.NAME)
    val created = Created.parse(folder.value(RepoPaths.CREATED))

    /** In the order of the board. The default columns are always there, even if somebody deleted their files. */
    val columns: List<Column> = run {
        val stored = folder.folder(RepoPaths.COLUMNS).folders.map { (id, column) ->
            val default = Column.DEFAULTS.firstOrNull { it.id == id }
            Column(
                id,
                column.value(RepoPaths.NAME).ifEmpty { default?.name ?: id },
                column.value(RepoPaths.POSITION).toIntOrNull() ?: default?.position ?: 0,
                column.flag(RepoPaths.HIDDEN),
            )
        }
        (stored + Column.DEFAULTS.filter { default -> stored.none { it.id == default.id } })
            .map { if (it.canBeHidden) it else it.copy(hidden = false) }
            .sortedWith(compareBy({ it.position }, { it.id }))
    }
    val fields: List<Field> = folder.folder(RepoPaths.FIELDS).folders.map { (id, field) -> Field(id, field) }
        .sortedWith(compareBy({ it.position }, { it.id }))
    val sprints: List<Sprint> = folder.folder(RepoPaths.SPRINTS).folders.map { (id, sprint) -> Sprint(id, sprint) }
        .sortedWith(compareBy({ it.created.time }, { it.id }))

    /** Null if there is none, or if it was completed or removed */
    val activeSprint: Sprint? = folder.value(RepoPaths.ACTIVE_SPRINT).let { id -> sprints.firstOrNull { it.id == id && it.isOpen } }

    private val ticketFolders = folder.folder(RepoPaths.TICKETS).folders
        .filterKeys { RepoPaths.isTicketId(it) && RepoPaths.projectOf(it) == key }

    private val types = ticketFolders.mapValues { (_, ticket) -> TicketType.of(ticket.value(RepoPaths.TYPE)) }

    private val storedParents = ticketFolders.filterKeys { types[it] != TicketType.MILESTONE }
        .mapNotNull { (id, ticket) -> ticket.valueOrNull(RepoPaths.PARENT)?.let { id to it } }.toMap()

    val tickets: Map<String, Ticket> = ticketFolders
        .mapNotNull { (id, ticket) -> types[id]?.let { Ticket(id, it, parentOf(id), ticket) } }
        .sortedBy { it.number }.associateBy { it.id }

    /** Folders without a type this version of the app knows. They can't be shown. */
    val unreadable: List<String> = (ticketFolders.keys - tickets.keys).sortedBy(RepoPaths::numberOf)

    /**
     * Counts unreadable tickets too, so their number is never used again. A regular user can create a folder with the
     * highest possible number. Then this is the lowest free one, because the app couldn't read a ticket with a higher one.
     */
    val nextTicketId: String = "$key-${(ticketFolders.keys.maxOfOrNull(RepoPaths::numberOf) ?: 0) + 1}".takeIf(RepoPaths::isTicketId)
        ?: generateSequence(1) { it + 1 }.map { "$key-$it" }.first { it !in ticketFolders }

    private val children = tickets.values.groupBy { it.parent }

    /** Paths of the files of the project itself whose hash is wrong. Tickets have their own list. */
    val damaged: List<String> = folder.files.filterValues { !it.valid }.keys.map { "${folder.path}/$it" } +
        listOf(RepoPaths.COLUMNS, RepoPaths.FIELDS, RepoPaths.SPRINTS).flatMap { folder.folder(it).damaged() }

    fun isDamaged(sprint: Sprint): Boolean = damaged.any { it.startsWith("${RepoPaths.sprint(key, sprint.id)}/") }

    /**
     * Damaged files can have parents that form a circle. These don't count. A parent of a type that doesn't fit does,
     * because its type may be what is damaged.
     */
    private fun parentOf(ticket: String): String? {
        val seen = mutableSetOf<String>()
        var above = storedParents[ticket]
        while (above != null && above != ticket && seen.add(above)) above = storedParents[above]
        return storedParents[ticket].takeIf { above != ticket }
    }

    fun childrenOf(ticket: String): List<Ticket> = children[ticket].orEmpty()

    /** The column of a ticket. One that doesn't exist counts as "to-do", so no ticket disappears from the board. */
    fun columnOf(ticket: Ticket): Column = columns.firstOrNull { it.id == ticket.status } ?: columns.first { it.id == Column.TO_DO }

    fun isClosed(ticket: Ticket): Boolean = columnOf(ticket).closed

    /** The open tickets directly in this one, and the open ones in those */
    fun openInside(ticket: String): List<Ticket> =
        childrenOf(ticket).filter { !isClosed(it) }.flatMap { listOf(it) + openInside(it.id) }

    /** Steps follow their parent */
    fun sprintOf(ticket: Ticket): Sprint? {
        val id = if (ticket.type == TicketType.STEP) tickets[ticket.parent]?.sprint else ticket.sprint
        return sprints.firstOrNull { it.id == id }
    }

    /** Whether a task or bug belongs to the backlog: it's open, and has no sprint or one that was completed or removed */
    fun isUnplanned(ticket: Ticket): Boolean =
        ticket.type.hasSprint && !isClosed(ticket) && sprintOf(ticket).let { it == null || !it.isOpen }

    /** The columns of the board. A hidden one is still there while it has tasks or bugs. */
    val boardColumns: List<Column> by lazy {
        val used = tickets.values.filter { it.type.hasSprint }.map { columnOf(it).id }.toSet()
        columns.filter { !it.hidden || it.id in used }
    }

    /**
     * What to offer for a field with free options: the visible options of the admins, and other texts that tickets have.
     * Users can't add options, because these are in the settings repository. Texts that only differ in upper and lower case
     * are the same. The text of the ticket [except] doesn't count.
     */
    fun suggestionsFor(field: Field, except: String? = null): List<String> {
        val hidden = field.options.filter { it.hidden }.map { it.text.lowercase() }.toSet()
        val used = tickets.values.filter { it.id != except }.map { it.valueOf(field.id) }.filter { it.isNotEmpty() && FieldType.FREE_OPTIONS.isValid(it) && it.lowercase() !in hidden }
        return (field.options.filter { !it.hidden }.map { it.text } + used).distinctBy { it.lowercase() }.sortedBy { it.lowercase() }
    }

    /** The texts among [suggestionsFor] that no admin added */
    fun textsOnlyInTickets(field: Field): List<String> = suggestionsFor(field).filter { text -> field.options.none { it.text == text } }

    fun fieldsOf(type: TicketType): List<Field> = fields.filter { !it.hidden && type in it.usedBy }

    companion object {
        /** All projects in [texts], which maps paths to whole files including the hash line */
        fun all(texts: Map<String, String>): List<Project> {
            fun folder(kind: RepoKind) = Folder.of(RepoPaths.PROJECTS, texts.filterKeys { RepoPaths.kindOf(it) == kind })
            return all(folder(RepoKind.SETTINGS), folder(RepoKind.TICKETS))
        }

        /**
         * Puts the projects of both repositories together. Regular users can write anything to the tickets repository, so
         * only the tickets of projects that are in the settings repository are read from there.
         */
        fun all(settings: Folder, tickets: Folder): List<Project> = settings.folders.filterKeys(RepoPaths::isProjectKey).map { (key, folder) ->
            val ticketsOfProject = tickets.folder(key).folder(RepoPaths.TICKETS)
            Project(key, Folder(folder.path, folder.files, folder.folders + (RepoPaths.TICKETS to ticketsOfProject)))
        }.sortedBy { it.key }

        /** The files of a new project, as paths to values without the hash line */
        fun newFiles(key: String, name: String, created: Created): Map<String, String> = buildMap {
            val project = RepoPaths.project(key)
            put("$project/${RepoPaths.CREATED}", created.toValue())
            put("$project/${RepoPaths.NAME}", name)
            put("$project/${RepoPaths.ACTIVE_SPRINT}", "")
            for (column in Column.DEFAULTS) {
                val path = RepoPaths.column(key, column.id)
                put("$path/${RepoPaths.NAME}", column.name)
                put("$path/${RepoPaths.POSITION}", column.position.toString())
                put("$path/${RepoPaths.HIDDEN}", Folder.NO)
            }
        }
    }
}
