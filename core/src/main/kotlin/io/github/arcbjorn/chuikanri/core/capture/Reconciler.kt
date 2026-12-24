package io.github.arcbjorn.chuikanri.core.capture

import io.github.arcbjorn.chuikanri.core.model.Identity
import io.github.arcbjorn.chuikanri.core.model.Ids
import io.github.arcbjorn.chuikanri.core.model.Observation
import io.github.arcbjorn.chuikanri.core.model.TimeSource
import io.github.arcbjorn.chuikanri.core.model.retentionAnchor
import kotlinx.serialization.Serializable
import java.time.Duration
import java.time.Instant

/**
 * What we remember about one message inside a notification. It holds hashes and times but no text, so it
 * can outlive an expired message and stop a repost from bringing that message back.
 */
@Serializable
data class KnownEntry(
    val observationId: String,
    val body: String,
    val author: String,
    val at: Long?,
    val messageTime: Boolean,
    val anchor: Long,
)

data class Reconciled(
    val window: List<KnownEntry>,
    val fresh: List<Observation>,
    /** Everything the notification shows right now, new or not. */
    val shown: List<String>,
    val expired: Int = 0,
    /** Messages from before consent or from a pause. Remembered as hashes, never stored as content. */
    val unauthorized: Int = 0,
)

/** The periods in which the user allowed capture. Pauses are gaps, and gaps are never filled in later. */
class CaptureWindows(private val intervals: List<Pair<Instant, Instant?>>) {
    fun contains(at: Instant): Boolean =
        intervals.any { (from, to) -> !at.isBefore(from) && (to == null || at.isBefore(to)) }

    companion object {
        val ALWAYS = CaptureWindows(listOf(Instant.EPOCH to null))
    }
}

/**
 * A notification is a container whose content changes over time. This compares its previous window with the
 * new one and returns only messages not seen before, keeping real repetitions apart from reposts.
 */
class Reconciler(private val salt: String) {

    fun reconcile(
        conversationId: String,
        containerId: String,
        known: List<KnownEntry>,
        entries: List<ParsedEntry>,
        postTime: Instant,
        now: Instant,
        cutoff: Instant,
        windows: CaptureWindows,
    ): Reconciled {
        val incoming = entries.map { Incoming(it, author(it), Ids.hash(salt, author(it), it.text)) }
        val matches = when {
            incoming.all { it.entry.messageTime } -> byTimestamp(known, incoming)
            else -> byOrder(known, incoming)
        }

        val seen = HashMap<String, Int>()
        val window = ArrayList<KnownEntry>()
        val fresh = ArrayList<Observation>()
        var expired = 0
        var unauthorized = 0
        // Several undated lines in a notification we have never seen may predate consent or a resume.
        val undatedBacklog = known.isEmpty() && incoming.count { it.entry.reportedAt == null } > 1
        incoming.forEachIndexed { index, item ->
            val match = matches[index]
            val e = item.entry
            // Two equal messages with the same timestamp in one snapshot are still two messages.
            val nth = seen.merge("${item.body}|${e.reportedAt}", 1, Int::plus)!!
            if (match.known != null) {
                window += match.known
                return@forEachIndexed
            }
            val id = if (e.messageTime) {
                Ids.hash("message", conversationId, item.author, e.reportedAt.toString(), e.text, nth.toString())
            } else {
                Ids.hash("ordered", containerId, item.body, e.reportedAt?.toString(), now.toString(), index.toString())
            }
            val anchor = retentionAnchor(e.reportedAt, now)
            window += KnownEntry(id, item.body, item.author, e.reportedAt?.toEpochMilli(), e.messageTime, anchor.toEpochMilli())
            // After the clock was set back, a message from a pause seems to come from the future.
            val allowed = windows.contains(e.reportedAt ?: postTime) && e.claimedAt?.let(windows::contains) != false
            if (!allowed || (undatedBacklog && e.reportedAt == null)) {
                unauthorized++
                return@forEachIndexed
            }
            if (anchor.isBefore(cutoff)) {
                expired++
                return@forEachIndexed
            }
            fresh += Observation(
                id = id,
                conversationId = conversationId,
                containerId = containerId,
                sender = e.sender,
                fromSelf = e.fromSelf,
                text = e.text,
                truncated = e.truncated,
                reportedAt = e.reportedAt,
                timeSource = when {
                    e.messageTime -> TimeSource.MESSAGE
                    e.reportedAt != null -> TimeSource.NOTIFICATION
                    else -> TimeSource.CAPTURE
                },
                capturedAt = now,
                identity = match.identity,
                revisionOf = match.revisionOf,
            )
        }
        // A shrinking window keeps its older hashes for as long as they could matter.
        val kept = window.mapTo(HashSet()) { it.observationId }
        val memory = known.filter { it.observationId !in kept && !Instant.ofEpochMilli(it.anchor).isBefore(cutoff.minus(MEMORY)) }
        return Reconciled((memory + window).takeLast(MAX_WINDOW), fresh, window.map { it.observationId }, expired, unauthorized)
    }

