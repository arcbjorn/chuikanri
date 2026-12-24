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

    /** Does nothing when another run is active. Returns false when work is left. */
    suspend fun run(manual: Boolean, budget: Duration): Boolean = coroutineScope {
        if (!running.tryLock()) return@coroutineScope true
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
            mutable.value = AnalysisStatus(InferenceState.READY, 0)
            succeeded(open.generation)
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
        val validator = ClaimValidator(settings.profile.aliases)
        try {
            host.use(settings.model) { engine ->
                for (p in pending) {
                    val conversation = conversations[p.conversationId] ?: continue
                    if (!clock.instant().isBefore(deadline)) break
                    if (limits.check(manual) == Hold.HEAT) throw Deferred(InferenceState.DEFERRED_HEAT)
                    if (!conversation(engine, validator, open, conversation, settings, print, deadline)) break
                    mutable.value = AnalysisStatus(InferenceState.RUNNING, left())
                }
            }
        } catch (d: Deferred) {
            return deferred(d.state, left())
        } catch (e: EngineException) {
            return deferred(if (e.error == EngineError.OUT_OF_MEMORY) InferenceState.DEFERRED_MEMORY else InferenceState.FAILED, left())
        } catch (e: CancellationException) {
            withContext(NonCancellable) { mutable.value = AnalysisStatus(InferenceState.OVERRUN, runCatching { left() }.getOrDefault(0)) }
            throw e
        }
        val rest = left()
        if (rest > 0) return deferred(InferenceState.OVERRUN, rest)
        mutable.value = AnalysisStatus(InferenceState.READY, 0)
        succeeded(open.generation)
        return true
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
    private suspend fun conversation(
        engine: LocalInferenceEngine, validator: ClaimValidator, open: StoreState.Open, conversation: Conversation,
        settings: AppSettings, print: String, deadline: Instant,
    ): Boolean {
        val rows = open.records.dao.conversationObservations(conversation.id, cutoff(settings))
        val cursor = open.records.dao.cursor(conversation.id)?.takeIf { it.fingerprint == print }
        val fresh = rows.filter { it.seq > (cursor?.lastSeq ?: 0) }
        if (fresh.isEmpty()) return true
        val context = rows.filter { it.seq <= (cursor?.lastSeq ?: 0) }.takeLast(CONTEXT)
        val sequence = rows.associate { it.id to it.seq }
        val plan = BatchPlanner().plan(conversation, (context + fresh).map { it.model() }, settings.profile.aliases)
        // Messages too long for the model keep their rule-based result. They count as read, not as pending forever.
        val last = fresh.maxOf { it.seq }
        if (plan.batches.isEmpty()) return commit(open, settings, conversation, emptyList(), last, print)
        plan.batches.forEachIndexed { i, batch ->
            if (!clock.instant().isBefore(deadline)) return false
            val claims = extract(engine, validator, batch, settings.profile.aliases)
            val upTo = if (i == plan.batches.lastIndex) last else batch.records.values.maxOf { sequence.getValue(it.id) }
            if (!commit(open, settings, conversation, claims, upTo, print)) return false
        }
        return true
    }

    /**
     * One second try, in two halves. The same input would give the same answer again, because the model always
     * picks the likeliest word, and one odd message should not cost the others their reading. A message without
     * a usable answer keeps its rule-based result.
     */
    private suspend fun extract(engine: LocalInferenceEngine, validator: ClaimValidator, batch: Batch, aliases: List<String>): List<Claim> =
        ask(engine, validator, batch, aliases) ?: batch.halves().flatMap { ask(engine, validator, it, aliases).orEmpty() }

    private suspend fun ask(engine: LocalInferenceEngine, validator: ClaimValidator, batch: Batch, aliases: List<String>): List<Claim>? {
        val result = try {
            engine.generate(GenerationRequest(Prompts.EXTRACTION_SYSTEM, Prompts.extraction(batch, aliases), Schemas.EXTRACTION, MAX_OUTPUT, TIMEOUT_MILLIS))
        } catch (e: EngineException) {
            if (e.error == EngineError.INPUT_TOO_LONG || e.error == EngineError.TIMEOUT) return null
            throw e
        }
        return validator.extraction(result.text, batch, engine.modelName).takeIf { it.usable }?.claims
    }

    /** The last check before anything is stored: same store, same permissions, evidence still there. */
    private suspend fun commit(open: StoreState.Open, asked: AppSettings, c: Conversation, claims: List<Claim>, lastSeq: Long, print: String): Boolean {
        val committed = store.write(open.generation) { records ->
            val now = clock.instant()
            val current = io.github.arcbjorn.chuikanri.store.SettingsCodec.decode(records.dao.settingsNow())
            if (permit(current) != permit(asked) || !current.capture.running) return@write false
            if (!records.commitClaims(c.id, claims, lastSeq, print, now, cutoff(current))) return@write true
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
    suspend fun answer(question: String, hits: List<Hit>, settings: AppSettings): List<GroundedClaim>? {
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
                suspend fun ask(sources: Map<String, Observation>): List<GroundedClaim>? {
                    val raw = engine.generate(
                        GenerationRequest(Prompts.ANSWER_SYSTEM, Prompts.answer(question, sources, settings.profile.aliases), Schemas.ANSWER, 600, TIMEOUT_MILLIS),
                    )
                    return validator.answer(raw.text, sources)?.claims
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
        private const val MAX_OUTPUT = 900
        private const val ANSWER_INPUT = 1_800
        private const val TIMEOUT_MILLIS = 120_000L
        const val INSUFFICIENT = Answers.INSUFFICIENT
    }
}
