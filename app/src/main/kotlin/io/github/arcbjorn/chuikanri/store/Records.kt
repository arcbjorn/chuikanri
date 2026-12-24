package io.github.arcbjorn.chuikanri.store

import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import androidx.room.withTransaction
import io.github.arcbjorn.chuikanri.core.ask.Found
import io.github.arcbjorn.chuikanri.core.ask.LexicalSearch
import io.github.arcbjorn.chuikanri.core.ask.SearchFilter
import io.github.arcbjorn.chuikanri.core.capture.KnownEntry
import io.github.arcbjorn.chuikanri.core.capture.NotificationSnapshot
import io.github.arcbjorn.chuikanri.core.capture.ParseOutcome
import io.github.arcbjorn.chuikanri.core.capture.Reconciler
import io.github.arcbjorn.chuikanri.core.capture.ScopeFilter
import io.github.arcbjorn.chuikanri.core.capture.Shape
import io.github.arcbjorn.chuikanri.core.capture.SkipReason
import io.github.arcbjorn.chuikanri.core.capture.SourceAdapter
import io.github.arcbjorn.chuikanri.core.inference.Prompts
import io.github.arcbjorn.chuikanri.core.model.Conversation
import io.github.arcbjorn.chuikanri.core.model.Deadline
import io.github.arcbjorn.chuikanri.core.model.Evidence
import io.github.arcbjorn.chuikanri.core.model.Ids
import io.github.arcbjorn.chuikanri.core.model.Observation
import io.github.arcbjorn.chuikanri.core.model.Priority
import io.github.arcbjorn.chuikanri.core.model.Profile
import io.github.arcbjorn.chuikanri.core.model.Status
import io.github.arcbjorn.chuikanri.core.rank.Claim
import io.github.arcbjorn.chuikanri.core.rank.Decision
import io.github.arcbjorn.chuikanri.core.rank.Decisions
import io.github.arcbjorn.chuikanri.core.rank.DerivedItem
import io.github.arcbjorn.chuikanri.core.rank.ItemDeriver
import io.github.arcbjorn.chuikanri.core.rank.ItemIdentity
import io.github.arcbjorn.chuikanri.core.rank.Note
import io.github.arcbjorn.chuikanri.core.rank.Reason
import io.github.arcbjorn.chuikanri.core.schedule.BriefPlanner
import io.github.arcbjorn.chuikanri.core.schedule.BriefState
import io.github.arcbjorn.chuikanri.core.schedule.DueBrief
import io.github.arcbjorn.chuikanri.core.schedule.Retention
import io.github.arcbjorn.chuikanri.model.StateNames
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** Content-free counter names besides [SkipReason]. */
object Counters {
    const val STORED = "STORED"
    const val HIDDEN_ENTRY = "HIDDEN_ENTRY"
    const val DROPPED_ENTRY = "DROPPED_ENTRY"
    const val HIDDEN = "HIDDEN_PREVIEW"
    /** The model was asked about them and gave no usable answer, or they were too long to ask. */
    const val UNREAD = "MODEL_UNREAD"
    val EXCLUDED = setOf(SkipReason.WORKSPACE_UNKNOWN.name, SkipReason.OUT_OF_SCOPE.name, SkipReason.NOTHING_IN_SCOPE.name)
}

data class Ingested(val stored: Int, val skipped: SkipReason?, val conversationId: String? = null)

/**
 * All reading and writing of captured data. The live store and the demo use the same code on different
 * databases. Callers decide whether a write is still allowed, see [Store.write].
 *
 * The file [saved] exists while the settings in the database are what the user wants, see [distrust].
 * [build] differs between versions of the app, whose rules can differ as well.
 */
class Records(private val db: BriefDatabase, salt: String, private val saved: File? = null, private val build: Long = 0) {
    val dao: BriefDao = db.dao()
    private val reconciler = Reconciler(salt)
    private var deriver: Pair<Pair<Profile, ZoneId>, ItemDeriver>? = null

    private val attempted = HashSet<String>()

    private val held = MutableStateFlow<AppSettings?>(null)

    @Volatile private var closed = false

    /** Screens may still be reading at this moment. They see nothing more, instead of an error. */
    fun close() {
        closed = true
        db.close()
    }

    /** Watches a query until the database closes. */
    fun <T> watch(query: BriefDao.() -> Flow<T>): Flow<T> = flow { emitAll(dao.query()) }.catch { if (!closed) throw it }

