package io.github.arcbjorn.chuikanri.core.capture

import io.github.arcbjorn.chuikanri.core.model.ConversationKind

/**
 * Which fields a notification had, never what was in them. Counting these shows how Slack really fills
 * its notifications, and the counts can be passed on without passing on a message.
 */
enum class Shape {
    NOTIFICATION, WORKSPACE_NAMED, PLACE_CLEAR, SENDERS_NAMED, MESSAGES_LISTED, MESSAGES_TIMED;

    val counter: String get() = "SHAPE_$name"

    companion object {
        fun of(snapshot: NotificationSnapshot, parsed: ParseOutcome.Parsed): Set<Shape> = buildSet {
            add(NOTIFICATION)
            val c = parsed.conversation
            if (c.workspace != null && !c.workspaceStatedByUser) add(WORKSPACE_NAMED)
            if (c.kind != ConversationKind.UNKNOWN) add(PLACE_CLEAR)
            if (parsed.entries.all { it.fromSelf || it.sender != null }) add(SENDERS_NAMED)
            if (snapshot.messages.isNotEmpty()) add(MESSAGES_LISTED)
            if (parsed.entries.all { it.messageTime }) add(MESSAGES_TIMED)
        }
    }
}
