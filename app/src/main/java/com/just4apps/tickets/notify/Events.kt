package com.just4apps.tickets.notify

import com.just4apps.tickets.data.NotifyPrefs
import com.just4apps.tickets.model.Paths
import com.just4apps.tickets.model.Ticket
import kotlinx.serialization.json.JsonObject

enum class EventKind { ASSIGNED, CHANGED, COMMENTED, CREATED }

data class Event(val kind: EventKind, val ticket: String, val title: String, val author: String)

/** Decides which changes of one commit by somebody else the user wants to hear about */
object Events {
    /** [before] and [after] map paths to blob IDs, [load] reads a file by its blob ID */
    suspend fun of(
        before: Map<String, String>,
        after: Map<String, String>,
        author: String,
        me: String,
        prefs: NotifyPrefs,
        load: suspend (String) -> JsonObject?,
    ): List<Event> {
        suspend fun ticket(files: Map<String, String>, path: String) =
            files[path]?.let { load(it) }?.let { Ticket(Paths.idOf(path), it) }

        fun Ticket?.isMine() = this != null && (assignee.equals(me, true) || reporter.equals(me, true))

        val events = mutableListOf<Event>()
        for (path in after.keys.filter { before[it] != after[it] }.sorted()) {
            if (Paths.isTicket(path)) {
                val old = ticket(before, path)
                val new = ticket(after, path) ?: continue
                val kind = when {
                    prefs.assigned && new.assignee.equals(me, true) && !old?.assignee.equals(me, true) -> EventKind.ASSIGNED
                    path !in before -> EventKind.CREATED.takeIf { prefs.newTickets }
                    prefs.changes && (old.isMine() || new.isMine()) -> EventKind.CHANGED
                    else -> null
                } ?: continue
                events += Event(kind, new.key, new.title, author)
            } else if (prefs.comments && Paths.isComment(path) && path !in before) {
                val ticket = ticket(after, Paths.ticket(Paths.ticketOf(path)!!))
                if (ticket != null && ticket.isMine()) events += Event(EventKind.COMMENTED, ticket.key, ticket.title, author)
            }
        }
        return events
    }
}
