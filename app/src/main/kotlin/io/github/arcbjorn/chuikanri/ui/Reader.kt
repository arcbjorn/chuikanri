package io.github.arcbjorn.chuikanri.ui

import io.github.arcbjorn.chuikanri.core.model.Conversation
import io.github.arcbjorn.chuikanri.core.model.ConversationKind
import io.github.arcbjorn.chuikanri.core.model.Deadline
import io.github.arcbjorn.chuikanri.core.model.EvidenceRole
import io.github.arcbjorn.chuikanri.core.model.Identity
import io.github.arcbjorn.chuikanri.core.model.ItemKind
import io.github.arcbjorn.chuikanri.core.model.Origin
import io.github.arcbjorn.chuikanri.core.model.Owner
import io.github.arcbjorn.chuikanri.core.model.Priority
import io.github.arcbjorn.chuikanri.core.model.Status
import io.github.arcbjorn.chuikanri.core.rank.Decisions
import io.github.arcbjorn.chuikanri.core.rank.ItemOrder
import io.github.arcbjorn.chuikanri.core.rank.NoteCode
import io.github.arcbjorn.chuikanri.core.rank.ReasonCode
import io.github.arcbjorn.chuikanri.core.schedule.Coverage
import io.github.arcbjorn.chuikanri.core.schedule.CoverageInterval
import io.github.arcbjorn.chuikanri.core.schedule.Gap
import io.github.arcbjorn.chuikanri.core.schedule.Retention
import io.github.arcbjorn.chuikanri.model.StateNames
import io.github.arcbjorn.chuikanri.store.AppSettings
import io.github.arcbjorn.chuikanri.store.BriefRow
import io.github.arcbjorn.chuikanri.store.Counters
import io.github.arcbjorn.chuikanri.store.ItemWithEvidence
import io.github.arcbjorn.chuikanri.store.NamedCount
import io.github.arcbjorn.chuikanri.store.ObservationRow
import io.github.arcbjorn.chuikanri.store.Records
import io.github.arcbjorn.chuikanri.store.Records.Companion.deadline
import io.github.arcbjorn.chuikanri.store.Records.Companion.model
import io.github.arcbjorn.chuikanri.store.Records.Companion.noteList
import io.github.arcbjorn.chuikanri.store.Records.Companion.reasonList
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

data class ItemView(
    val id: String,
    val conversationId: String,
    val place: String,
    val workspace: String?,
    /** The workspace, but only when messages from more than one are kept. "#general" alone would be unclear then. */
    val apart: String?,
    val sender: String?,
    val kind: ItemKind,
    val owner: Owner,
    val priority: Priority,
    val rulePriority: Priority,
    val corrected: Boolean,
    val status: Status,
    val snoozedUntil: Instant?,
    val explanation: String?,
    val captured: String,
    val reading: String?,
    val readingBy: String?,
    val foundByModel: Boolean,
    val deadline: Deadline?,
    val reasons: List<String>,
    val notes: List<String>,
    val evidence: List<Cited>,
    /** What was written afterwards and could belong to it: "Sam wrote later: “caps lock, sorry”" */
    val later: List<String>,
    val lastAt: Instant,
    val arrivedAt: Instant,
    val blocked: Boolean,
    /** Some of its sources contradict or replace each other. */
    val conflicting: Boolean,
    /** Slack removed every notification behind it. */
    val withdrawn: Boolean,
    /** A later message says that it is settled or not wanted any more. */
    val over: Boolean,
) {
    data class Cited(val observationId: String, val role: EvidenceRole, val quote: String)

    /** The validated model wording reads better in a list. The captured words are always one tap away. */
    val title: String get() = reading ?: captured

    /** How many messages it rests on. */
    val sources: Int get() = evidence.count { it.role != EvidenceRole.LATER }
}

data class Today(
    val top: List<ItemView>,
    val reply: List<ItemView>,
    val changes: List<ItemView>,
    /** Other messages that the user wants to see: VIPs, critical channels and what they moved up themselves. */
    val chosen: List<ItemView>,
    val fyi: List<ItemView>,
    val closed: List<ItemView>,
    val observations: Int,
    val hidden: Int,
    val excluded: Int,
    /** The model gave no usable answer for them, so they only have the result of the rules. */
    val unread: Int,
    val from: Instant,
    val lastEvent: Instant?,
    val lastAnalysis: Instant?,
    val gaps: List<Gap>,
) {
    val openActions: Int get() = top.size + reply.size
}