    /** Runs [block], or returns [otherwise] when the database was closed before or meanwhile. */
    suspend fun <T> unlessClosed(otherwise: T, block: suspend () -> T): T =
        if (closed) otherwise else try {
            block()
        } catch (e: Exception) {
            // Closing also cancels running queries. That is not the same as the caller being cancelled.
            currentCoroutineContext().ensureActive()
            if (closed) otherwise else throw e
        }

    /**
     * SQLite ends a transaction itself when no space is left. Ending it once more then fails with an error that
     * says nothing about space, so the first one is kept.
     */
    private suspend fun <T> transaction(block: suspend () -> T): T {
        var full: SQLiteFullException? = null
        return try {
            db.withTransaction {
                try {
                    block()
                } catch (e: SQLiteFullException) {
                    full = e
                    throw e
                }
            }
        } catch (e: SQLiteException) {
            throw full ?: e
        }
    }

    // Capture

    suspend fun ingest(snapshot: NotificationSnapshot, adapter: SourceAdapter, settings: AppSettings, now: Instant): Ingested {
        val outcome = adapter.parse(snapshot, settings.scope.onlyWorkspace)
        if (outcome is ParseOutcome.Skipped) return skip(outcome.reason, now)
        outcome as ParseOutcome.Parsed
        val rejected = ScopeFilter.reject(settings.scope, outcome.conversation)
        val shape = Shape.of(snapshot, outcome)
        if (rejected != null) return transaction {
            // A missing workspace name is what these counts help to explain. Other scopes are left alone.
            if (rejected == SkipReason.WORKSPACE_UNKNOWN) shape.forEach { count(it.counter, 1, now) }
            skip(rejected, now)
        }

        return transaction {
            shape.forEach { count(it.counter, 1, now) }
            val containerId = containerId(snapshot.sourceId, snapshot.key)
            val known = dao.container(containerId)?.let { json.decodeFromString<List<KnownEntry>>(it.window) }.orEmpty()
            val cutoff = Retention.cutoff(now, settings.retentionHours)
            val result = reconciler.reconcile(
                outcome.conversation.id, containerId, known, outcome.entries, snapshot.postTime, now, cutoff, settings.capture.windows(),
            )
            dao.putContainer(ContainerRow(containerId, json.encodeToString(result.window), now))
            var stored = 0
            if (result.fresh.isNotEmpty()) {
                dao.insertConversation(outcome.conversation.row())
                stored = dao.insertObservations(result.fresh.map { it.row() }).count { it != -1L }
            }
            // Some apps update a notification by removing and posting it. What is on the screen was not withdrawn.
            val back = if (known.isEmpty()) 0 else dao.shownAgain(result.shown)
            count(Counters.STORED, stored, now)
            count(Counters.HIDDEN_ENTRY, outcome.hidden, now)
            count(Counters.DROPPED_ENTRY, outcome.dropped, now)
            count(SkipReason.EXPIRED.name, result.expired, now)
            count(SkipReason.BEFORE_CAPTURE.name, result.unauthorized, now)
            dao.touchCoverage(now)
            if (stored > 0 || back > 0) owe(listOf(outcome.conversation.partition))
            Ingested(stored, null, outcome.conversation.id)
        }
    }

    /** Remembers that the app itself removed its notification. */
    suspend fun withdraw(containerId: String, now: Instant) = transaction {
        dao.touchCoverage(now)
        if (dao.withdraw(containerId, now) > 0) owe(dao.partitionsOf(containerId))
    }

    private suspend fun skip(reason: SkipReason, now: Instant): Ingested {
        count(reason.name, 1, now)
        dao.touchCoverage(now)
        return Ingested(0, reason)
    }

    suspend fun count(name: String, by: Int, now: Instant) {
        if (by > 0) dao.count(now.truncatedTo(ChronoUnit.HOURS), name, by)
    }

    // Derivation

    /**
     * Messages are stored in one step and ranked in the next. The first leaves a note and the second removes it.
     * Without the note, a message would stay out of every list when the process ends or the phone is full in between.
     * The number in it counts attempts that never came to an end.
     */
    private suspend fun owe(partitions: Collection<String>) = partitions.forEach { dao.putState(StateRow(StateNames.OWED + it, 0)) }

    /**
     * The process may have ended after a page was ranked and before it was announced. Ranked once more, it is
     * announced after all, unless there is a note that it already was.
     */
    suspend fun rankPagesAgain(since: Instant) =
        owe(dao.partitionsWithIncidents(Priority.P0, since).filter { dao.state(StateNames.OWED + it) == null })

