package io.github.arcbjorn.chuikanri.core

import io.github.arcbjorn.chuikanri.core.model.ConversationKind
import io.github.arcbjorn.chuikanri.core.model.Priority
import io.github.arcbjorn.chuikanri.core.model.Profile
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Measures the rules alone on invented messages that were written and labeled without knowledge of the
 * rules. The mistakes in "dev" and "dev2" were used to improve them, so only "holdout" says how well they
 * do on new messages. It was only ever used for its totals.
 */
class MessageSetTest {
    private enum class Label { MINE, NOTE, NOISE }

    private class Case(val label: Label, val place: String, val sender: String, val text: String)

    private class Result(val cases: List<Pair<Case, Label>>) {
        fun count(wanted: Label) = cases.count { it.first.label == wanted }
        fun count(wanted: Label, got: Label) = cases.count { it.first.label == wanted && it.second == got }
        val found get() = count(Label.MINE, Label.MINE)
        val missed get() = count(Label.MINE) - found
        val wrong get() = cases.count { it.second == Label.MINE } - found
        override fun toString() = "found=$found missed=$missed wrong=$wrong (${count(Label.NOISE, Label.MINE)} from noise) " +
            Label.entries.joinToString(" ") { w -> "$w>" + Label.entries.joinToString("/") { "${count(w, it)}" } }
    }

    private fun load(name: String) = checkNotNull(javaClass.getResourceAsStream("/messages/$name.tsv")).bufferedReader().readLines().map {
        val (label, place, sender, text) = it.split('\t')
        Case(Label.valueOf(label), place, sender, text.replace("\\n", "\n"))
    }

    private fun measure(cases: List<Case>) = Result(
        cases.map { c ->
            val place = if (c.place == "dm") conversation(ConversationKind.DM, c.sender) else conversation(ConversationKind.CHANNEL, c.place.removePrefix("#"))
            val item = derive(place, obs(c.text, place, c.sender), profile = Profile(aliases = listOf("Ada"))).single()
            c to when (item.priority) {
                Priority.P0, Priority.P1 -> Label.MINE
                Priority.P2 -> Label.NOTE
                Priority.P3 -> Label.NOISE
            }
        },
    )

    @Test fun `development messages`() = listOf("dev", "dev2").forEach { name ->
        val r = measure(load(name))
        println("$name $r")
        assertTrue(r.toString(), r.found >= r.count(Label.MINE) - 5 && r.wrong <= 1)
        r.cases.forEachIndexed { i, (c, got) -> if (got != c.label) println("${i + 1}\t${c.label}>$got\t${c.place}\t${c.text.take(160).replace("\n", " / ")}") }
    }

    @Test fun `held out messages`() {
        val r = measure(load("holdout"))
        println("holdout $r")
        // Raise these when the rules get better. Never look at single mistakes in this set.
        assertTrue(r.toString(), r.found >= 47 && r.wrong <= 1)
    }

    /** Anybody can send such a text, and the rules run on every message. */
    @Test fun `hostile text is read quickly`() {
        val parts = listOf("you ", "your a ", "ada ", "@ada ", "a", "? ", "is ", "what ", "i still really just ", "error ", "blocked on ", "we'll ", "looking for ", "moved a ", "in 10 ", "Sam, ", "\"", "`", "> a\n", "> ", "(", "1", "if you have a a ", "told a a ", ": ", "hey ", "hey, ", "also so ", "a.", "1-", "Sam and ", "INC-17 is ", "not been ", "haven't got ", "ci is ")
        val direct = conversation(ConversationKind.DM, "Sam")
        for (part in parts + parts.zipWithNext { a, b -> a + b }) {
            val text = part.repeat(4_000 / part.length)
            val start = System.nanoTime()
            derive(direct, obs(text, direct, "Sam"))
            val millis = (System.nanoTime() - start) / 1_000_000
            if (millis > 60) println("slow ${millis}ms ${part.trim()}")
            assertTrue("$millis ms for \"$part\"", millis < 1_000)
        }
    }
}
