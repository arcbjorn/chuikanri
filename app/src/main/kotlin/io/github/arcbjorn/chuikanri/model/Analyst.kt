package io.github.arcbjorn.chuikanri.model

import io.github.arcbjorn.chuikanri.core.ask.Answers
import io.github.arcbjorn.chuikanri.core.ask.Hit
import io.github.arcbjorn.chuikanri.core.inference.Batch
import io.github.arcbjorn.chuikanri.core.inference.BatchPlanner
import io.github.arcbjorn.chuikanri.core.inference.ClaimValidator
import io.github.arcbjorn.chuikanri.core.inference.EngineError
import io.github.arcbjorn.chuikanri.core.inference.EngineException
import io.github.arcbjorn.chuikanri.core.inference.GenerationRequest
import io.github.arcbjorn.chuikanri.core.inference.GroundedClaim
import io.github.arcbjorn.chuikanri.core.inference.LocalInferenceEngine
import io.github.arcbjorn.chuikanri.core.inference.Prompts
import io.github.arcbjorn.chuikanri.core.inference.Schemas
import io.github.arcbjorn.chuikanri.core.inference.Tokens
import io.github.arcbjorn.chuikanri.core.model.Conversation
import io.github.arcbjorn.chuikanri.core.model.Ids
import io.github.arcbjorn.chuikanri.core.model.Observation
import io.github.arcbjorn.chuikanri.core.rank.Claim
import io.github.arcbjorn.chuikanri.core.schedule.InferenceState
import io.github.arcbjorn.chuikanri.core.schedule.ScheduleMode
import io.github.arcbjorn.chuikanri.core.schedule.Retention
import io.github.arcbjorn.chuikanri.store.AppSettings
import io.github.arcbjorn.chuikanri.store.Records
import io.github.arcbjorn.chuikanri.store.Records.Companion.model
import io.github.arcbjorn.chuikanri.store.StateRow
import io.github.arcbjorn.chuikanri.store.Counters
import io.github.arcbjorn.chuikanri.store.Store
import io.github.arcbjorn.chuikanri.store.StoreState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

data class AnalysisStatus(val state: InferenceState, val pending: Int)

object StateNames {
    const val LAST_ANALYSIS = "last_analysis"
    const val LAST_VIEWED = "last_viewed"
    /** Followed by a workspace: its messages were stored or removed, but not ranked since. */
    const val OWED = "rank:"
    /** The version of the app and the time zone that everything was ranked with. */
    const val RANKED_BY = "ranked_by"
    /** A new scope or profile was saved, but not applied to what is stored. */
    const val NOT_APPLIED = "settings_not_applied"
    /** There was a file that vouches for the saved settings. If it is gone now, a change was lost. */
    const val VOUCHED = "settings_vouched"
}

