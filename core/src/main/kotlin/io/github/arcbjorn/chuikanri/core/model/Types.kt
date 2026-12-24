package io.github.arcbjorn.chuikanri.core.model

import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate

enum class ConversationKind { DM, GROUP_DM, CHANNEL, THREAD, UNKNOWN }

/** Where the event time of an observation came from. Only the first two are trusted to resolve deadlines. */
enum class TimeSource { MESSAGE, NOTIFICATION, CAPTURE }

/**
 * How sure we are that an observation is one distinct message.
 * STABLE: sender and message timestamp were reported. ORDERED: inferred from its position in a snapshot.
 * AMBIGUOUS: it could also be a repeated post of an earlier message.
 */
enum class Identity { STABLE, ORDERED, AMBIGUOUS }

data class Conversation(
    val id: String,
    val source: String,
    /** Workspace label from notification metadata or stated by the user. Never inferred from message text. */
    val workspace: String?,
    val workspaceStatedByUser: Boolean,
    val kind: ConversationKind,
    val channel: String?,
    val label: String?,
) {
    /**
     * Records from different partitions never share a search result group or a model context.
     * A conversation whose workspace is unknown is only ever grouped with itself.
     */
    val partition: String get() = workspace?.let { "ws:" + it.trim().lowercase() } ?: "conv:$id"
}

data class Observation(
    val id: String,
    val conversationId: String,
    val containerId: String,
    val sender: String?,
    val fromSelf: Boolean,
    val text: String,
    val truncated: Boolean,
    val reportedAt: Instant?,
    val timeSource: TimeSource,
    val capturedAt: Instant,
    val identity: Identity,
    val revisionOf: String? = null,
    /** When Slack took the notification back. It does that once a message was read on any device, and in other cases too. */
    val withdrawnAt: Instant? = null,
    /** The order in which messages were stored. Several can have the same time, above all when the notification names none. */
    val seq: Long = 0,
) {
    val eventAt: Instant get() = reportedAt ?: capturedAt

    /** Retention counts from the earliest credible time, so reposts never extend a record's life. */
    val anchorAt: Instant get() = retentionAnchor(reportedAt, capturedAt)
}

fun retentionAnchor(reportedAt: Instant?, capturedAt: Instant): Instant =
    if (reportedAt != null && reportedAt.isBefore(capturedAt)) reportedAt else capturedAt

enum class ItemKind { REQUEST, BLOCKER, INCIDENT, DECISION, PROPOSAL, CHANGE, RESOLUTION, FYI }

enum class Priority { P0, P1, P2, P3 }

enum class Owner { SELF, OTHER, UNCERTAIN, NONE }

enum class EvidenceRole {
    PRIMARY, SUPPORTING, FOLLOW_UP, RESOLUTION, CONFLICT, SUPERSEDES, CONTEXT,

    /** Was only written afterwards. Whether it has to do with the item is for the reader to say. */
    LATER,
}

data class Evidence(val observationId: String, val role: EvidenceRole, val quote: String)

enum class Origin { RULES, MODEL }

/** A deadline keeps its literal wording. A point in time or date is only set when it is unambiguous. */
data class Deadline(
    val literal: String,
    val at: Instant? = null,
    val date: LocalDate? = null,
    val unresolved: Unresolved? = null,
    val nearTerm: Boolean = false,
) {
    enum class Unresolved { NO_TIME_ZONE, AMBIGUOUS_ZONE, AMBIGUOUS_DATE, UNTRUSTED_SOURCE_TIME }
}

enum class Status { OPEN, DONE, SNOOZED, DISMISSED }

object Ids {
    /** Length-prefixed so that ("ab","c") and ("a","bc") never collide. */
    fun hash(vararg parts: String?): String {
        val digest = MessageDigest.getInstance("SHA-256")
        for (part in parts) {
            if (part == null) {
                digest.update(0)
            } else {
                val bytes = part.toByteArray(Charsets.UTF_8)
                digest.update(1)
                digest.update(bytes.size.toString().toByteArray())
                digest.update(':'.code.toByte())
                digest.update(bytes)
            }
        }
        return digest.digest().take(16).joinToString("") { "%02x".format(it) }
    }
}
