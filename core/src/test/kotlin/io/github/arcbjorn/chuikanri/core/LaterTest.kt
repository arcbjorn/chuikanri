package io.github.arcbjorn.chuikanri.core

import io.github.arcbjorn.chuikanri.core.model.Conversation
import io.github.arcbjorn.chuikanri.core.model.EvidenceRole
import io.github.arcbjorn.chuikanri.core.model.Priority
import io.github.arcbjorn.chuikanri.core.model.Status
import io.github.arcbjorn.chuikanri.core.rank.Decision
import io.github.arcbjorn.chuikanri.core.rank.Decisions
import io.github.arcbjorn.chuikanri.core.rank.DerivedItem
import io.github.arcbjorn.chuikanri.core.rank.ItemIdentity
import io.github.arcbjorn.chuikanri.core.rank.NoteCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What was written after a request is shown with it, because only a person can tell what most of it means. */
class LaterTest {
    private class Line(val minute: Long, val sender: String, val text: String)

    private fun Int.from(sender: String, text: String) = Line(toLong(), sender, text)
    private infix fun Int.says(text: String) = Line(toLong(), "Sam Rivera", text)

    private fun items(c: Conversation, vararg lines: Line): List<DerivedItem> =
        derive(c, *lines.mapIndexed { i, l -> obs(l.text, c, l.sender, l.minute, id = "m$i") }.toTypedArray())

    private fun List<DerivedItem>.of(index: Int) = single { it.evidence.first().observationId == "m$index" }
    private val DerivedItem.later get() = notes.filter { it.code == NoteCode.LATER }.map { it.text }

    @Test fun `an end that no rule knows is shown and changes nothing`() {
        val item = items(DM, 0 says "can you find out why staging won't take my password?", 20 says "caps lock. I'm so sorry").of(0)
        assertEquals(listOf("Sam Rivera wrote later: “caps lock. I'm so sorry”"), item.later)
        assertEquals("nobody decides what it means", Priority.P1, item.priority)
        assertEquals("the card is still about the request", item.firstAt, item.lastAt)
        val done = Decision(Status.DONE, T0.plusSeconds(600))
        assertEquals("a remark opens nothing again", Status.DONE, Decisions.effective(item.priority, item.newsAt, done, T0.plusSeconds(9_000)).status)
        val role = item.evidence.single { it.observationId == "m1" }.role
        assertEquals("the message expires with the item and can be opened", EvidenceRole.LATER, role)
        assertFalse("a choice about the remark is none about the request", ItemIdentity.counts(role))
    }

    @Test fun `the remark keeps its own place`() {
        val items = items(DM, 0 says "can you find out why staging won't take my password?", 20 says "caps lock. I'm so sorry")
        assertEquals("caps lock. I'm so sorry", items.of(1).summary)
    }

    @Test fun `only the two latest are shown`() {
        val item = items(DM, 0 says "where is the invoice template?", 20 says "asked Kim as well", 40 says "Kim is on a train", 60 says "right, it was in the old wiki").of(0)
        assertEquals(listOf("Sam Rivera wrote later: “Kim is on a train … right, it was in the old wiki”"), item.later)
    }

    @Test fun `small talk is left out`() {
        val item = items(DM, 0 says "can you find out why staging won't take my password?", 20 says "caps lock. I'm so sorry", 21 says "haha", 25 says "have a nice evening!").of(0)
        assertEquals(listOf("Sam Rivera wrote later: “caps lock. I'm so sorry”"), item.later)
        assertEquals(emptyList<String>(), items(DM, 0 says "can you review the coupon change?", 900 says "good morning!").of(0).later)
    }

    @Test fun `whoever writes next is answering and the others are not`() {
        val ask = 0.from("Kim", "@ada where do I find the reseller price list?")
        val pinned = items(CHANNEL, ask, 2.from("Lena", "pinned here, second from the top"), 5.from("Omar", "lunch is here"), 6.from("Lena", "and the old one is in the wiki"))
        assertEquals(listOf("Lena wrote later: “pinned here, second from the top … and the old one is in the wiki”"), pinned.of(0).later)
        val named = items(CHANNEL, ask, 2.from("Lena", "my badge stays red"), 9.from("Omar", "@kim pinned here, second from the top"))
        assertTrue("${named.of(0).later}", named.of(0).later.last() == "Omar wrote later: “@kim pinned here, second from the top”")
    }

    @Test fun `a remark goes to the request it names`() {
        val items = items(DM, 0 says "can you review the coupon change?", 30 says "can you unlock the invoice folder?", 60 says "the coupon team says hello, they're done for today")
        assertEquals(1, items.of(0).later.size)
        assertEquals(emptyList<String>(), items.of(1).later)
    }

    @Test fun `a matter that seems settled shows what suggests it`() {
        val item = items(DM, 0 says "can you unlock the invoice folder?", 20 says "works now, thanks", 30 says "by the way, the office is lovely in the snow").of(0)
        assertEquals(Priority.P2, item.priority)
        assertEquals(listOf("Sam Rivera wrote later: “works now, thanks”"), item.later)
    }

    @Test fun `own words are shown as such and before those of others`() {
        val ask = obs("can you unlock the invoice folder?", DM, "Sam Rivera", 0, id = "m0")
        val own = obs("done, try again", DM, null, 10, id = "m1", self = true)
        assertEquals(listOf("You wrote later: “done, try again”"), derive(DM, ask, own).of(0).later)
        val named = own.copy(sender = "Ada Berg")
        val thanks = obs("ok", DM, "Sam Rivera", 12, id = "m2")
        assertEquals("a bare ok adds nothing", listOf("You wrote later: “done, try again”"), derive(DM, ask, named, thanks).of(0).later)
        val item = derive(DM, ask, own).of(0)
        assertEquals("a reply proves nothing", Priority.P1, item.priority)
    }

    @Test fun `own words in a channel belong to the request before them`() {
        val ask = obs("@ada where do I find the reseller price list?", CHANNEL, "Kim", 0, id = "m0")
        val lena = obs("maybe in the wiki", CHANNEL, "Lena", 2, id = "m1")
        val own = obs("pinned here, second from the top", CHANNEL, null, 5, id = "m2", self = true)
        assertEquals(listOf("Lena wrote later: “maybe in the wiki”", "You wrote later: “pinned here, second from the top”"), derive(CHANNEL, ask, lena, own).of(0).later)
    }

    @Test fun `an edited remark is shown and cited in its last version`() {
        val ask = obs("can you find out why staging won't take my password?", DM, "Sam Rivera", 0, id = "m0")
        val first = obs("caps lick", DM, "Sam Rivera", 20, id = "m1")
        val fixed = obs("caps lock. I'm so sorry", DM, "Sam Rivera", 20, id = "m2", revisionOf = "m1")
        val item = derive(DM, ask, first, fixed).of(0)
        assertEquals(listOf("Sam Rivera wrote later: “caps lock. I'm so sorry”"), item.later)
        assertEquals("the words can be found where the card points to", listOf("m2"), item.evidence.filter { it.role == EvidenceRole.LATER }.map { it.observationId })
    }

    @Test fun `a greeting hides nothing that names the matter`() {
        val items = items(DM, 0 says "can you check the ledger export?", 900 says "good morning! the ledger export looks fine today")
        assertEquals(1, items.of(0).later.size)
    }
}
