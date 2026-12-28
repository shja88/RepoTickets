package com.just4apps.tickets.repo

import com.just4apps.tickets.model.field
import com.just4apps.tickets.model.text
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

enum class DraftKind(val id: String) {
    NEW_PROJECT("new-project"),
    PROJECT("project"),
    NEW_COLUMN("new-column"),
    COLUMN("column"),
    NEW_FIELD("new-field"),
    FIELD("field"),
    NEW_TICKET("new-ticket"),
    TICKET("ticket"),
    NEW_COMMENT("new-comment"),
    COMMENT("comment"),
    NEW_SPRINT("new-sprint"),
    SPRINT("sprint");

    /** Whether it's saved in the settings repository, where only admins can write */
    val isSetting get() = this !in setOf(NEW_TICKET, TICKET, NEW_COMMENT, COMMENT)
}

/**
 * What a user has entered but not saved yet. It has everything that is needed to go on after Android closed the app,
 * also in the middle of saving.
 */
data class Draft(
    val kind: DraftKind,
    /** Key of the project, or empty for a new one */
    val project: String,
    /** The ticket, sprint, column or field. Empty for a new one, but comments always have their ticket here. */
    val id: String = "",
    /** The name of the comment that is edited, or that the last attempt to save a new one used */
    val comment: String = "",
    val type: TicketType? = null,
    /** What the user changed, by the name of the file */
    val values: Map<String, String> = emptyMap(),
    /** [Version.blob] of the same files from when the form was opened */
    val base: Map<String, String> = emptyMap(),
    /** What the user had entered into fields that were refreshed because of a conflict */
    val previous: Map<String, String> = emptyMap(),
    /** For something new, so it's never created twice */
    val created: Created? = null,
    /** What the attempts to create it sent */
    val sent: List<Map<String, String>> = emptyList(),
) {
    /** Two drafts with the same key are the same one at different times */
    val key: String
        get() = listOf(kind.id, project, id, if (kind == DraftKind.COMMENT) comment else created?.id.orEmpty()).joinToString("/")

    fun toNewTicket() = NewTicket(project, requireNotNull(type), requireNotNull(created), sent)
    fun toNewItem() = NewItem(requireNotNull(created), sent)
    fun toNewComment() = NewComment(id, CommentName.parse(comment), sent.lastOrNull()?.get(RepoPaths.TEXT))

    fun toJson(): JsonObject = buildJsonObject {
        put("kind", kind.id)
        put("project", project)
        put("id", id)
        put("comment", comment)
        put("type", type?.id)
        put("values", values.toJson())
        put("base", base.toJson())
        put("previous", previous.toJson())
        put("created", created?.toValue())
        put("sent", JsonArray(sent.map { it.toJson() }))
    }

    companion object {
        /** [values] is what the form has now. The rest is taken from the object that saves it. */
        fun of(ticket: NewTicket, values: Map<String, String>) =
            Draft(DraftKind.NEW_TICKET, ticket.project, type = ticket.type, values = values, created = ticket.created, sent = ticket.sent.toList())

        fun of(item: NewItem, kind: DraftKind, project: String, values: Map<String, String>) =
            Draft(kind, project, values = values, created = item.created, sent = item.sent.toList())

        fun of(comment: NewComment, text: String) = Draft(
            DraftKind.NEW_COMMENT, RepoPaths.projectOf(comment.ticket), comment.ticket, comment.name?.toString().orEmpty(),
            values = mapOf(RepoPaths.TEXT to text), sent = listOfNotNull(comment.sent?.let { mapOf(RepoPaths.TEXT to it) }),
        )

        /** Returns null for what another version of the app stored and this one doesn't know */
        fun fromJson(json: JsonElement): Draft? {
            if (json !is JsonObject) return null
            return Draft(
                DraftKind.entries.firstOrNull { it.id == json.text("kind") } ?: return null,
                json.text("project"),
                json.text("id"),
                json.text("comment"),
                TicketType.entries.firstOrNull { it.id == json.text("type") },
                json.field("values").toTexts(),
                json.field("base").toTexts(),
                json.field("previous").toTexts(),
                json.text("created").ifEmpty { null }?.let(Created::parse),
                (json.field("sent") as? JsonArray).orEmpty().map { it.toTexts() },
            ).takeIf { it.isComplete }
        }

        /** The oldest change comes first */
        fun listToText(drafts: List<Draft>): String = JsonArray(drafts.map { it.toJson() }).toString()

        fun listFromText(text: String): List<Draft> {
            val json = try {
                Json.parseToJsonElement(text)
            } catch (_: IllegalArgumentException) {
                return emptyList()
            }
            return (json as? JsonArray).orEmpty().mapNotNull(::fromJson)
        }

        private fun Map<String, String>.toJson() = JsonObject(mapValues { JsonPrimitive(it.value) })
        private fun JsonElement?.toTexts() =
            (this as? JsonObject).orEmpty().mapNotNull { (name, value) -> (value as? JsonPrimitive)?.contentOrNull?.let { name to it } }.toMap()
    }

    private val isComplete
        get() = when (kind) {
            DraftKind.NEW_PROJECT, DraftKind.NEW_SPRINT, DraftKind.NEW_COLUMN, DraftKind.NEW_FIELD -> created != null
            DraftKind.PROJECT -> project.isNotEmpty()
            DraftKind.NEW_TICKET -> created != null && type != null
            DraftKind.TICKET, DraftKind.NEW_COMMENT, DraftKind.SPRINT, DraftKind.COLUMN, DraftKind.FIELD -> id.isNotEmpty()
            DraftKind.COMMENT -> id.isNotEmpty() && CommentName.parse(comment) != null
        }
}
