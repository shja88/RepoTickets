package com.just4apps.tickets.repo

import com.just4apps.tickets.R
import com.just4apps.tickets.model.UserError

/** The two repositories. Only admins can write to [SETTINGS], and all users to [TICKETS]. */
enum class RepoKind(val id: String) { SETTINGS("settings"), TICKETS("tickets") }

/** Names of the files and folders. DESIGN.md shows them together. */
object RepoPaths {
    /** Marks a repository as created by this app. The files in the top folder have no hash line. */
    const val MARKER = "repo-tickets.txt"
    const val FORMAT_VERSION = 2

    /** Only in the settings repository, and has the address of the tickets repository. Regular users must not be able to change it. */
    const val TICKETS_REPOSITORY = "tickets-repository.txt"
    const val GIT_ATTRIBUTES = ".gitattributes"

    /** Git on Windows could otherwise change the line endings, and then the hashes would be wrong */
    const val GIT_ATTRIBUTES_CONTENT = "* -text\n"

    const val PROJECTS = "projects"
    const val TICKETS = "tickets"
    const val FIELDS = "fields"
    const val COLUMNS = "columns"
    const val SPRINTS = "sprints"
    const val COMMENTS = "comments"
    const val OPTIONS = "options"
    const val USED_BY = "used-by"

    const val CREATED = "created"
    const val NAME = "name"
    const val TYPE = "type"
    const val DESCRIPTION = "description"
    const val ASSIGNEE = "assignee"
    const val STATUS = "status"
    const val PARENT = "parent"
    const val SPRINT = "sprint"
    const val ACTIVE_SPRINT = "active-sprint"
    const val POSITION = "position"
    const val HIDDEN = "hidden"
    const val TEXT = "text"
    const val GOAL = "goal"
    const val START = "start"
    const val END = "end"
    const val COMPLETED = "completed"

    private val projectKey = Regex("[a-z][a-z0-9]{1,9}")
    private val ticketId = Regex("([a-z][a-z0-9]{1,9})-([1-9][0-9]{0,8})")

    /** Windows can't create folders with these names, so nobody there could clone the repository */
    private val reservedByWindows =
        setOf("con", "prn", "aux", "nul") + (0..9).flatMap { listOf("com$it", "lpt$it") }

    fun isProjectKey(text: String) = projectKey.matches(text) && text !in reservedByWindows
    fun isTicketId(text: String) = ticketId.matches(text)
    fun projectOf(ticket: String) = ticket.substringBeforeLast('-')
    fun numberOf(ticket: String) = ticket.substringAfterLast('-').toInt()

    fun project(key: String) = "$PROJECTS/$key"
    fun ticket(id: String) = "${project(projectOf(id))}/$TICKETS/$id"
    fun comment(ticket: String, name: CommentName) = "${ticket(ticket)}/$COMMENTS/$name"
    fun field(project: String, id: String) = "${project(project)}/$FIELDS/$id"
    fun option(project: String, field: String, text: String) = "${field(project, field)}/$OPTIONS/${FieldOption.idOf(text)}"
    fun column(project: String, id: String) = "${project(project)}/$COLUMNS/$id"
    fun sprint(project: String, id: String) = "${project(project)}/$SPRINTS/$id"

    /** The repository where the app reads and writes a file in [PROJECTS] */
    fun kindOf(path: String) = if (path.split('/', limit = 4).getOrNull(2) == TICKETS) RepoKind.TICKETS else RepoKind.SETTINGS

    private val ofProject = setOf(CREATED, NAME, ACTIVE_SPRINT)
    private val ofField = setOf(NAME, TYPE, POSITION, HIDDEN)
    private val ofOption = setOf(TEXT, HIDDEN)
    private val ofColumn = setOf(NAME, POSITION, HIDDEN)
    private val ofSprint = setOf(CREATED, NAME, GOAL, START, END, COMPLETED, HIDDEN)
    private val ofTicket = setOf(CREATED, TYPE, NAME, DESCRIPTION, ASSIGNEE, STATUS, PARENT, SPRINT)
    private val commentName = Regex("[0-9-]{10}T[0-9-]{8}[.][0-9]{3}Z_.+")

