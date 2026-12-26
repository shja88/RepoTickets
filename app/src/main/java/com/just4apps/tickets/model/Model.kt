package com.just4apps.tickets.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/** Names of the fields in the JSON files */
object F {
    /** Set once when a ticket is created, to recognize it when creating it is tried again */
    const val ID = "id"
    const val TITLE = "title"
    const val DESCRIPTION = "description"
    const val TYPE = "type"
    const val STATUS = "status"
    const val PRIORITY = "priority"
    const val ASSIGNEE = "assignee"
    const val REPORTER = "reporter"
    const val LABELS = "labels"
    const val DUE_DATE = "dueDate"
    const val POINTS = "points"
    const val PARENT = "parent"
    const val SPRINT = "sprint"
    const val ARCHIVED = "archived"
    const val NAME = "name"
    const val STATUSES = "statuses"
    const val GOAL = "goal"
    const val START_DATE = "startDate"
    const val END_DATE = "endDate"
    const val STATE = "state"
    const val AUTHOR = "author"
    const val BODY = "body"
    const val CREATED_AT = "createdAt"
}

private val json = Json { prettyPrint = true }

fun parseDoc(text: String): JsonObject = json.parseToJsonElement(text).jsonObject
fun JsonObject.toFileText(): String = json.encodeToString(JsonElement.serializer(), this) + "\n"

fun JsonElement.asText(): String = (this as? JsonPrimitive)?.contentOrNull.orEmpty()
fun JsonObject.text(name: String): String = field(name).asText()
fun textValue(text: String?): JsonElement = if (text.isNullOrEmpty()) JsonNull else JsonPrimitive(text)

private val pointsPattern = Regex("\\d{1,6}([.,]\\d{1,4})?")

/** Accepts a decimal point or comma, and returns null for anything that isn't a plain number */
fun parsePoints(text: String): Double? = text.takeIf(pointsPattern::matches)?.replace(',', '.')?.toDouble()

fun flagValue(on: Boolean): JsonElement = if (on) JsonPrimitive(true) else JsonNull
fun stringsValue(items: Collection<String>): JsonElement =
    if (items.isEmpty()) JsonNull else JsonArray(items.toSortedSet().map(::JsonPrimitive))

fun docOf(vararg fields: Pair<String, JsonElement>): JsonObject =
    fields.fold(JsonObject(emptyMap())) { doc, (name, value) -> doc.with(name, value) }

enum class TicketType(val id: String) {
    EPIC("epic"), STORY("story"), TASK("task"), BUG("bug"), SUBTASK("subtask");

    /** Epics contain these, and these contain subtasks */
    val isStandard get() = this != EPIC && this != SUBTASK

    companion object {
        fun of(id: String) = entries.firstOrNull { it.id == id } ?: TASK
    }
}

enum class Priority(val id: String) {
    HIGHEST("highest"), HIGH("high"), MEDIUM("medium"), LOW("low"), LOWEST("lowest");

    companion object {
        fun of(id: String) = entries.firstOrNull { it.id == id } ?: MEDIUM
    }
}

enum class SprintState(val id: String) {
    PLANNED("planned"), ACTIVE("active"), COMPLETED("completed");

    companion object {
        fun of(id: String) = entries.firstOrNull { it.id == id } ?: PLANNED
    }
}

data class Status(val id: String, val name: String, val done: Boolean) {
    fun toJson() = docOf("id" to JsonPrimitive(id), "name" to JsonPrimitive(name), "done" to flagValue(done))
}

fun JsonElement.statuses(): List<Status> = (this as? JsonArray)?.mapNotNull { item ->
    (item as? JsonObject)?.let { Status(it.text("id"), it.text("name"), it.flag("done")) }
}.orEmpty()

fun List<Status>.toJson(): JsonElement = JsonArray(map { it.toJson() })

private fun JsonObject.flag(name: String) = (field(name) as? JsonPrimitive)?.booleanOrNull == true
private fun JsonObject.textOrNull(name: String) = text(name).ifEmpty { null }

data class Project(val key: String, val doc: JsonObject) {
    val name get() = doc.text(F.NAME)
    val statuses = doc.field(F.STATUSES).statuses()
    fun status(id: String) = statuses.firstOrNull { it.id == id }
}

data class Ticket(val key: String, val doc: JsonObject) {
    val project get() = key.substringBeforeLast('-')
    val number get() = key.substringAfterLast('-').toIntOrNull() ?: 0
    val title get() = doc.text(F.TITLE)
    val type get() = TicketType.of(doc.text(F.TYPE))
    val status get() = doc.text(F.STATUS)
    val priority get() = Priority.of(doc.text(F.PRIORITY))
    val assignee get() = doc.textOrNull(F.ASSIGNEE)
    val reporter get() = doc.textOrNull(F.REPORTER)
    val labels get() = doc.field(F.LABELS).strings()
    val dueDate get() = doc.textOrNull(F.DUE_DATE)
    val points get() = parsePoints(doc.text(F.POINTS))
    val parent get() = doc.textOrNull(F.PARENT)
    val sprint get() = doc.textOrNull(F.SPRINT)
    val archived get() = doc.flag(F.ARCHIVED)
}

data class Sprint(val id: String, val doc: JsonObject) {
    val name get() = doc.text(F.NAME)
    val goal get() = doc.text(F.GOAL)
    val startDate get() = doc.textOrNull(F.START_DATE)
    val endDate get() = doc.textOrNull(F.END_DATE)
    val state get() = SprintState.of(doc.text(F.STATE))
}

data class Comment(val id: String, val doc: JsonObject) {
    val author get() = doc.text(F.AUTHOR)
    val body get() = doc.text(F.BODY)
    val createdAt get() = doc.text(F.CREATED_AT)
}

/** Where everything is stored in the repository */
object Paths {
    /** Marks a repository as created by this app */
    const val MARKER = "git-tickets.json"

    fun project(key: String) = "projects/$key/project.json"
    fun ticket(key: String) = "projects/${key.substringBeforeLast('-')}/tickets/$key.json"
    fun sprint(project: String, id: String) = "projects/$project/sprints/$id.json"
    fun comments(ticket: String) = "projects/${ticket.substringBeforeLast('-')}/comments/$ticket/"
    fun comment(ticket: String, id: String) = "${comments(ticket)}$id.json"

    fun isData(path: String) = path.startsWith("projects/") && path.endsWith(".json")
    fun idOf(path: String) = path.substringAfterLast('/').removeSuffix(".json")

    /** The ticket a ticket file or comment file belongs to */
    fun ticketOf(path: String): String? {
        val parts = path.split('/')
        return when {
            isTicket(path) -> idOf(path)
            isComment(path) -> parts[3]
            else -> null
        }
    }

    fun isProject(path: String) = path.split('/').let { it.size == 3 && it[2] == "project.json" }
    fun isTicket(path: String) = path.split('/').let { it.size == 4 && it[2] == "tickets" }
    fun isSprint(path: String) = path.split('/').let { it.size == 4 && it[2] == "sprints" }
    fun isComment(path: String) = path.split('/').let { it.size == 5 && it[2] == "comments" }
}
