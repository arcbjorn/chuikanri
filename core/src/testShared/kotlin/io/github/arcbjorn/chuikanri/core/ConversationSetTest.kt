package io.github.arcbjorn.chuikanri.core

import io.github.arcbjorn.chuikanri.core.model.Profile
import io.github.arcbjorn.chuikanri.core.rank.ItemDeriver
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationSetTest {
    private fun measure(name: String) = ItemDeriver(Profile(aliases = listOf("Ada")), PARIS).let { deriver ->
        ConversationSet(checkNotNull(javaClass.getResourceAsStream("/messages/$name.tsv")).bufferedReader().readText())
            .score { deriver.derive(mapOf(it.conversation to it.messages)) }.also { println("$name $it") }
    }

    @Test fun `development conversations`() {
        val s = measure("conversations-dev")
        s.mistakes.forEach(::println)
        assertTrue(s.toString(), s.found >= 48 && s.sunk == 0 && s.wrong <= 1 && s.settledOnTop <= 5 && s.explained >= 35)
        assertTrue(s.toString(), s.endShown >= 5 && s.misled == 0)
    }

    @Test fun `development messages after a request`() {
        val s = measure("followups-dev")
        s.mistakes.forEach(::println)
        assertTrue(s.toString(), s.found >= 67 && s.sunk == 0 && s.wrong <= 3 && s.newsSeen >= 10)
        assertTrue(s.toString(), s.endShown >= 36 && s.misled <= 1)
    }

    @Test fun `held out messages after a request`() {
        val s = measure("followups-holdout")
        assertTrue(s.toString(), s.found >= 68 && s.sunk == 0 && s.wrong == 0 && s.newsSeen >= 10)
        assertTrue(s.toString(), s.endShown >= 33 && s.misled <= 1)
    }

    /** Raise the numbers when the rules get better. Never print or look at single mistakes of this set. */
    @Test fun `held out conversations`() {
        val s = measure("conversations-holdout")
        assertTrue(s.toString(), s.found >= 37 && s.sunk == 0 && s.wrong <= 2 && s.settledOnTop <= 9 && s.explained >= 29)
        assertTrue(s.toString(), s.endShown >= 6 && s.misled <= 1)
    }
}
