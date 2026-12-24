package io.github.arcbjorn.chuikanri.model

import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.SystemClock
import io.github.arcbjorn.chuikanri.core.inference.Batch
import io.github.arcbjorn.chuikanri.core.inference.ClaimValidator
import io.github.arcbjorn.chuikanri.core.inference.EngineException
import io.github.arcbjorn.chuikanri.core.inference.GenerationRequest
import io.github.arcbjorn.chuikanri.core.inference.Prompts
import io.github.arcbjorn.chuikanri.core.inference.Rejection
import io.github.arcbjorn.chuikanri.core.inference.Schemas
import io.github.arcbjorn.chuikanri.core.model.Conversation
import io.github.arcbjorn.chuikanri.core.model.ConversationKind
import io.github.arcbjorn.chuikanri.core.model.Identity
import io.github.arcbjorn.chuikanri.core.model.Observation
import io.github.arcbjorn.chuikanri.core.model.Priority
import io.github.arcbjorn.chuikanri.core.model.TimeSource
import io.github.arcbjorn.chuikanri.core.rank.ItemDeriver
import io.github.arcbjorn.chuikanri.core.synthetic.Corpus
import io.github.arcbjorn.chuikanri.core.synthetic.LabeledCase
import io.github.arcbjorn.chuikanri.store.ModelSettings
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneOffset
import kotlin.math.ceil

data class BenchmarkReport(val lines: List<Pair<String, String>>)

/** Measures this phone with the synthetic cases. Results stay on screen and are not stored or shared. */
class Benchmark(private val context: Context, private val host: ModelHost) {

    suspend fun run(settings: ModelSettings, progress: (String) -> Unit): BenchmarkReport {
        progress("Unloading the model for a cold start")
        host.close()
        val battery = context.getSystemService(BatteryManager::class.java)
        val power = context.getSystemService(PowerManager::class.java)
        fun charge() = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        val chargeBefore = charge()
        val heatBefore = power.currentThermalStatus
        val started = SystemClock.elapsedRealtime()
        var peak = 0L
        var valid = 0
        var stated = 0
        var rejected = 0
        var corrected = 0
        var falsePages = 0
        var found = 0
        var extra = 0
        var missed = 0
        var failures = 0
        val times = ArrayList<Long>()
        val cases = Corpus.labeled + Corpus.holdout
        val validator = ClaimValidator(Corpus.profile.aliases)
        val deriver = ItemDeriver(Corpus.profile, ZoneOffset.UTC)
        return try {
            host.use(settings) { engine ->
                val load = SystemClock.elapsedRealtime() - started
                cases.forEachIndexed { i, case ->
                    progress("Case ${i + 1} of ${cases.size}")
                    val batch = batch(case)
                    val result = try {
                        engine.generate(GenerationRequest(Prompts.EXTRACTION_SYSTEM, Prompts.extraction(batch, Corpus.profile.aliases), Schemas.EXTRACTION, 900, 120_000))
                    } catch (e: EngineException) {
                        if (!engine.alive) throw e
                        failures++
                        return@forEachIndexed
                    }
                    // The first answer also warms caches, so it is reported apart from the rest.
                    times += result.millis
                    peak = maxOf(peak, engine.memory() ?: memory())
                    val checked = validator.extraction(result.text, batch, engine.modelName)
                    if (checked.usable) valid++
                    val bad = checked.rejections.count { it != Rejection.MALFORMED }
                    stated += checked.claims.size + bad
                    rejected += bad
                    corrected += checked.corrections.size
                    val observations = batch.records.values.toList()
                    val items = deriver.derive(mapOf(batch.conversation to observations), checked.claims)
                    falsePages += items.count { it.priority == Priority.P0 }
                    val mine = items.filter { it.priority == Priority.P1 }.map { item -> observations.indexOfFirst { it.id == item.evidence.first().observationId } }.toSet()
                    found += (mine intersect case.mine).size
                    extra += (mine - case.mine).size
                    missed += (case.mine - mine).size
                }
                delay(500)
                val warm = times.drop(1).sorted()
                fun at(p: Double) = if (warm.isEmpty()) "no samples" else "${warm[(ceil(p * warm.size).toInt() - 1).coerceIn(warm.indices)]} ms"
                fun share(a: Int, b: Int) = if (b == 0) "no samples" else "$a of $b"
                BenchmarkReport(
                    listOf(
                        "Phone" to "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}",
                        "Model" to "${engine.modelName} on ${engine.backend}",
                        "Cold load" to "$load ms, including the start-up check",
                        "First answer" to (times.firstOrNull()?.let { "$it ms" } ?: "no samples"),
                        "Warm answer, median" to "${at(0.5)} (n=${warm.size})",
                        "Warm answer, 95th percentile" to "${at(0.95)} (n=${warm.size})",
                        "Highest memory of the model seen" to "${peak / 1024} MB, sampled between answers",
                        "Charge used" to if (chargeBefore > 0) "${(chargeBefore - charge()) / 1000} mAh${if (battery.isCharging) ", while charging" else ""}" else "not reported by this phone",
                        "Heat status, before and after" to "$heatBefore and ${power.currentThermalStatus} (0 is none, 3 is severe)",
                        "Engine failures" to "$failures",
                        "Valid JSON, raw" to share(valid, cases.size - failures),
                        "Claims with a bad citation, raw" to share(rejected, stated),
                        "Claims corrected by checks" to share(corrected, stated),
                        "False pages" to "$falsePages",
                        "Requests to you: found, missed, wrong" to "$found, $missed, $extra",
                    ),
                )
            }
        } catch (e: EngineException) {
            BenchmarkReport(listOf("Benchmark stopped" to e.error.name.lowercase().replace('_', ' ')))
        }
    }

    private fun memory(): Long {
        val info = Debug.MemoryInfo()
        Debug.getMemoryInfo(info)
        return info.totalPss.toLong()
    }

    private fun batch(case: LabeledCase): Batch {
        val c = case.conversation
        val now = Instant.parse("2026-12-24T12:00:00Z")
        val conversation = Conversation(
            "bench-${case.id}", "synthetic", Corpus.WORKSPACE, false, c.kind,
            c.title.removePrefix("#").takeIf { c.kind == ConversationKind.CHANNEL }, c.title,
        )
        return Batch(
            conversation,
            c.messages.mapIndexed { i, m ->
                val at = now.minusSeconds(m.minutesAgo * 60)
                Observation("${case.id}-$i", conversation.id, conversation.id, m.sender, false, m.text, false, at, TimeSource.MESSAGE, at, Identity.STABLE)
            },
        )
    }
}
