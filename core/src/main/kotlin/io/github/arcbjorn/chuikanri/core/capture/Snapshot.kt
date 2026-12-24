package io.github.arcbjorn.chuikanri.core.capture

import java.time.Instant

/** Upper bounds applied while copying out of a notification, before anything else looks at the text. */
object Limits {
    const val TEXT = 4_000
    const val TITLE = 200
    const val MESSAGES = 50
    const val LINES = 25
}

data class SnapshotMessage(
    val sender: String?,
    val text: String,
    val at: Instant?,
    val fromSelf: Boolean,
    val truncated: Boolean = false,
    /** A time in the future is not used, but it can still show that a message is from a pause, see [Reconciler]. */
    val claimedAt: Instant? = null,
)

/** A bounded, primitive copy of the notification fields we use. The raw Bundle is never kept. */
data class NotificationSnapshot(
    val sourceId: String,
    val key: String,
    val groupKey: String?,
    val shortcutId: String?,
    val postTime: Instant,
    val whenTime: Instant?,
    val isGroupSummary: Boolean = false,
    val isOngoing: Boolean = false,
    val conversationTitle: String? = null,
    val isGroupConversation: Boolean? = null,
    val title: String? = null,
    val text: String? = null,
    val bigText: String? = null,
    val lines: List<String> = emptyList(),
    val subText: String? = null,
    val messages: List<SnapshotMessage> = emptyList(),
    val droppedMessages: Int = 0,
    val truncated: Boolean = false,
) {
    /** Never print content, even by accident. */
    override fun toString(): String = "NotificationSnapshot(source=$sourceId, messages=${messages.size})"
}

data class Bounded(val value: String, val truncated: Boolean)

/** Cuts to [max] UTF-16 units without splitting a surrogate pair and drops NUL characters. */
fun CharSequence.bounded(max: Int): Bounded {
    val cut = if (length <= max) {
        this
    } else {
        val end = if (this[max - 1].isHighSurrogate()) max - 1 else max
        subSequence(0, end)
    }
    return Bounded(cut.toString().replace("\u0000", ""), length > max)
}