/** Runs the model over conversations with new messages and stores only what survives validation. */
class Analyst(
    private val store: Store,
    private val host: ModelHost,
    private val limits: DeviceLimits,
    private val clock: Clock,
    private val zone: () -> ZoneId,
) {
    private val running = Mutex()
    private val mutable = MutableStateFlow(AnalysisStatus(InferenceState.NOT_SET_UP, 0))
    val status: StateFlow<AnalysisStatus> = mutable

    /** Settings that change what may be analyzed or how. A result made under different ones is thrown away. */
    private fun permit(s: AppSettings) = Ids.hash(
        s.scope.toString(), s.capture.running.toString(), s.retentionHours.toString(), s.profile.aliases.toString(), s.model.sha256,
    )

    private fun fingerprint(s: AppSettings) = Ids.hash(s.model.sha256, Prompts.VERSION.toString(), s.profile.aliases.toString())

    @Volatile private var current: Job? = null
    @Volatile private var stopped = false

    /** Conversations that made the model fail, and in how many runs. Only used by the active run. */
    private val failures = HashMap<String, Int>()

    /** Conversations during which the process of the model ended, and how often since the last one was skipped. */
    private val crashes = HashMap<String, Int>()

    /** What one run needs at every step, and what came of it. */
    private class Run(val open: StoreState.Open, val settings: AppSettings, val print: String, val deadline: Instant) {
        lateinit var engine: LocalInferenceEngine
        /** The conversation that the model reads at the moment. */
        var at: String? = null
        val validator = ClaimValidator(settings.profile.aliases)
        var asked = 0
        var usable = 0

        /** The model already failed on this conversation. Now it is read around the message that causes it. */
        var tolerant = false
    }

    /** An answer, and how many messages the model was shown for it. */
    class Grounded(val claims: List<GroundedClaim>, val read: Int)

    private class Extracted(val claims: List<Claim>, val unread: Int)

    /** Does nothing when another run is active. Returns false when work is left. */
    suspend fun run(manual: Boolean, budget: Duration): Boolean = coroutineScope {
        if (!running.tryLock()) return@coroutineScope true
        stopped = false
        try {
            val work = async { store.openRecords()?.unlessClosed(true) { analyze(manual, budget) } ?: true }
            current = work
            work.await()
        } catch (_: CancellationException) {
            // Either stop() ended this run, or the caller itself was cancelled and has to hear about it.
            ensureActive()
            false
        } finally {
            current = null
            running.unlock()
        }
    }

    /** Ends the active run, whoever started it. Used when capture pauses and before erasing. */
    suspend fun stop() {
        stopped = true
        current?.cancelAndJoin()
    }

    private suspend fun analyze(manual: Boolean, budget: Duration): Boolean {
        val open = store.openRecords()?.let { store.state.value as? StoreState.Open } ?: return true
        val settings = store.settingsNow()
        if (settings.model.file == null) {
            mutable.value = AnalysisStatus(InferenceState.NOT_SET_UP, 0)
            return true
        }
        if (!settings.capture.running) return true
        // Checked here so that no job, present or future, can start the model against this setting.
        if (!manual && settings.schedule.mode == ScheduleMode.ON_DEMAND) return true
        val dao = open.records.dao
        val print = fingerprint(settings)
        suspend fun left() = dao.pendingCount(cutoff(settings), print)

        val pending = dao.pending(cutoff(settings), print)
        if (pending.isEmpty()) {
            // Nothing new was read, so neither the time of the last analysis nor its failure changes.
            mutable.update { AnalysisStatus(if (it.state == InferenceState.FAILED && it.pending == 0) it.state else InferenceState.READY, 0) }
            return true
        }
        when (limits.check(manual)) {
            Hold.BATTERY -> return deferred(InferenceState.DEFERRED_BATTERY, left())
            Hold.HEAT -> return deferred(InferenceState.DEFERRED_HEAT, left())
            Hold.NONE -> Unit
        }
        mutable.value = AnalysisStatus(InferenceState.RUNNING, left())
        val deadline = clock.instant().plus(budget)
        val conversations = dao.allConversations().associate { it.id to it.model() }
        val run = Run(open, settings, print, deadline)
        var starts = 1
        try {
            while (true) {
                val gpuFailed = host.status.value.gpuFailed
                try {
                    host.use(settings.model) { engine ->
                        run.engine = engine
                        read(run, pending.mapNotNull { p -> conversations[p.conversationId] }, manual) { left() }
                    }
                    break
                } catch (e: EngineException) {
                    val crashed = e.error == EngineError.CRASHED
                    if (crashed) run.at?.let { crashes.merge(it, 1, Int::plus) }
                    // A new process, and the CPU when it was the GPU. Both may well work, but not forever.
                    val hope = run.at != null && (crashed || !gpuFailed && host.status.value.gpuFailed)
                    if (!hope || starts++ == MOST_STARTS || !clock.instant().isBefore(deadline)) throw e
                    run.at = null
                }
            }
        } catch (d: Deferred) {
            return deferred(d.state, left())
        } catch (e: EngineException) {
            return deferred(if (e.error == EngineError.OUT_OF_MEMORY) InferenceState.DEFERRED_MEMORY else InferenceState.FAILED, left())
        } catch (e: CancellationException) {
            val state = if (stopped) InferenceState.STOPPED else InferenceState.OVERRUN
            withContext(NonCancellable) { mutable.value = AnalysisStatus(state, runCatching { left() }.getOrDefault(0)) }
            throw e
        }
        val rest = left()
        val useless = run.asked > 0 && run.usable == 0
        if (rest > 0) return deferred(if (useless) InferenceState.FAILED else InferenceState.OVERRUN, rest)
        // Everything was tried and nothing came of it. That is no successful analysis, and trying again would not help.
        mutable.value = AnalysisStatus(if (useless) InferenceState.FAILED else InferenceState.READY, 0)
        if (!useless) succeeded(open.generation)
        return true
    }

    /**
     * Reads one conversation after the other. One that makes the model fail comes last and must not keep it from
     * the others. When it fails again, or the others worked, the message that causes it is left to the rules.
     */
    private suspend fun read(run: Run, conversations: List<Conversation>, manual: Boolean, left: suspend () -> Int) {
        val failing = ArrayList<Conversation>()
        run.tolerant = false
        for (c in conversations.sortedBy { (failures[it.id] ?: 0) + (crashes[it.id] ?: 0) }) {
            if (!clock.instant().isBefore(run.deadline)) return
            if (limits.check(manual) == Hold.HEAT) throw Deferred(InferenceState.DEFERRED_HEAT)
            run.at = c.id
            try {
                if (!conversation(run, c)) return
            } catch (e: EngineException) {
                if (e.error != EngineError.GENERATION_FAILED) throw e
                host.note(e.error)
                failing += c
                if (run.usable == 0 && failing.size == MOST_FAILURES) throw e
            }
            mutable.value = AnalysisStatus(InferenceState.RUNNING, left())
        }
        run.tolerant = true
        for (c in failing) {
            run.at = c.id
            val again = failures.merge(c.id, 1, Int::plus)!! > 1
            if ((again || run.usable > 0) && !conversation(run, c)) return
        }
    }

    private class Deferred(val state: InferenceState) : Exception()

    private fun deferred(state: InferenceState, left: Int): Boolean {
        mutable.value = AnalysisStatus(state, left)
        return false
    }

    private suspend fun succeeded(generation: Long) {
        store.write(generation) { it.dao.putState(StateRow(StateNames.LAST_ANALYSIS, clock.millis())) }
    }

    /** Returns false when the run should stop because its result is no longer wanted. */
    private suspend fun conversation(run: Run, conversation: Conversation): Boolean {
        val dao = run.open.records.dao
        val aliases = run.settings.profile.aliases
        val rows = dao.conversationObservations(conversation.id, cutoff(run.settings))
        val cursor = dao.cursor(conversation.id)?.takeIf { it.fingerprint == run.print }
        val fresh = rows.filter { it.seq > (cursor?.lastSeq ?: 0) }
        if (fresh.isEmpty()) return true
        val news = fresh.mapTo(HashSet()) { it.id }
        val context = rows.filter { it.seq <= (cursor?.lastSeq ?: 0) }.takeLast(CONTEXT)
        val sequence = rows.associate { it.id to it.seq }
        val plan = BatchPlanner().plan(conversation, (context + fresh).map { it.model() }, aliases)
        // Messages too long for the model keep their rule-based result. They are counted, not pending forever.
        val last = fresh.maxOf { it.seq }
        val tooLong = plan.oversized.count { it.id in news }
        if (plan.batches.isEmpty()) return commit(run, conversation, Extracted(emptyList(), tooLong), last)
        plan.batches.forEachIndexed { i, batch ->
            if (!clock.instant().isBefore(run.deadline)) return false
            // It ended the process twice. The rules have to do for these messages, and the next ones get a new chance.
            val result = if ((crashes[conversation.id] ?: 0) < MOST_CRASHES) extract(run, batch, news) else {
                crashes.remove(conversation.id)
                Extracted(emptyList(), batch.records.values.count { it.id in news })
            }
            val final = i == plan.batches.lastIndex
            val upTo = if (final) last else batch.records.values.maxOf { sequence.getValue(it.id) }
            if (!commit(run, conversation, if (final) Extracted(result.claims, result.unread + tooLong) else result, upTo)) return false
        }
        return true
    }

    /**
     * One second try, in two halves. The same input would give the same answer again, because the model always
     * picks the likeliest word, and one odd message should not cost the others their reading. A message without
     * a usable answer keeps its rule-based result and is counted.
     */
    private suspend fun extract(run: Run, batch: Batch, news: Set<String>): Extracted {
        ask(run, batch)?.let { return Extracted(it, 0) }
        fun new(b: Batch) = b.records.values.filter { it.id in news }.mapTo(HashSet()) { it.id }
        val unread = new(batch)
        val claims = ArrayList<Claim>()
        for (half in batch.halves()) ask(run, half)?.let { claims += it; unread -= new(half) }
        return Extracted(claims, unread.size)
    }

    private suspend fun ask(run: Run, batch: Batch): List<Claim>? {
        run.asked++
        val result = try {
            run.engine.generate(
                GenerationRequest(Prompts.EXTRACTION_SYSTEM, Prompts.extraction(batch, run.settings.profile.aliases), Schemas.EXTRACTION, MAX_OUTPUT, TIMEOUT_MILLIS),
            )
        } catch (e: EngineException) {
            val skip = e.error == EngineError.INPUT_TOO_LONG || e.error == EngineError.TIMEOUT || (run.tolerant && e.error == EngineError.GENERATION_FAILED)
            if (!skip) throw e
            host.note(e.error)
            return null
        }
        return run.validator.extraction(result.text, batch, run.engine.modelName).takeIf { it.usable }?.claims?.also { run.usable++ }
    }

    /** The last check before anything is stored: same store, same permissions, evidence still there. */
    private suspend fun commit(run: Run, c: Conversation, result: Extracted, lastSeq: Long): Boolean {
        val committed = store.write(run.open.generation) { records ->
            val now = clock.instant()
            val current = records.settingsNow()
            if (permit(current) != permit(run.settings) || !current.capture.running) return@write false
            if (!records.commitClaims(c.id, result.claims, lastSeq, run.print, now, cutoff(current))) return@write true
            records.count(Counters.UNREAD, result.unread, now)
            records.derive(c.partition, current, now, zone())
            true
        }
        return committed == true
    }

    private fun cutoff(s: AppSettings) = Retention.cutoff(clock.instant(), s.retentionHours)

    /**
     * Answers from the given hits only. They were filtered by scope, time and workspace before this call.
     * Returns null when no model is available or its output was unusable, so the caller shows plain results.
     */
    suspend fun answer(question: String, hits: List<Hit>, settings: AppSettings): Grounded? {
        if (settings.model.file == null || hits.isEmpty() || limits.check(manual = true) != Hold.NONE) return null
        require(hits.map { it.conversation.partition }.distinct().size == 1) { "One workspace per model context" }
        val records = LinkedHashMap<String, Observation>()
        var used = 0
        for (hit in hits) {
            val id = "n${records.size + 1}"
            used += Tokens.estimate(Prompts.record(id, hit.observation).toString())
            if (used > ANSWER_INPUT) break
            records[id] = hit.observation
        }
        if (records.isEmpty()) return null
        return try {
            host.use(settings.model) { engine ->
                val validator = ClaimValidator(settings.profile.aliases)
                suspend fun ask(sources: Map<String, Observation>): Grounded? {
                    val raw = engine.generate(
                        GenerationRequest(Prompts.ANSWER_SYSTEM, Prompts.answer(question, sources, settings.profile.aliases), Schemas.ANSWER, 600, TIMEOUT_MILLIS),
                    )
                    return validator.answer(raw.text, sources)?.claims?.let { Grounded(it, sources.size) }
                }
                // The better half of the hits, since the same question would only get the same answer.
                ask(records) ?: records.entries.take(records.size / 2).takeIf { it.isNotEmpty() }?.let { half -> ask(half.associate { it.key to it.value }) }
            }
        } catch (_: EngineException) {
            null
        }
    }

    companion object {
        private const val CONTEXT = 2
        /** After this many different conversations without a single answer, it is the model and not the messages. */
        private const val MOST_FAILURES = 3
        private const val MOST_CRASHES = 2
        /** How often one run starts the process of the model. */
        private const val MOST_STARTS = 4
        private const val MAX_OUTPUT = 900
        private const val ANSWER_INPUT = 1_800
        private const val TIMEOUT_MILLIS = 120_000L
        const val INSUFFICIENT = Answers.INSUFFICIENT
    }
}
