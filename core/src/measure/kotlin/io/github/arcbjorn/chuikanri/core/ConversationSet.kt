package io.github.arcbjorn.chuikanri.core

import io.github.arcbjorn.chuikanri.core.model.Conversation
import io.github.arcbjorn.chuikanri.core.model.ConversationKind
import io.github.arcbjorn.chuikanri.core.model.EvidenceRole
import io.github.arcbjorn.chuikanri.core.model.Identity
import io.github.arcbjorn.chuikanri.core.model.Observation
import io.github.arcbjorn.chuikanri.core.model.Priority
import io.github.arcbjorn.chuikanri.core.model.TimeSource
import io.github.arcbjorn.chuikanri.core.rank.DerivedItem
import io.github.arcbjorn.chuikanri.core.rank.NoteCode
import java.time.Instant

/**
 * Whole conversations that were written and labeled by someone who does not know the rules, see docs/BENCHMARK.md.
 * People spread one thought over several messages, remind, change their minds and say thanks. Lines that Ada
 * wrote are left out, because Slack does not notify her about them. Used by the tests and by ":eval".
 */
class ConversationSet(tsv: String) {
    /** One thing that Ada was asked for: the lines that ask, those that explain it, and those that show it is settled. */
    class Matter(val lines: Map<Int, String>) {
        val open = lines.values.none { it == "over" }
        val context = lines.filterValues { it == "about" }.keys
    }

    class Case(val number: Int, val conversation: Conversation, val messages: List<Observation>, val labels: List<String>) {
        val matters = labels.flatMapIndexed { i, l -> LABEL.matchEntire(l)?.let { m -> listOf(Triple(m.groupValues[2], i, m.groupValues[1])) }.orEmpty() }
            .groupBy({ it.first }, { it.second to it.third }).values.map { Matter(it.toMap()) }
    }

    class Score {
        /** Matters that still need Ada, and how many of them are at the top. */
        var asked = 0; var found = 0
        /** Those that are not at the top because a later message was taken for their end. The worst mistake of all. */
        var sunk = 0
        /** Further entries at the top for a matter that is already there. */
        var twice = 0
        /** Entries at the top that belong to nothing Ada was asked for. */
        var wrong = 0
        /** Matters that later messages settled, and how many of them still stay at the top. */
        var settled = 0; var settledOnTop = 0
        /** How many of those show the message that settled it. And how many open ones show something that was written later. */
        var endShown = 0; var laterShown = 0
        /** Open ones that show the end of something else. That could make somebody think they are done. */
        var misled = 0
        /** Matters found that need another message to be understood, and how many entries bring one along. */
        var unclear = 0; var explained = 0
        /** Messages that are worth knowing whatever happens to the request, and how many of them have an entry of their own. */
        var news = 0; var newsSeen = 0
        val mistakes = ArrayList<String>()