    /** The next message could be days away, and until then the user would see what the old rules or the old time zone made of it. */
    private suspend fun rankAllAgain(zone: ZoneId) {
        val now = build * 31 + zone.id.hashCode()
        if (dao.state(StateNames.RANKED_BY) == now) return
        // What is owed already keeps the count of its attempts.
        owe(dao.allConversations().map { it.partition }.distinct().filter { dao.state(StateNames.OWED + it) == null })
        dao.putState(StateRow(StateNames.RANKED_BY, now))
    }

    /** Ranks everything that has changed since it was last ranked, and returns the items of these workspaces. */
    suspend fun settle(now: Instant, zone: ZoneId): List<Pair<String, DerivedItem>> {
        held.value?.let { saveSettings(it) } ?: vouch()
        // As they are at this moment. An older version could bring back what the user has just excluded.
        val settings = settingsNow()
        if (dao.state(StateNames.NOT_APPLIED) != null) fitScope(settings)
        rankAllAgain(zone)
        return dao.owed().flatMap { row ->
            if (row.value >= MOST_ATTEMPTS && row.name !in attempted) {
                // Should a message ever end the process while it is ranked, it must not do so at every start.
                dao.clearState(row.name)
                emptyList()
            } else {
                // An attempt that failed but left the process alive, for example on a full phone, does not count.
                val ended = if (attempted.add(row.name)) row.value else maxOf(0, row.value - 1)
                dao.putState(row.copy(value = ended + 1))
                derive(row.name.removePrefix(StateNames.OWED), settings, now, zone).also { attempted -= row.name }
            }
        }
    }

    suspend fun settingsNow(): AppSettings = held.value ?: SettingsCodec.decode(dao.settingsNow())

    val settingsFlow: Flow<AppSettings> = combine(watch { settings() }, held) { saved, held -> held ?: SettingsCodec.decode(saved) }

    /** True while a change of the settings did not fit on the phone. It applies all the same and is saved by [settle]. */
    val unsaved: Flow<Boolean> = held.map { it != null }

    /**
     * Whoever pauses or narrows the scope on a full phone must not find out later that it had no effect. A change
     * that cannot be saved is kept in memory instead.
     */
    suspend fun saveSettings(new: AppSettings) = try {
        transaction {
            val old = SettingsCodec.decode(dao.settingsNow())
            dao.putSettings(SettingsRow(json = SettingsCodec.encode(new)))
            // These also have to reach what is already stored, see [settle].
            if (old.model.file != null && new.model.file == null) forgetClaims()
            if (old.scope != new.scope || old.profile != new.profile || old.retentionHours < new.retentionHours) dao.putState(StateRow(StateNames.NOT_APPLIED, 0))
        }
        held.value = null
        vouch()
    } catch (_: SQLiteFullException) {
        held.value = new
        val old = SettingsCodec.decode(dao.settingsNow())
        // Deleting works on a full phone, writing does not.
        if (old.capture != new.capture || old.scope != new.scope) saved?.delete()
        Unit
    }

    /** Without the file, a lost change would not be noticed later. So this is tried again until it is there. */
    private suspend fun vouch() {
        val file = saved ?: return
        if (held.value != null) return
        if (!file.exists() && !runCatching { file.createNewFile() }.getOrDefault(false)) return
        if (dao.state(StateNames.VOUCHED) == null) dao.putState(StateRow(StateNames.VOUCHED, 0))
    }

    /**
     * Runs before anybody reads the settings. The process ended before a change to what may be captured could be
     * saved, and nobody knows any more what it was. So capture stays off until the user has looked at it.
     */
    suspend fun distrust() {
        if (saved == null || saved.exists() || dao.state(StateNames.VOUCHED) == null) return
        val settings = settingsNow()
        if (settings.capture.enabled) saveSettings(settings.copy(capture = settings.capture.withdrawn()))
    }