data class MessageView(
    val id: String, val containerId: String, val conversationId: String, val sender: String, val place: String, val workspace: String?, val apart: String?, val text: String,
    val sentAt: Instant?, val capturedAt: Instant, val truncated: Boolean, val ambiguous: Boolean, val edited: Boolean, val source: String,
)

/** Turns stored rows into what a screen shows. Every flow applies retention again on a clock, not only on cleanup. */
@OptIn(ExperimentalCoroutinesApi::class)
class Reader(private val records: Records, private val settings: Flow<AppSettings>, private val clock: Clock, private val zone: () -> ZoneId) {
    private data class Tick(val now: Instant, val settings: AppSettings, val cutoff: Instant)

    private val clockTicks = flow {
        while (true) {
            emit(clock.instant())
            delay(30_000)
        }
    }

    private val ticks: Flow<Tick> = combine(clockTicks, settings) { now, s -> Tick(now, s, Retention.cutoff(now, s.retentionHours)) }

    val items: Flow<List<ItemView>> = ticks.flatMapLatest { t ->
        records.watch { items(t.cutoff) }.map { rows ->
            val several = severalWorkspaces(rows.map { it.conversation.model() })
            rows.map { view(it, t.now, several) }.sortedWith(order())
        }
    }.flowOn(Dispatchers.Default)

    val conversations: Flow<List<Conversation>> = ticks.flatMapLatest { t -> records.watch { conversations(t.cutoff) }.map { rows -> rows.map { it.model() } } }

    val briefs: Flow<List<BriefRow>> = ticks.flatMapLatest { t -> records.watch { briefs(t.cutoff) } }

    fun briefItems(id: Long): Flow<List<String>> = records.watch { briefItems(id) }

    private data class Facts(val observations: Int, val last: Instant?, val counts: List<NamedCount>, val gaps: List<Gap>, val analysis: Instant?)

    val today: Flow<Today> = ticks.flatMapLatest { t ->
        // The period starts when capture started, or at the retention limit when that is later.
        val from = maxOf(t.cutoff, t.settings.capture.since ?: t.cutoff)
        val facts = combine(
            records.watch { observationCount(t.cutoff, t.cutoff) }, records.watch { lastEvent(t.cutoff) }, records.watch { counts(t.cutoff) },
            records.watch { coverage() }, records.watch { states() },
        ) { count, last, counts, coverage, states ->
            Facts(
                count, last, counts,
                Coverage.gaps(coverage.map { CoverageInterval(it.start, it.end, it.endReason) }, from, t.now),
                states.firstOrNull { it.name == StateNames.LAST_ANALYSIS }?.let { Instant.ofEpochMilli(it.value) },
            )
        }
        combine(items, facts) { items, f -> today(items, f, from) }
    }.flowOn(Dispatchers.Default)

    private fun today(items: List<ItemView>, f: Facts, from: Instant): Today {
        val open = items.filter { it.status == Status.OPEN }
        val urgent = open.filter { it.priority <= Priority.P1 }
        val top = urgent.take(TOP)
        val reply = urgent.drop(TOP) + open.filter { it.priority == Priority.P2 && it.isAction }
        fun total(names: Set<String>) = f.counts.filter { it.name in names }.sumOf { it.total }
        return Today(
            top = top,
            reply = reply,
            changes = open.filter { it.priority == Priority.P2 && !it.isAction && it.kind != ItemKind.FYI },
            chosen = open.filter { it.priority == Priority.P2 && it.kind == ItemKind.FYI },
            fyi = open.filter { it.priority == Priority.P3 },
            closed = items.filter { it.status != Status.OPEN },
            observations = f.observations,
            hidden = total(setOf(Counters.HIDDEN, Counters.HIDDEN_ENTRY)),
            excluded = total(Counters.EXCLUDED),
            unread = total(setOf(Counters.UNREAD)),
            from = from, lastEvent = f.last, lastAnalysis = f.analysis, gaps = f.gaps,
        )
    }

    fun counts(since: Instant): Flow<Map<String, Int>> = records.watch { counts(since) }.map { list -> list.associate { it.name to it.total } }

    suspend fun messages(ids: List<String>, settings: AppSettings): List<MessageView> = records.unlessClosed(emptyList()) {
        val places = records.dao.allConversations().associate { it.id to it.model() }
        records.dao.observationsById(ids, Retention.cutoff(clock.instant(), settings.retentionHours))
            .sortedWith(compareBy({ it.eventAt }, { it.seq })).mapNotNull { row -> places[row.conversationId]?.let { message(row, it, severalWorkspaces(places.values)) } }
    }

