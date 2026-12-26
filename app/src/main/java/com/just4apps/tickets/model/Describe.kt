package com.just4apps.tickets.model

import kotlinx.serialization.json.JsonObject

/**
 * Writes the commit messages, which are also the ticket history shown in the app.
 * They are part of the repository, so they are always in English.
 */
object Describe {
    private val names = linkedMapOf(
        F.TITLE to "Title", F.NAME to "Name", F.DESCRIPTION to "Description", F.TYPE to "Type", F.STATUS to "Status",
        F.PRIORITY to "Priority", F.ASSIGNEE to "Assignee", F.LABELS to "Labels", F.DUE_DATE to "Due date",
        F.POINTS to "Story points", F.PARENT to "Parent", F.SPRINT to "Sprint", F.STATUSES to "Statuses",
        F.GOAL to "Goal", F.START_DATE to "Start date", F.END_DATE to "End date", F.STATE to "State",
    )
    private val otherTicket = Regex("^([A-Z][A-Z0-9]*-\\d+): ")

    fun changes(project: String, old: JsonObject, new: JsonObject, data: Snapshot): List<String> {
        val lines = names.mapNotNull { (field, name) ->
            if (old.field(field) == new.field(field)) return@mapNotNull null
            if (field == F.DESCRIPTION) return@mapNotNull "$name edited"
            "$name: ${show(project, field, old, data)} → ${show(project, field, new, data)}"
        }
        val archived = new.field(F.ARCHIVED)
        return if (archived == old.field(F.ARCHIVED)) lines
        else lines + if (archived.asText() == "true") "Archived" else "Restored"
    }

    fun message(subject: String, lines: List<String>): String =
        if (lines.isEmpty()) subject else subject + "\n\n" + lines.joinToString("\n")

    /** The part of a commit message that is about one ticket */
    fun historyLines(message: String, ticket: String): List<String> {
        val lines = message.lines().filter { it.isNotBlank() }
        val details = lines.drop(1).mapNotNull { line ->
            val key = otherTicket.find(line)?.groupValues?.get(1)
            when (key) {
                null -> line
                ticket -> line.removePrefix("$ticket: ")
                else -> null
            }
        }
        return details.ifEmpty { lines.take(1).map { it.removePrefix("$ticket: ") } }
    }

    private fun show(project: String, field: String, doc: JsonObject, data: Snapshot): String {
        val value = doc.field(field)
        val text = when (field) {
            F.LABELS -> value.strings().joinToString(", ")
            F.STATUSES -> value.statuses().joinToString(", ") { it.name }
            F.STATUS -> data.project(project)?.status(value.asText())?.name ?: value.asText()
            F.SPRINT -> data.sprintsOf(project).firstOrNull { it.id == value.asText() }?.name ?: value.asText()
            else -> value.asText()
        }.replace('\n', ' ')
        return if (text.length > 100) text.take(100) + "…" else text.ifEmpty { "none" }
    }
}