        fun add(case: Case, items: List<DerivedItem>) {
            val top = items.filter { it.priority <= Priority.P1 }
            val order = case.messages.withIndex().associate { (i, o) -> o.id to i }
            val cited = top.map { item -> item.evidence.filter { it.role != EvidenceRole.LATER }.mapNotNull { order[it.observationId] } }
            fun note(what: String) {
                mistakes += "$what ${case.number} (${case.conversation.kind} ${case.conversation.label})\n" +
                    items.joinToString("") { "      ${it.priority} ${it.summary} ${it.evidence.map { e -> order[e.observationId] }} ${it.reasons.map { r -> r.code }}\n" } +
                    case.messages.indices.joinToString("\n") { "   $it ${case.labels[it]}\t${case.messages[it].sender}: ${case.messages[it].text.replace("\n", " / ")}" }
            }

            val later = top.map { item ->
                val shown = item.notes.filter { it.code == NoteCode.LATER }.joinToString(" ") { it.text }
                case.messages.indices.filter { i -> case.messages[i].text.replace(SPACE, " ").take(SHOWN) in shown }
            }
            val taken = HashSet<Int>()
            for (matter in case.matters) {
                val here = cited.indices.filter { i -> cited[i].any(matter.lines::containsKey) }
                taken += here
                if (!matter.open) {
                    settled++
                    // What settled it can be worth knowing for another reason as well.
                    val ends = matter.lines.filterValues { it == "end" }.keys.ifEmpty { case.labels.indices.filter { case.labels[it] == "news" }.toSet() }
                    // One entry can hold an open and a settled matter.
                    if (here.any { i -> case.matters.none { it.open && cited[i].any(it.lines::containsKey) } }) {
                        settledOnTop++
                        if (here.any { i -> later[i].any(ends::contains) }) endShown++ else note("SETTLED")
                    }
                    continue
                }
                asked++
                if (here.isEmpty()) {
                    val sank = items.any { item -> item.reasons.any { it.code.name in OVER } && item.evidence.any { it.role != EvidenceRole.LATER && order[it.observationId] in matter.lines } }
                    if (sank) sunk++
                    note(if (sank) "SUNK" else "MISSED")
                    continue
                }
                found++
                if (here.any { later[it].isNotEmpty() }) laterShown++
                if (here.any { i -> later[i].any { l -> l !in matter.lines && case.labels[l].startsWith("end") } }) { misled++; note("MISLED") }
                if (here.size > 1) { twice += here.size - 1; note("TWICE") }
                if (matter.context.isNotEmpty()) {
                    unclear++
                    if (here.any { i -> cited[i].any(matter.context::contains) }) explained++ else note("UNEXPLAINED")
                }
            }
            for ((i, label) in case.labels.withIndex()) if (label == "news") {
                news++
                if (items.any { it.priority <= Priority.P2 && order[it.evidence.first().observationId] == i }) newsSeen++ else note("UNSEEN")
            }
            val none = cited.indices - taken
            if (none.isNotEmpty()) { wrong += none.size; note("WRONG") }
        }

        fun line(prefix: String = "") = listOf(
            "asked" to asked, "found" to found, "missed" to asked - found, "sunk" to sunk, "twice" to twice, "wrong" to wrong,
            "settled" to settled, "still_on_top" to settledOnTop, "end_shown" to endShown, "later_shown" to laterShown, "misled" to misled, "needs_context" to unclear, "with_context" to explained,
            "news" to news, "news_seen" to newsSeen,
        ).joinToString(" ") { (name, value) -> "$prefix$name=$value" }

        override fun toString() = line()
    }

    val cases: List<Case> = tsv.trim().split(Regex("\n\\s*\n")).mapIndexed { i, block ->
        val head = block.lineSequence().first().removePrefix("# ")
        val name = head.substringAfter(' ')
        val kind = when (head.substringBefore(' ')) {
            "dm" -> ConversationKind.DM
            "group" -> ConversationKind.GROUP_DM
            "channel" -> ConversationKind.CHANNEL
            else -> ConversationKind.THREAD
        }
        val place = Conversation(
            id = "set-${i + 1}", source = "synthetic", workspace = "Acme", workspaceStatedByUser = false, kind = kind,
            channel = name.takeIf { kind == ConversationKind.CHANNEL || kind == ConversationKind.THREAD }, label = name,
        )
        val lines = block.lines().drop(1).map { it.split('\t') }.filter { it[2] != "ada" }
        Case(
            i + 1, place,
            lines.mapIndexed { n, (time, sender, _, text) ->
                val at = DAY.plusSeconds(time.substringBefore(':').toLong() * 3_600 + time.substringAfter(':').toLong() * 60 + n)
                Observation("${place.id}-$n", place.id, place.id, sender, false, text.replace("\\n", "\n"), false, at, TimeSource.MESSAGE, at.plusSeconds(2), Identity.STABLE)
            },
            lines.map { it[2] },
        )
    }

    fun score(rank: (Case) -> List<DerivedItem>) = Score().also { score -> cases.forEach { score.add(it, rank(it)) } }

    private companion object {
        val SPACE = Regex("\\s+")
        /** Enough letters to tell which message is shown. */
        const val SHOWN = 30
        val OVER = setOf("SETTLED", "WITHDRAWN")
        val LABEL = Regex("(ask|about|over|end)(\\d)")
        val DAY: Instant = Instant.parse("2026-12-23T00:00:00Z")
    }
}