    suspend fun conversationMessages(id: String, settings: AppSettings): List<MessageView> = records.unlessClosed(emptyList()) {
        val place = records.dao.allConversations().firstOrNull { it.id == id }?.model() ?: return@unlessClosed emptyList()
        records.dao.conversationObservations(id, Retention.cutoff(clock.instant(), settings.retentionHours)).sortedBy { it.eventAt }.map { message(it, place) }
    }

    private fun view(row: ItemWithEvidence, now: Instant, several: Boolean): ItemView {
        val item = row.item
        val decision = row.decision?.model()
        val effective = Decisions.effective(item.priority, item.newsAt, decision, now)
        val reasons = item.reasonList()
        val notes = item.noteList()
        return ItemView(
            id = item.id, conversationId = item.conversationId, place = place(row.conversation.model()), workspace = row.conversation.workspace, apart = if (several) workspaceName(row.conversation.model()) else null,
            sender = item.sender, kind = item.kind, owner = item.owner, priority = effective.priority, rulePriority = item.priority,
            corrected = decision?.priority != null, status = effective.status,
            snoozedUntil = decision?.snoozedUntil?.takeIf { effective.status == Status.SNOOZED },
            explanation = effective.explanation, captured = item.summary, reading = item.aiSummary, readingBy = item.aiModel,
            foundByModel = item.origin == Origin.MODEL, deadline = item.deadline(), reasons = reasons.map { it.text }, 
            // The reason already says it.
            notes = notes.filter { n -> n.code != NoteCode.LATER && (n.code != NoteCode.MAY_BE_SUPERSEDED || reasons.none { it.code == ReasonCode.WITHDRAWN }) }.map { it.text },
            later = notes.filter { it.code == NoteCode.LATER }.map { it.text },
            evidence = row.evidence.sortedBy { it.position }.map { ItemView.Cited(it.observationId, it.role, it.quote) },
            lastAt = item.lastAt, arrivedAt = item.arrivedAt, blocked = reasons.any { it.code == ReasonCode.BLOCKED || it.code == ReasonCode.BLOCKED_ON_YOU },
            conflicting = notes.any { it.code.conflicting }, withdrawn = notes.any { it.code == NoteCode.WITHDRAWN_BY_SLACK },
            // Whoever set the priority by hand knows better.
            over = decision?.priority == null && reasons.any { it.code == ReasonCode.SETTLED || it.code == ReasonCode.WITHDRAWN },
        )
    }

    private fun order() = ItemOrder.comparator<ItemView>({ it.priority }, { it.deadline }, { it.blocked }, { it.withdrawn }, { it.over }, { it.lastAt }, zone())

    companion object {
        const val TOP = 3

        /** "Sam in #infra" for channels, "Sam, direct message" for everything that is not a channel. */
        fun source(item: ItemView): String {
            val sender = item.sender
            val where = when {
                sender == null -> item.place
                item.place.startsWith("#") -> "$sender in ${item.place}"
                else -> "$sender, ${item.place.replaceFirstChar { it.lowercase() }}"
            }
            return listOfNotNull(where, item.apart).joinToString(", ")
        }

        fun severalWorkspaces(all: Collection<Conversation>) = all.distinctBy { it.partition }.size > 1
        fun workspaceName(c: Conversation) = c.workspace ?: "unknown workspace"

        val ItemView.isAction get() = kind == ItemKind.REQUEST || kind == ItemKind.BLOCKER

        fun place(c: Conversation): String = when {
            c.kind == ConversationKind.THREAD && c.channel != null -> "Thread in #${c.channel}"
            c.channel != null -> "#${c.channel}"
            c.kind == ConversationKind.DM -> "Direct message"
            c.kind == ConversationKind.GROUP_DM -> "Group: ${c.label}"
            c.label != null -> "${c.label} (type unknown)"
            else -> "Unknown conversation"
        }

        fun message(row: ObservationRow, c: Conversation, several: Boolean = false) = MessageView(
            id = row.id, containerId = row.containerId, conversationId = row.conversationId, sender = if (row.fromSelf) "You" else row.sender ?: "Unknown sender", place = place(c), workspace = c.workspace, apart = if (several) workspaceName(c) else null,
            text = row.text, sentAt = row.reportedAt, capturedAt = row.capturedAt, truncated = row.truncated, ambiguous = row.identity == Identity.AMBIGUOUS,
            edited = row.revisionOf != null, source = c.source,
        )
    }
}