    /** Derives one workspace again from what is valid right now and returns the items. */
    suspend fun derive(partition: String, settings: AppSettings, now: Instant, zone: ZoneId): List<Pair<String, DerivedItem>> = transaction {
        val cutoff = Retention.cutoff(now, settings.retentionHours)
        val conversations = dao.conversationsIn(partition).associateBy { it.id }
        val observations = dao.observationsIn(partition, cutoff).groupBy { it.conversationId }
        val input = observations.entries.associate { (id, rows) -> conversations.getValue(id).model() to rows.map { it.model() } }

        val valid = observations.values.flatten().mapTo(HashSet()) { it.id }
        val evidence = dao.claimEvidenceIn(partition).groupBy { it.claimId }
        val claims = dao.claimsIn(partition).mapNotNull { row ->
            val cited = evidence[row.id].orEmpty().filter { it.observationId in valid }
            // A claim that lost any citation is no longer supported.
            if (cited.size < row.citations) null
            else Claim(row.id, row.conversationId, row.kind, row.summary, row.owner, cited.map { Evidence(it.observationId, it.role, it.quote) }, row.model, row.deadline)
        }
        val derived = if (input.isEmpty()) emptyList() else deriver(settings.profile, zone).derive(input, claims)

        val oldItems = dao.itemsIn(partition)
        val oldEvidence = dao.evidenceIn(partition).groupBy { it.itemId }
        val named = ItemIdentity.assign(
            derived,
            oldItems.filter { it.incidentId == null }.map { ItemIdentity.Existing(it.id, oldEvidence[it.id].orEmpty().filter { e -> ItemIdentity.counts(e.role) }.mapTo(HashSet()) { e -> e.observationId }) },
        )
        val keep = named.mapTo(HashSet()) { it.first }
        oldItems.map { it.id }.filter { it !in keep }.chunked(CHUNK).forEach { dao.deleteItems(it) }
        // One message changes one or two items out of thousands. Writing the others again would cost seconds.
        val before = oldItems.associateBy { it.id }
        val changed = named.map { (id, item) -> item.row(id) to item.evidence.mapIndexed { i, e -> EvidenceRow(id, e.observationId, e.role, e.quote, i) } }
            .filter { (row, evidence) -> before[row.id] != row || oldEvidence[row.id].orEmpty().sortedBy { it.position } != evidence }
        dao.putItems(changed.map { it.first })
        changed.map { it.first.id }.chunked(CHUNK).forEach { dao.clearEvidence(it) }
        dao.insertEvidence(changed.flatMap { it.second })
        dao.clearState(StateNames.OWED + partition)
        named
    }

    private fun deriver(profile: Profile, zone: ZoneId): ItemDeriver {
        val key = profile to zone
        deriver?.let { (k, d) -> if (k == key) return d }
        return ItemDeriver(profile, zone).also { deriver = key to it }
    }

    suspend fun deriveAll(settings: AppSettings, now: Instant, zone: ZoneId) {
        dao.allConversations().map { it.partition }.distinct().forEach { derive(it, settings, now, zone) }
    }

    /** Deletes everything past retention, then rebuilds what is left. Returns true when something was deleted. */
    suspend fun purge(settings: AppSettings, now: Instant, zone: ZoneId): Boolean {
        val cutoff = Retention.cutoff(now, settings.retentionHours)
        val affected = transaction {
            val partitions = dao.partitionsToExpire(cutoff)
            if (partitions.isNotEmpty()) deriver?.second?.forget(dao.expired(cutoff))
            dao.deleteExpired(cutoff)
            dao.deleteBrokenClaims()
            dao.deleteUnsupportedItems()
            dao.deleteEmptyConversations()
            // They hold times and no text. Forgetting them too early would make the same brief come twice.
            dao.deleteOldBriefs(minOf(cutoff, now.minus(BriefPlanner.LOOKBACK.multipliedBy(2))))
            dao.deleteOldCounters(cutoff.minus(Duration.ofHours(1)))
            dao.deleteOldCoverage(cutoff)
            val hashes = cutoff.minus(Duration.ofHours(72))
            dao.deleteOldContainers(hashes)
            dao.deleteOldAlerts(hashes)
            owe(partitions)
            partitions
        }
        affected.forEach { derive(it, settings, now, zone) }
        return affected.isNotEmpty()
    }

    /** Applies a narrower scope to what is already stored. */
    private suspend fun fitScope(settings: AppSettings) = transaction {
        val (out, kept) = dao.allConversations().partition { ScopeFilter.reject(settings.scope, it.model()) != null }
        out.map { it.id }.chunked(CHUNK).forEach { dao.deleteConversations(it) }
        deriver = null
        dao.deleteUnsupportedItems()
        owe(kept.map { it.partition }.distinct())
        dao.clearState(StateNames.NOT_APPLIED)
    }

    /** Takes back everything the model has said. */
    private suspend fun forgetClaims() {
        dao.deleteAllClaims()
        dao.deleteAllCursors()
        owe(dao.allConversations().map { it.partition }.distinct())
    }

