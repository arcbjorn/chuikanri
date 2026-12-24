package io.github.arcbjorn.chuikanri.core

import io.github.arcbjorn.chuikanri.core.capture.CaptureWindows
import io.github.arcbjorn.chuikanri.core.capture.KnownEntry
import io.github.arcbjorn.chuikanri.core.capture.NotificationSnapshot
import io.github.arcbjorn.chuikanri.core.capture.ParseOutcome
import io.github.arcbjorn.chuikanri.core.capture.Reconciled
import io.github.arcbjorn.chuikanri.core.capture.Reconciler
import io.github.arcbjorn.chuikanri.core.capture.SlackAdapter
import io.github.arcbjorn.chuikanri.core.capture.SnapshotMessage
import io.github.arcbjorn.chuikanri.core.model.Conversation
import io.github.arcbjorn.chuikanri.core.model.ConversationKind
import io.github.arcbjorn.chuikanri.core.model.Identity
import io.github.arcbjorn.chuikanri.core.model.Ids
import io.github.arcbjorn.chuikanri.core.model.IncidentRule
import io.github.arcbjorn.chuikanri.core.model.Observation
import io.github.arcbjorn.chuikanri.core.model.Profile
import io.github.arcbjorn.chuikanri.core.model.TimeSource
import io.github.arcbjorn.chuikanri.core.rank.DerivedItem
import io.github.arcbjorn.chuikanri.core.rank.ItemDeriver
import java.time.Instant
import java.time.ZoneId

val PARIS: ZoneId = ZoneId.of("Europe/Paris")
val T0: Instant = Instant.parse("2026-12-24T08:00:00Z")
val EPOCH: Instant = Instant.EPOCH

val PAGER = IncidentRule(
    id = "rule-1", name = "Payments on-call", trustedSenders = listOf("PagerBot"),
    channel = "payments-pages", workspace = "Acme", rotationTerms = listOf("payments-oncall"),
)
val PROFILE = Profile(aliases = listOf("Ada"), vips = listOf("Dana Fox"), criticalChannels = listOf("payments"), incidentRules = listOf(PAGER))

fun conversation(kind: ConversationKind, name: String, workspace: String? = "Acme") = Conversation(
    id = Ids.hash(kind.name, name, workspace), source = "slack", workspace = workspace, workspaceStatedByUser = false,
    kind = kind, channel = if (kind == ConversationKind.CHANNEL || kind == ConversationKind.THREAD) name else null, label = name,
)

val DM = conversation(ConversationKind.DM, "Sam Rivera")
val CHANNEL = conversation(ConversationKind.CHANNEL, "payments")
val PAGES = conversation(ConversationKind.CHANNEL, "payments-pages")

private var counter = 0

fun obs(
    text: String, c: Conversation = DM, sender: String? = "Sam Rivera", minute: Long = 0, self: Boolean = false,
    id: String = "o${++counter}", revisionOf: String? = null,
) = Observation(
    id = id, conversationId = c.id, containerId = "k-${c.id}", sender = if (self) null else sender, fromSelf = self, text = text,
    truncated = false, reportedAt = T0.plusSeconds(minute * 60), timeSource = TimeSource.MESSAGE,
    capturedAt = T0.plusSeconds(minute * 60 + 2), identity = Identity.STABLE, revisionOf = revisionOf,
)

fun derive(c: Conversation, vararg o: Observation, profile: Profile = PROFILE): List<DerivedItem> =
    ItemDeriver(profile, PARIS).derive(mapOf(c to o.toList()))

fun message(text: String, sender: String? = "Sam Rivera", minute: Long = 0, self: Boolean = false) =
    SnapshotMessage(sender, text, T0.plusSeconds(minute * 60), self)

fun snapshot(vararg m: SnapshotMessage, title: String = "Sam Rivera", group: Boolean = false, sub: String? = "Acme", key: String = "k1") =
    NotificationSnapshot(
        sourceId = "slack", key = key, groupKey = "g", shortcutId = null, postTime = T0.plusSeconds(600), whenTime = null,
        conversationTitle = title, isGroupConversation = group, subText = sub, messages = m.toList(),
    )

/** Replays snapshots of one container through the parser and the reconciler, as the live pipeline does. */
class Replay(private val windows: CaptureWindows = CaptureWindows.ALWAYS, private val cutoff: Instant = EPOCH) {
    private val reconciler = Reconciler("test-salt")
    private val adapter = SlackAdapter()
    private val known = HashMap<String, List<KnownEntry>>()
    val stored = LinkedHashMap<String, Observation>()
    var last: Reconciled? = null

    fun post(s: NotificationSnapshot, now: Instant = s.postTime): Replay {
        val parsed = adapter.parse(s, null) as ParseOutcome.Parsed
        val r = reconciler.reconcile(parsed.conversation.id, s.key, known[s.key].orEmpty(), parsed.entries, s.postTime, now, cutoff, windows)
        known[s.key] = r.window
        r.fresh.forEach { stored.putIfAbsent(it.id, it) }
        last = r
        return this
    }

    val texts get() = stored.values.map { it.text }
}

/** Milliseconds for [work]. On a busy computer one run says little, so when it takes longer than [limit] it gets two more chances. */
fun quickest(limit: Long, work: () -> Unit): Long = generateSequence {
    val start = System.nanoTime()
    work()
    (System.nanoTime() - start) / 1_000_000
}.take(3).fold(Long.MAX_VALUE) { best, millis -> minOf(best, millis).also { if (it < limit) return it } }
