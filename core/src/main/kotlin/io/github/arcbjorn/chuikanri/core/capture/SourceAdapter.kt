package io.github.arcbjorn.chuikanri.core.capture

import io.github.arcbjorn.chuikanri.core.model.Conversation
import java.time.Instant

/** Content-free reasons, safe to count and show. */
enum class SkipReason {
    GROUP_SUMMARY, HIDDEN_PREVIEW, COUNT_ONLY, EMPTY, ONGOING, MALFORMED,
    NOTHING_IN_SCOPE, WORKSPACE_UNKNOWN, OUT_OF_SCOPE, BEFORE_CAPTURE, EXPIRED, QUEUE_FULL,
}

data class ParsedEntry(
    val sender: String?,
    val fromSelf: Boolean,
    val text: String,
    val reportedAt: Instant?,
    /** True when the time belongs to the message itself rather than to the notification. */
    val messageTime: Boolean,
    val truncated: Boolean,
    val claimedAt: Instant? = null,
)

sealed interface ParseOutcome {
    data class Parsed(
        val conversation: Conversation,
        val entries: List<ParsedEntry>,
        val hidden: Int = 0,
        val dropped: Int = 0,
    ) : ParseOutcome

    data class Skipped(val reason: SkipReason) : ParseOutcome
}

/** One implementation per notification source. Slack is the only one in v1. */
interface SourceAdapter {
    val sourceId: String
    fun parse(snapshot: NotificationSnapshot, onlyWorkspace: String?): ParseOutcome
}
