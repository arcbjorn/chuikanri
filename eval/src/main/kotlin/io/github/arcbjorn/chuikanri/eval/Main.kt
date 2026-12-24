package io.github.arcbjorn.chuikanri.eval

import io.github.arcbjorn.chuikanri.core.ConversationSet
import io.github.arcbjorn.chuikanri.core.inference.Batch
import io.github.arcbjorn.chuikanri.core.inference.ClaimValidator
import io.github.arcbjorn.chuikanri.core.inference.ComputeBackend
import io.github.arcbjorn.chuikanri.core.inference.EngineException
import io.github.arcbjorn.chuikanri.core.inference.GenerationRequest
import io.github.arcbjorn.chuikanri.core.inference.Prompts
import io.github.arcbjorn.chuikanri.core.inference.Rejection
import io.github.arcbjorn.chuikanri.core.inference.Schemas
import io.github.arcbjorn.chuikanri.core.model.Conversation
import io.github.arcbjorn.chuikanri.core.model.ConversationKind
import io.github.arcbjorn.chuikanri.core.model.Identity
import io.github.arcbjorn.chuikanri.core.model.ItemKind
import io.github.arcbjorn.chuikanri.core.model.Observation
import io.github.arcbjorn.chuikanri.core.model.Owner
import io.github.arcbjorn.chuikanri.core.model.Priority
import io.github.arcbjorn.chuikanri.core.model.TimeSource
import io.github.arcbjorn.chuikanri.core.rank.ItemDeriver
import io.github.arcbjorn.chuikanri.core.synthetic.Corpus
import io.github.arcbjorn.chuikanri.core.synthetic.LabeledCase
import io.github.arcbjorn.chuikanri.core.synthetic.SyntheticConversation
import io.github.arcbjorn.chuikanri.core.synthetic.SyntheticMessage
import io.github.arcbjorn.chuikanri.litert.LiteRtLmEngine
import kotlinx.coroutines.runBlocking
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlin.math.ceil

/**
 * Runs the real model over synthetic cases on a desktop. It measures wording and judgement, not phone speed.
 * Usage: eval MODEL [gpu|cpu] [schema|free] [holdout|FILE.tsv] [shard/shards] [-v|totals]
 * A file holds one message per line, see core/src/testShared/resources/messages. With "totals" no message is printed.
 * Files named "conversations-..." and "followups-..." hold whole conversations.
 */
fun main(args: Array<String>) = runBlocking {
    val model = File(args.first())
    val backend = if ("cpu" in args) ComputeBackend.CPU else ComputeBackend.GPU
    val schema = "free" !in args
    val (shard, shards) = args.firstOrNull { it.matches(Regex("\\d+/\\d+")) }?.split("/")?.map { it.toInt() } ?: listOf(1, 1)
    val verbose = "-v" in args
    val file = args.firstOrNull { it.endsWith(".tsv") }
    if (file != null && File(file).name.substringBefore('-') in setOf("conversations", "followups")) {
        conversations(model, backend, File(file), shard, shards, "totals" !in args)
        System.out.flush()
        Runtime.getRuntime().halt(0)
    }
    val all = if (file != null) messages(File(file)) else if ("holdout" in args) Corpus.holdout else Corpus.labeled
    val cases = all.filterIndexed { i, _ -> i % shards == shard - 1 }

    val cache = File(System.getProperty("java.io.tmpdir"), "chuikanri-eval-cache-$backend").apply { mkdirs() }
    val loading = System.nanoTime()
    val engine = LiteRtLmEngine.load(model.path, model.name, backend, cache.path)
    println("load_ms=${(System.nanoTime() - loading) / 1_000_000} backend=$backend constrained=$schema cases=${cases.size}")

    val validator = ClaimValidator(Corpus.profile.aliases)
    val deriver = ItemDeriver(Corpus.profile, ZoneId.of("UTC"))
    val total = Score()
    val millis = ArrayList<Long>()
    for (case in cases) {
        val (conversation, observations) = materialize(case)
        val batch = Batch(conversation, observations)
        val generation = try {
            engine.generate(GenerationRequest(Prompts.EXTRACTION_SYSTEM, Prompts.extraction(batch, Corpus.profile.aliases), Schemas.EXTRACTION.takeIf { schema }, 900, 60_000))
        } catch (e: EngineException) {
            println("${case.id}: engine ${e.error}")
            total.failures++
            continue
        }
        millis += generation.millis
        val checked = validator.extraction(generation.text, batch, model.name)
        val rules = deriver.derive(mapOf(conversation to observations))
        val both = deriver.derive(mapOf(conversation to observations), checked.claims)
        fun mine(items: List<io.github.arcbjorn.chuikanri.core.rank.DerivedItem>) = items.filter { it.priority == Priority.P1 }
            .map { i -> observations.indexOfFirst { it.id == i.evidence.first().observationId } }.toSet()

        total.cases++
        if (checked.usable) total.validJson++
        total.claims += checked.claims.size + checked.rejections.count { it != Rejection.MALFORMED }
        total.rejected += checked.rejections.count { it != Rejection.MALFORMED }
        total.corrected += checked.corrections.size
        total.falseP0 += both.count { it.priority == Priority.P0 }
        total.rules.add(mine(rules), case.mine)
        total.both.add(mine(both), case.mine)
        val asked = checked.claims.filter { it.owner == Owner.SELF && (it.kind == ItemKind.REQUEST || it.kind == ItemKind.BLOCKER) }
        total.alone.add(asked.map { c -> observations.indexOfFirst { it.id == c.evidence.first().observationId } }.toSet(), case.mine)
        val wrong = mine(both) != case.mine
        if ("totals" !in args && (verbose || wrong || !checked.usable || checked.rejections.isNotEmpty())) {
            println("${if (wrong) "MISS" else "ok  "} ${case.id} ${generation.millis}ms expected=${case.mine} rules=${mine(rules)} both=${mine(both)} rejected=${checked.rejections} corrected=${checked.corrections}")
            println("     raw: ${generation.text.replace("\n", " ").take(700)}")
        }
    }
    engine.close()
    total.print(millis.sorted())
    // The JVM build keeps native threads alive after close.
    System.out.flush()
    Runtime.getRuntime().halt(0)
}

