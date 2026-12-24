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
        assertTrue(s.toString(), s.found >= 48 && s.wrong <= 1 && s.settledOnTop <= 1 && s.explained >= 36)
    }

    /** Raise the numbers when the rules get better. Never print or look at single mistakes of this set. */
    @Test fun `held out conversations`() {
        val s = measure("conversations-holdout")
        assertTrue(s.toString(), s.found >= 37 && s.wrong <= 2 && s.settledOnTop <= 6 && s.explained >= 29)
    }
}