    private data class Incoming(val entry: ParsedEntry, val author: String, val body: String)

    private data class Match(
        val known: KnownEntry? = null,
        val identity: Identity = Identity.STABLE,
        val revisionOf: String? = null,
    )

    private fun author(e: ParsedEntry) = Ids.hash(salt, if (e.fromSelf) "self" else "other", e.sender)

    private fun byTimestamp(known: List<KnownEntry>, incoming: List<Incoming>): List<Match> {
        val left = known.toMutableList()
        val exact = incoming.map { item ->
            val at = item.entry.reportedAt!!.toEpochMilli()
            left.indexOfFirst { it.messageTime && it.at == at && it.body == item.body }
                .takeIf { it >= 0 }?.let { left.removeAt(it) }
        }
        if (exact.all { it == null } && incoming.size >= 2) {
            // Some apps stamp every message with "now" when they rebuild a notification.
            val overlap = overlap(known, incoming) { k, i -> k.body == i.body }
            if (overlap >= 2) {
                val tail = known.takeLast(overlap)
                return incoming.indices.map { i -> if (i < overlap) Match(tail[i]) else Match() }
            }
        }
        return incoming.mapIndexed { i, item ->
            if (exact[i] != null) return@mapIndexed Match(exact[i])
            val at = item.entry.reportedAt!!.toEpochMilli()
            // Same author and same timestamp but different text: most likely an edit. Both versions are kept.
            val edited = left.indexOfFirst { it.messageTime && it.at == at && it.author == item.author }
            if (edited >= 0) Match(revisionOf = left.removeAt(edited).observationId) else Match()
        }
    }

    private fun byOrder(known: List<KnownEntry>, incoming: List<Incoming>): List<Match> {
        fun same(k: KnownEntry, i: Incoming): Boolean {
            val at = i.entry.reportedAt?.toEpochMilli()
            return k.body == i.body && (k.at == null || at == null || k.at == at)
        }

        val overlap = overlap(known, incoming, ::same)
        if (overlap > 0) {
            val tail = known.takeLast(overlap)
            return incoming.indices.map { i -> if (i < overlap) Match(tail[i]) else Match(identity = Identity.ORDERED) }
        }
        // The new window may be an older slice of what we already know, for example after a deletion.
        for (start in 0..known.size - incoming.size) {
            if (incoming.indices.all { same(known[start + it], incoming[it]) }) {
                return incoming.indices.map { Match(known[start + it]) }
            }
        }
        return incoming.map { item ->
            val repeated = known.any { it.body == item.body }
            Match(identity = if (repeated) Identity.AMBIGUOUS else Identity.ORDERED)
        }
    }

    /** Longest suffix of [known] that equals a prefix of [incoming]. */
    private fun overlap(known: List<KnownEntry>, incoming: List<Incoming>, same: (KnownEntry, Incoming) -> Boolean): Int {
        for (size in minOf(known.size, incoming.size) downTo 1) {
            val offset = known.size - size
            if ((0 until size).all { same(known[offset + it], incoming[it]) }) return size
        }
        return 0
    }

    private companion object {
        const val MAX_WINDOW = 200
        val MEMORY: Duration = Duration.ofHours(72)
    }
}