    /** Whether the app reads this file in [PROJECTS]. All others are ignored, because somebody may have added anything with Git. */
    fun isUsed(path: String, kind: RepoKind): Boolean {
        val parts = path.split('/').drop(1)
        val name = parts.last()
        if (!isProjectKey(parts[0]) || kindOf(path) != kind) return false
        return when (parts.getOrNull(1)) {
            TICKETS -> parts.size > 3 && isTicketId(parts[2]) && projectOf(parts[2]) == parts[0] && when (parts.size) {
                4 -> name in ofTicket
                5 -> parts[3] == FIELDS || parts[3] == COMMENTS && commentName.matches(name)
                else -> false
            }
            FIELDS -> when (parts.size) {
                4 -> name in ofField
                5 -> parts[3] == USED_BY && TicketType.of(name) != null
                6 -> parts[3] == OPTIONS && name in ofOption
                else -> false
            }
            COLUMNS -> parts.size == 4 && name in ofColumn
            SPRINTS -> parts.size == 4 && name in ofSprint
            else -> parts.size == 2 && name in ofProject
        }
    }

    /** The ticket a file belongs to, or its project */
    fun subjectOf(path: String): String {
        val parts = path.split('/')
        return if (parts.getOrNull(2) == TICKETS) parts[3] else parts[1]
    }

    /** In a tickets repository, [settings] is the full name of the settings repository it was created for */
    fun marker(kind: RepoKind, settings: String? = null) =
        "Created by the Repo Tickets app\nformat: $FORMAT_VERSION\ncontent: ${kind.id}\n" + settings?.let { "$SETTINGS_OF_MARKER: $it\n" }.orEmpty()

    /**
     * Only for creating the repositories, where it tells an interrupted setup from a repository that is in use. It's never
     * used to find the settings, because regular users can change it.
     */
    fun settingsOfMarker(marker: String): String? = valueInMarker(marker, SETTINGS_OF_MARKER)

    private const val SETTINGS_OF_MARKER = "settings"

    private fun valueInMarker(marker: String, name: String) = marker.lineSequence().firstOrNull { it.startsWith("$name:") }?.substringAfter(':')?.trim()

    /** Returns what a repository with this marker file is for. Throws if this version of the app can't use it. */
    fun kindOfMarker(marker: String): RepoKind {
        val format = valueInMarker(marker, "format")?.toIntOrNull() ?: throw UserError(R.string.error_repo_not_ours)
        if (format > FORMAT_VERSION) throw UserError(R.string.error_repo_newer)
        if (format < FORMAT_VERSION) throw UserError(R.string.error_repo_older)
        return RepoKind.entries.firstOrNull { it.id == valueInMarker(marker, "content") } ?: throw UserError(R.string.error_repo_not_ours)
    }
}

/** The files of a folder and its folders, with their hash lines checked */
class Folder(val path: String, val files: Map<String, HashedFile>, val folders: Map<String, Folder>) {
    /** A missing file and an empty value mean the same */
    fun value(name: String): String = files[name]?.value.orEmpty()
    fun valueOrNull(name: String): String? = value(name).ifEmpty { null }
    fun flag(name: String): Boolean = value(name) == YES
    fun folder(name: String): Folder = folders[name] ?: Folder("$path/$name", emptyMap(), emptyMap())

    /** Paths of the files in this folder and below whose hash is wrong */
    fun damaged(): List<String> =
        files.filterValues { !it.valid }.keys.map { "$path/$it" } + folders.values.flatMap { it.damaged() }

    companion object {
        const val YES = "yes"
        const val NO = "no"

        fun flagText(on: Boolean) = if (on) YES else NO

        /** [texts] maps paths to whole files including the hash line. Paths outside [path] are ignored. */
        fun of(path: String, texts: Map<String, String>): Folder {
            val inside = texts.filterKeys { it.startsWith("$path/") }.map { (file, text) -> file.removePrefix("$path/").split('/') to text }
            return build(path, inside)
        }

        /** [contents] maps the Git IDs of files to what is in them */
        fun of(path: String, tree: GitTree, contents: Map<String, HashedFile>): Folder = Folder(
            path,
            tree.files.mapNotNull { (name, file) -> contents[file.sha]?.let { name to it } }.toMap(),
            tree.folders.mapValues { (name, folder) -> of("$path/$name", folder, contents) },
        )

        private fun build(path: String, entries: List<Pair<List<String>, String>>): Folder {
            val (files, deeper) = entries.partition { it.first.size == 1 }
            return Folder(
                path,
                files.associate { (names, text) -> names.first() to HashedFile.decode(text) },
                deeper.groupBy({ it.first.first() }, { it.first.drop(1) to it.second }).mapValues { (name, below) -> build("$path/$name", below) },
            )
        }
    }
}