    // Decisions

    suspend fun decide(itemId: String, status: Status, now: Instant, until: Instant? = null) = transaction {
        if (dao.hasItem(itemId)) dao.putDecision(DecisionRow(itemId, status, now, until, dao.decision(itemId)?.priority))
    }

    suspend fun correctPriority(itemId: String, priority: Priority?, now: Instant) = transaction {
        if (dao.hasItem(itemId)) {
            val old = dao.decision(itemId)
            dao.putDecision(old?.copy(priority = priority) ?: DecisionRow(itemId, Status.OPEN, now, null, priority))
        }
    }

    // Clock

    /**
     * A clock that ran ahead and was set back leaves times in the future. Briefs would count as made, consent as
     * not yet given and messages would be kept for too long. Everything after [now] moves back by the same span,
     * except consent, which only ever shrinks.
     *
     * Only for a time that is certain, see [io.github.arcbjorn.chuikanri.core.capture.TrueClock.isCertain]. With a
     * clock that is behind for a moment, this would make every message look old, and the cleanup would delete it.
     */
    suspend fun correctTimes(now: Instant): Boolean {
        val limit = now.plus(CLOCK_TOLERANCE)
        val capture = settingsNow().capture
        val latest = listOfNotNull(dao.latestTime(), capture.latest).maxOrNull()
        if (latest == null || !latest.isAfter(limit)) return false
        // One more, so that rounding leaves nothing a moment after now.
        val by = Duration.between(now, latest).toMillis() + 1
        transaction {
            dao.correctObservations(limit, by)
            dao.correctDecisions(limit, by)
            dao.correctCoverage(limit, by)
            dao.correctStates(limit, by)
            dao.deleteBriefsAfter(limit)
            dao.deleteCountersAfter(limit)
            owe(dao.allConversations().map { it.partition }.distinct())
        }
        if (capture.latest?.isAfter(limit) == true) saveSettings(settingsNow().let { it.copy(capture = it.capture.shrunk(limit, now)) })
        return true
    }

    // Briefs

    /** [relevant] counts everything open above FYI, [fresh] only what arrived since the brief before. */
    data class MadeBrief(val due: DueBrief, val relevant: Int, val fresh: Int)

    suspend fun createDueBrief(settings: AppSettings, now: Instant, zone: ZoneId): MadeBrief? = transaction {
        val since = settings.capture.since ?: return@transaction null
        val existing = dao.briefsNow()
        val cutoff = Retention.cutoff(now, settings.retentionHours)
        val state = BriefState(existing.filter { !it.replaced }.maxOfOrNull { it.to }, existing.mapTo(HashSet()) { it.slot }, dao.lastCapture(cutoff), since)
        val due = BriefPlanner.due(now, zone, settings.schedule, state) ?: return@transaction null
        val id = dao.insertBrief(BriefRow(kind = due.kind, slot = due.slot, from = due.from, to = due.to, viewedAt = null, replaced = false))
        if (id == -1L) return@transaction null
        due.replaces.forEach { dao.insertBrief(BriefRow(kind = due.kind, slot = it, from = due.from, to = due.to, viewedAt = null, replaced = true)) }
        // The priority that the user sees, which may be their own correction.
        val items = dao.allConversations().map { it.partition }.distinct().flatMap { dao.itemsIn(it) }.mapNotNull { item ->
            val seen = Decisions.effective(item.priority, item.newsAt, dao.decision(item.id)?.model(), now)
            (item to seen.priority).takeIf { seen.status == Status.OPEN && (seen.priority <= Priority.P1 || !item.arrivedAt.isBefore(due.from)) }
        }
        dao.insertBriefItems(items.map { (item, _) -> BriefItemRow(id, item.id) })
        val relevant = items.filter { (_, priority) -> priority <= Priority.P2 }.map { it.first }
        MadeBrief(due, relevant.size, relevant.count { !it.arrivedAt.isBefore(due.from) })
    }

    /**
     * Remembers up to when the user has seen everything. A period that begins after that point leaves
     * something unseen in between, so it does not move the mark.
     */
    suspend fun markSeen(from: Instant, to: Instant, settings: AppSettings, now: Instant) = transaction {
        val mark = maxOf(lastSeen() ?: Instant.EPOCH, settings.capture.since ?: now, Retention.cutoff(now, settings.retentionHours))
        if (!from.isAfter(mark) && to.isAfter(mark)) dao.putState(StateRow(StateNames.LAST_VIEWED, to.toEpochMilli()))
    }