/** Reads each conversation in one go, as the app does when all of it is new. */
private suspend fun conversations(model: File, backend: ComputeBackend, file: File, shard: Int, shards: Int, show: Boolean) {
    val engine = LiteRtLmEngine.load(model.path, model.name, backend, File(System.getProperty("java.io.tmpdir"), "chuikanri-eval-cache-$backend").apply { mkdirs() }.path)
    val validator = ClaimValidator(Corpus.profile.aliases)
    val deriver = ItemDeriver(Corpus.profile, ZoneId.of("UTC"))
    val rules = ConversationSet.Score()
    val both = ConversationSet.Score()
    var usable = 0
    val millis = ArrayList<Long>()
    val cases = ConversationSet(file.readText()).cases.filterIndexed { i, _ -> i % shards == shard - 1 }
    for (case in cases) {
        val batch = Batch(case.conversation, case.messages)
        val generation = engine.generate(GenerationRequest(Prompts.EXTRACTION_SYSTEM, Prompts.extraction(batch, Corpus.profile.aliases), Schemas.EXTRACTION, 900, 90_000))
        millis += generation.millis
        val checked = validator.extraction(generation.text, batch, model.name)
        if (checked.usable) usable++
        rules.add(case, deriver.derive(mapOf(case.conversation to case.messages)))
        val items = deriver.derive(mapOf(case.conversation to case.messages), checked.claims)
        both.add(case, items)
        if (show) items.filter { it.priority <= Priority.P1 }.forEach { println("${case.number}\t${it.origin}\t${it.summary}\t=> ${it.aiSummary}") }
    }
    engine.close()
    if (show) both.mistakes.forEach(::println)
    println("RESULT cases=${cases.size} valid_json=$usable p50_ms=${millis.sorted()[millis.size / 2]}")
    println("RESULT ${rules.line("rules_")}")
    println("RESULT ${both.line("both_")}")
}

private fun messages(file: File) = file.readLines().mapIndexed { i, line ->
    val (label, place, sender, text) = line.split('\t')
    val direct = place == "dm"
    LabeledCase(
        id = "${file.nameWithoutExtension}-${i + 1}",
        conversation = SyntheticConversation(
            if (direct) ConversationKind.DM else ConversationKind.CHANNEL, if (direct) sender else place,
            listOf(SyntheticMessage(sender, text.replace("\\n", "\n"), 5)),
        ),
        mine = if (label == "MINE") setOf(0) else emptySet(),
    )
}

private class Tally(var tp: Int = 0, var fp: Int = 0, var fn: Int = 0) {
    fun add(found: Set<Int>, wanted: Set<Int>) {
        tp += (found intersect wanted).size
        fp += (found - wanted).size
        fn += (wanted - found).size
    }

    override fun toString() = "tp=$tp fp=$fp fn=$fn"
}

private class Score {
    var cases = 0
    var failures = 0
    var validJson = 0
    var claims = 0
    var rejected = 0
    var corrected = 0
    var falseP0 = 0
    val rules = Tally()
    val both = Tally()

    /** What the model says without any help from the rules. The app never works that way. */
    val alone = Tally()

    fun print(ms: List<Long>) {
        fun percentile(p: Double) = if (ms.isEmpty()) null else ms[(ceil(p * ms.size).toInt() - 1).coerceIn(ms.indices)]
        println("RESULT cases=$cases engine_failures=$failures valid_json=$validJson raw_claims=$claims rejected=$rejected corrected=$corrected false_p0=$falseP0")
        println("RESULT p1_rules_only[$rules] p1_rules_and_model[$both] asks_model_only[$alone]")
        println("RESULT latency_ms n=${ms.size} p50=${percentile(0.5)} p95=${percentile(0.95)}")
    }
}

private fun materialize(case: LabeledCase): Pair<Conversation, List<Observation>> {
    val now = Instant.parse("2026-12-24T12:00:00Z")
    val c = case.conversation
    val conversation = Conversation(
        id = "eval-${case.id}", source = "synthetic", workspace = Corpus.WORKSPACE, workspaceStatedByUser = false, kind = c.kind,
        channel = c.title.removePrefix("#").takeIf { c.kind == ConversationKind.CHANNEL }, label = c.title,
    )
    return conversation to c.messages.mapIndexed { i, m ->
        val at = now.minusSeconds(m.minutesAgo * 60)
        Observation("${case.id}-$i", conversation.id, conversation.id, m.sender, false, m.text, false, at, TimeSource.MESSAGE, at, Identity.STABLE)
    }
}