    suspend fun lastSeen(): Instant? = dao.state(StateNames.LAST_VIEWED)?.let(Instant::ofEpochMilli)

    // Search

    /** Looks through everything that is kept. Only what passes the filter stays in memory. */
    suspend fun search(filter: SearchFilter, terms: List<String>, cutoff: Instant, limit: Int = 20): Found {
        val conversations = dao.allConversations().associate { it.id to it.model() }
        val rows = ArrayList<Pair<Observation, Conversation>>()
        var before = Long.MAX_VALUE
        do {
            val page = dao.observationsBefore(before, cutoff, PAGE)
            for (row in page) {
                val c = conversations[row.conversationId] ?: continue
                row.model().takeIf { filter.accepts(it, c) }?.let { rows += it to c }
            }
            before = page.lastOrNull()?.seq ?: 0
        } while (page.size == PAGE)
        return LexicalSearch.search(rows, terms, limit)
    }

    // Analysis

    /** Stores validated claims, but only when every cited message still exists. */
    suspend fun commitClaims(conversationId: String, claims: List<Claim>, lastSeq: Long, fingerprint: String, now: Instant, cutoff: Instant): Boolean = transaction {
        val cited = claims.flatMap { it.evidence }.map { it.observationId }.distinct()
        val alive = cited.chunked(CHUNK).flatMap { dao.observationsById(it, cutoff) }.mapTo(HashSet()) { it.id }
        val valid = claims.filter { c -> c.evidence.all { it.observationId in alive } }
        if (dao.conversationObservations(conversationId, cutoff).isEmpty()) return@transaction false
        if (dao.cursor(conversationId)?.fingerprint != fingerprint) dao.deleteClaims(conversationId)
        dao.putClaims(valid.map { ClaimRow(it.id, it.conversationId, it.kind, it.summary, it.owner, it.model, Prompts.VERSION, it.evidence.size, it.deadline) })
        dao.putClaimEvidence(valid.flatMap { c -> c.evidence.map { ClaimEvidenceRow(c.id, it.observationId, it.role, it.quote) } })
        dao.putCursor(CursorRow(conversationId, lastSeq, fingerprint, now))
        owe(listOfNotNull(dao.partitionOf(conversationId)))
        true
    }

    companion object {
        private const val CHUNK = 500
        private const val PAGE = 1_000
        private const val MOST_ATTEMPTS = 3
        /** Small corrections happen all the time and must not make a brief twice. */
        private val CLOCK_TOLERANCE: Duration = Duration.ofMinutes(10)
        private val json = Json { encodeDefaults = false }

        fun containerId(sourceId: String, notificationKey: String) = Ids.hash("container", sourceId, notificationKey)

        fun Conversation.row() = ConversationRow(id, partition, source, workspace, workspaceStatedByUser, kind, channel, label)
        fun ConversationRow.model() = Conversation(id, source, workspace, workspaceStatedByUser, kind, channel, label)
        fun Observation.row() = ObservationRow(
            0, id, conversationId, containerId, sender, fromSelf, text, truncated, reportedAt, timeSource, capturedAt, eventAt, anchorAt, identity, revisionOf, withdrawnAt,
        )
        fun ObservationRow.model() = Observation(id, conversationId, containerId, sender, fromSelf, text, truncated, reportedAt, timeSource, capturedAt, identity, revisionOf, withdrawnAt, seq)
        fun DecisionRow.model() = Decision(status, at, snoozedUntil, priority)

        private fun DerivedItem.row(id: String) = ItemRow(
            id, conversationId, sender, kind, priority, owner, summary, aiSummary, aiModel, origin,
            deadline?.literal, deadline?.at, deadline?.date?.toString(), deadline?.unresolved?.name, deadline?.nearTerm == true,
            json.encodeToString(reasons), json.encodeToString(notes), incidentId, firstAt, lastAt, newsAt, arrivedAt,
        )

        fun ItemRow.deadline(): Deadline? = deadlineLiteral?.let {
            Deadline(it, deadlineAt, deadlineDate?.let(LocalDate::parse), deadlineIssue?.let(Deadline.Unresolved::valueOf), deadlineNear)
        }
        fun ItemRow.reasonList(): List<Reason> = json.decodeFromString(reasons)
        fun ItemRow.noteList(): List<Note> = json.decodeFromString(notes)
    }
}
