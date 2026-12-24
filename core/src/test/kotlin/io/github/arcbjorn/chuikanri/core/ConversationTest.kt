package io.github.arcbjorn.chuikanri.core

import io.github.arcbjorn.chuikanri.core.model.Conversation
import io.github.arcbjorn.chuikanri.core.model.ConversationKind
import io.github.arcbjorn.chuikanri.core.model.Evidence
import io.github.arcbjorn.chuikanri.core.model.EvidenceRole
import io.github.arcbjorn.chuikanri.core.model.ItemKind
import io.github.arcbjorn.chuikanri.core.model.Observation
import io.github.arcbjorn.chuikanri.core.model.Owner
import io.github.arcbjorn.chuikanri.core.model.Priority
import io.github.arcbjorn.chuikanri.core.model.Status
import io.github.arcbjorn.chuikanri.core.rank.Claim
import io.github.arcbjorn.chuikanri.core.rank.Decision
import io.github.arcbjorn.chuikanri.core.rank.Decisions
import io.github.arcbjorn.chuikanri.core.rank.DerivedItem
import io.github.arcbjorn.chuikanri.core.rank.ItemDeriver
import io.github.arcbjorn.chuikanri.core.rank.ItemIdentity
import io.github.arcbjorn.chuikanri.core.rank.NoteCode
import io.github.arcbjorn.chuikanri.core.rank.ReasonCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What several messages mean together. One message on its own is covered by [RankingTest]. */
class ConversationTest {
    private class Line(val minute: Long, val text: String, val sender: String)

    private infix fun Int.says(text: String) = Line(toLong(), text, "Sam Rivera")
    private fun Int.from(sender: String, text: String) = Line(toLong(), text, sender)

    private fun observed(c: Conversation, lines: List<Line>): List<Observation> = lines.mapIndexed { i, l -> obs(l.text, c, l.sender, l.minute, id = "m$i") }
    private fun items(c: Conversation, vararg lines: Line): List<DerivedItem> = derive(c, *observed(c, lines.toList()).toTypedArray())
    private fun List<DerivedItem>.mine() = filter { it.priority == Priority.P1 }
    private val DerivedItem.sources get() = evidence.map { it.observationId }.toSet()

    @Test fun `a vague request takes its subject from the message before it`() {
        val item = items(DM, 0 says "the refund export is empty since this morning", 1 says "can you have a look?").single()
        assertEquals("the refund export is empty since this morning … can you have a look?", item.summary)
        assertEquals(Priority.P1 to Owner.SELF, item.priority to item.owner)
        assertEquals(listOf(EvidenceRole.PRIMARY, EvidenceRole.CONTEXT), item.evidence.map { it.role })
        assertEquals("m1", item.evidence.first().observationId)
    }

    @Test fun `a vague request takes its subject from the message after it`() {
        val item = items(DM, 0 says "hey, do you have a minute?", 1 says "the refund export is empty since this morning").single()
        assertEquals("hey, do you have a minute? … the refund export is empty since this morning", item.summary)
        val asked = items(DM, 0 says "got a sec?", 1 says "can you restart the export worker?").single()
        assertEquals("can you restart the export worker?", asked.summary)
        assertEquals(setOf("m0", "m1"), asked.sources)
    }

    @Test fun `the subject can be a sentence of the same message`() {
        assertEquals("The big ladder is still with your team. Can you bring it back?", items(DM, 0 says "Hello! The big ladder is still with your team. Can you bring it back?").single().summary)
    }

    @Test fun `a very short question brings the message that says most`() {
        val lines = arrayOf(0 says "hi there", 0 says "we order the desk lamps for the new office today", 1 says "no idea what fits", 1 says "colour?", 2 says "they have black and white")
        assertEquals("we order the desk lamps for the new office today … colour?", items(DM, *lines).mine().single().summary)
        assertEquals("@Ada? The caterer needs the number before lunch.", items(CHANNEL, 0.from("Kim", "@Ada? The caterer needs the number before lunch.")).single().summary)
    }

    @Test fun `points of a list are requests of their own`() {
        val items = items(DM, 0 says "two things", 1 says "1) can you review the coupon change?", 1 says "2) what was the name of the backup script")
        assertEquals(listOf("can you review the coupon change?", "what was the name of the backup script"), items.mine().map { it.summary })
        assertEquals("2) what was the name of the backup script".substringAfter(") "), items.mine().last().evidence.first().quote)
    }

    @Test fun `the wording of the model has to be better than the captured words`() {
        val lines = observed(CHANNEL, listOf(0.from("Kim", "the refund export is empty since this morning"), 1.from("Kim", "@ada how many customers are affected?")))
        fun title(summary: String, vararg cited: Int) = ItemDeriver(PROFILE, PARIS).derive(
            mapOf(CHANNEL to lines),
            listOf(Claim("c", CHANNEL.id, ItemKind.REQUEST, summary, Owner.SELF, cited.map { Evidence(lines[it].id, EvidenceRole.PRIMARY, lines[it].text) }, "test")),
        ).single { it.priority == Priority.P1 }.aiSummary
        assertEquals("Count the customers with an empty refund export", title("Count the customers with an empty refund export", 1, 0))
        assertEquals("turned around", null, title("Tell Ada how many customers are affected", 1))
        assertEquals("turned around", null, title("Ask for the number of affected customers", 1))
        assertEquals("talks about the user", null, title("Find out if the user knows the number of customers", 1))
        assertEquals("says nothing", null, title("Have a look at it", 1))
        assertEquals("not the request", null, title("The refund export is empty", 0))
    }

    @Test fun `what the model takes for a request is only apart when it says enough`() {
        fun mine(remark: String): Int {
            val lines = observed(DM, listOf(0 says "can you review the coupon change?", 1 says remark))
            val claim = Claim("c", DM.id, ItemKind.REQUEST, "Do it", Owner.SELF, listOf(Evidence("m1", EvidenceRole.PRIMARY, remark)), "test")
            return ItemDeriver(PROFILE, PARIS).derive(mapOf(DM to lines), listOf(claim)).mine().size
        }
        assertEquals(1, mine("only the null check in the parser"))
        assertEquals(1, mine("Three people, the older lady walks slowly, so better take the lift."))
        assertEquals(2, mine("The board wants one slide on payment reliability. I know you hate slides. It's one slide. Wednesday morning is when I present"))
    }

    @Test fun `remarks around a request have no item of their own`() {
        val item = items(DM, 0 says "can you review the coupon change?", 1 says "it only touches the rounding", 2 says "Omar wrote most of it").single()
        assertEquals("can you review the coupon change?", item.summary)
        assertEquals(setOf("m0", "m1", "m2"), item.sources)
        // What is worth knowing keeps its place as well.
        assertEquals(2, items(DM, 0 says "can you review the coupon change?", 1 says "the release goes out tonight").size)
        val kinds = items(DM, 0 says "we decided to drop the old login page", 1 says "can you update the help text?").map { it.kind }.toSet()
        assertEquals(setOf(ItemKind.DECISION, ItemKind.REQUEST), kinds)
    }

    @Test fun `separate requests stay separate`() {
        assertEquals(2, items(DM, 0 says "can you review the coupon change?", 1 says "also please send me the invoice template").mine().size)
        val apart = items(CHANNEL, 0.from("Kim", "@ada can you review the coupon change?"), 1.from("Omar", "@ada can you send the invoice template?")).mine()
        assertEquals(listOf(1, 1), apart.map { it.evidence.size })
    }

    @Test fun `a new matter is not lost behind the request before it`() {
        val ask = 0 says "can you review the coupon change?"
        for (text in listOf(
            "free at 4?", "still stuck on the webhook signature thing, nothing I try works and you wrote that part",
            "If you have ten minutes this afternoon I'd really appreciate a second pair of eyes on the ledger query, it returns duplicates",
        )) for (gap in listOf(1, 30)) {
            val items = items(DM, ask, gap says text).mine()
            assertEquals("$text $gap", setOf("m0", "m1"), items.map { it.evidence.first().observationId }.toSet())
        }
        // This one is about the request.
        assertEquals(1, items(DM, ask, 1 says "could you look at it today?").mine().size)
    }

    @Test fun `a pause or another person ends a thought`() {
        val later = items(DM, 0 says "the office is closed on Friday by the way", 90 says "can you review the coupon change?")
        assertEquals(setOf("m1"), later.mine().single().sources)
        // Without a subject it still means what was written last.
        assertEquals("the export is empty … can you have a look?", items(DM, 0 says "the export is empty", 90 says "can you have a look?").single().summary)
        assertEquals("can you have a look?", items(DM, 0 says "the export is empty", 600 says "can you have a look?").mine().single().summary)
    }

    @Test fun `you means the person who was just spoken to`() {
        val mine = items(CHANNEL, 0.from("Kim", "@ada the export is empty again"), 0.from("Kim", "any idea why?"), 2.from("Omar", "can you share the log?"))
        assertEquals("@ada the export is empty again", mine.mine().single().summary)
        assertEquals(setOf("m0", "m1"), mine.mine().single().sources)
        assertEquals("somebody else asks somebody", Owner.UNCERTAIN, mine.single { it.sender == "Omar" }.owner)
        val other = items(CHANNEL, 0.from("Kim", "Omar, the export is empty again"), 0.from("Kim", "can you check the worker?"))
        assertTrue(other.toString(), other.none { it.owner == Owner.SELF || it.owner == Owner.UNCERTAIN })
    }

    @Test fun `a vague request in a channel can mean what somebody else wrote`() {
        val items = items(CHANNEL, 0.from("Kim", "the refund export is empty since this morning"), 2.from("Omar", "@ada can you have a look?"))
        assertEquals("Kim: the refund export is empty since this morning … @ada can you have a look?", items.mine().single().summary)
        assertEquals("the other message keeps its place", 2, items.size)
    }

    @Test fun `several people are asked at once`() {
        for (text in listOf("@omar @ada is anything still using the old worker?", "I need the hours from both of you, Omar and Ada")) {
            assertEquals(text, 1, items(CHANNEL, 0.from("Kim", text)).mine().size)
        }
    }

    @Test fun `a reminder belongs to the request`() {
        for (nudge in listOf("any news?", "?", "bump", "did you get a chance to look at it?", "just a gentle reminder", "can you check it please?")) {
            val item = items(DM, 0 says "can you review the coupon change?", 120 says nudge).single()
            assertEquals(nudge, "can you review the coupon change?", item.summary)
            assertTrue(nudge, item.notes.any { it.code == NoteCode.REPEATED })
            assertEquals(nudge, T0.plusSeconds(120 * 60), item.askedAt)
        }
        assertEquals("nothing to remind of", Priority.P1, items(DM, 0 says "any news?").single().priority)
    }

    @Test fun `what is settled leaves the top but stays`() {
        val ask = 0 says "can you unlock the invoice folder?"
        for (end in listOf(
            "found it, thanks!", "never mind", "works now, ty", "ok i'm in, thanks", "scrap that", "no longer needed", "got it from Omar", "Omar has unlocked it in the meantime, all sorted",
            "I see the invoice folder now, thank you", "the folder is back", "thanks for the quick help... I mean, thanks for the quick fix!", "it works again", "he changed his mind", "no need for the folder any more",
        )) {
            val item = items(DM, ask, 20 says end).single { it.kind == ItemKind.REQUEST }
            assertEquals(end, Priority.P2, item.priority)
            assertTrue(end, item.reasons.first().code.let { it == ReasonCode.SETTLED || it == ReasonCode.WITHDRAWN })
            assertEquals(end, setOf("m0", "m1"), item.sources)
        }
    }

    @Test fun `what only looks settled stays at the top`() {
        val ask = 0 says "can you unlock the invoice folder?"
        for (text in listOf(
            "thanks in advance!", "thanks!", "no rush", "no need to hurry", "all good on my side", "it still doesn't work", "don't forget it please", "I already sent the invoice to finance", "fixed the login page on the staging server, by the way",
            "I'll send it to the customer at five", "thanks for the photos yesterday", "I can also ask Omar if that is easier", "ok", "the invoice was paid twice",
        )) {
            for (minute in listOf(1, 30)) {
                val item = items(DM, ask, minute says text).filter { "m0" in it.sources }
                assertEquals("$minute $text", Priority.P1, item.single().priority)
            }
        }
        val thread = conversation(ConversationKind.THREAD, "payments")
        for (text in listOf("I'll have a look too", "can't do it, sorry", "good question", "not my area")) {
            assertEquals(text, 1, items(thread, 0.from("Kim", "@ada can you restart the export worker?"), 3.from("Omar", text)).mine().size)
        }
    }

    @Test fun `news about something else settles nothing`() {
        for (text in listOf(
            "usability test results are in: nobody finds the invoice download. 7 people, 0 found it",
            "please ignore the alert you just got, I was testing the pager",
            "Looking for two more engineers who'd like to join interviews this autumn. No experience needed, I'll train you.",
            "I was asking myself why the test is slow, then I saw I have started it two times, haha",
            "ada showed me the trick with the replay tool, saved me half a day",
        )) {
            val item = items(CHANNEL, 0.from("Kim", "@ada can you review the coupon change?"), 30.from("Kim", text)).first { "m0" in it.sources }
            assertEquals(text, Priority.P1, item.priority)
        }
    }

    @Test fun `somebody else can take it over`() {
        for (text in listOf("I'm on it", "i'll do it", "already restarted, was stuck", "I've fixed it", "fixed, it was out of memory")) {
            val item = items(CHANNEL, 0.from("Kim", "@ada can you restart the export worker?"), 3.from("Omar", text)).single { it.kind == ItemKind.REQUEST }
            assertEquals(text, ReasonCode.SETTLED, item.reasons.first().code)
        }
    }

    @Test fun `thanks after a question mean an answer`() {
        fun first(vararg lines: Line) = items(DM, *lines).first { "m0" in it.sources }.priority
        assertEquals(Priority.P2, first(0 says "where is the invoice template?", 20 says "thanks!"))
        assertEquals("in advance", Priority.P1, first(0 says "where is the invoice template?", 0 says "thanks!"))
        assertEquals("maybe only a promise", Priority.P1, first(0 says "can you send the invoice template?", 20 says "thanks!"))
        val channel = items(CHANNEL, 0.from("Kim", "@ada where is the invoice template?"), 9.from("Kim", "thanks Omar"))
        assertEquals("for somebody else", 1, channel.mine().size)
    }

    @Test fun `the end goes to the request that it names`() {
        val items = items(DM, 0 says "did my parcel arrive?", 10 says "please send me the login for the archive", 20 says "the parcel is here, all good")
        assertEquals("please send me the login for the archive", items.mine().single().summary)
        // When it names none of several, nothing is touched.
        assertEquals(2, items(DM, 0 says "did my parcel arrive?", 10 says "please send me the login for the archive", 20 says "solved!").mine().size)
        val next = items(DM, 0 says "can you merge the footer change?", 20 says "merged, ty. Can you look at the header change?")
        assertEquals("merged, ty. Can you look at the header change?".substringAfter(". "), next.mine().single().summary)
    }

    @Test fun `asking again brings it back`() {
        val item = items(DM, 0 says "can you restart the export worker?", 20 says "works again, thanks!", 60 says "can you look at it again?").single()
        assertEquals(Priority.P1, item.priority)
        assertFalse(item.reasons.any { it.code == ReasonCode.SETTLED })
    }

    @Test fun `a message that arrives after the decision is not hidden in a closed item`() {
        val lines = listOf(0 says "can you help me with something?", 2 says "the refund export is empty")
        val before = items(DM, lines[0]).single()
        val done = Decision(Status.DONE, before.newsAt.plusSeconds(30))
        val after = items(DM, *lines.toTypedArray()).single()
        assertEquals(Status.DONE, Decisions.effective(before.priority, before.newsAt, done, T0).status)
        assertEquals(Status.OPEN, Decisions.effective(after.priority, after.newsAt, done, T0.plusSeconds(600)).status)
        // Something with a place of its own reopens nothing.
        val decided = items(DM, lines[0], 2 says "we decided to drop the old login page").single { it.kind == ItemKind.REQUEST }
        assertEquals(before.newsAt, decided.newsAt)
    }

    @Test fun `a choice about a remark does not count for the request after it`() {
        val lines = listOf(0 says "the refund export is empty", 1 says "can you have a look?", 2 says "it is for the audit")
        fun named(count: Int, known: List<ItemIdentity.Existing>) = ItemIdentity.assign(items(DM, *lines.take(count).toTypedArray()), known).single()
        fun known(name: Pair<String, DerivedItem>) = listOf(ItemIdentity.Existing(name.first, name.second.evidence.filter { ItemIdentity.counts(it.role) }.map { it.observationId }.toSet()))
        val remark = named(1, emptyList())
        val request = named(2, known(remark))
        assertNotEquals(remark.first, request.first)
        assertEquals("the request itself keeps its name", request.first, named(3, known(request)).first)
    }

    @Test fun `asking again after the end counts more than the end`() {
        val item = items(DM, 0 says "can you review #42?", 20 says "reviewed and merged, thanks", 60 says "something is off, can you look at #42 again?").first { "m0" in it.sources }
        assertEquals(Priority.P1, item.priority)
        assertFalse(item.reasons.any { it.code == ReasonCode.SETTLED })
    }

    @Test fun `a bot reports many things in a row`() {
        val items = items(CHANNEL, 0.from("buildbot", "@ada please review #41, new coupon rules"), 1.from("buildbot", "Nightly build failed on main"), 2.from("buildbot", "Deployed the search service to production"))
        assertEquals(1, items.mine().size)
        assertEquals("what is worth knowing is not hidden behind a request", 2, items.count { it.priority == Priority.P2 })
    }

    @Test fun `a deadline can come after the request`() {
        val item = items(DM, 0 says "can you review the coupon change?", 1 says "it has to be out before 3pm").single()
        assertEquals("before 3pm", item.deadline?.literal)
        assertTrue(item.reasons.any { it.code == ReasonCode.DEADLINE })
    }

    @Test fun `an answer to one person does not turn the next call into theirs`() {
        val call = items(CHANNEL, 0.from("Kim", "@omar thanks, fixed"), 1.from("Kim", "please fill in the timesheets by Friday")).single { it.kind == ItemKind.REQUEST }
        assertEquals(Owner.UNCERTAIN, call.owner)
    }

    /** A channel in which everybody asks, explains and reports all day long. */
    @Test fun `a busy channel is ranked quickly`() {
        val words = listOf("export", "coupon", "invoice", "folder", "worker", "header", "parcel", "archive", "login", "template")
        val all = (0 until 6_000).map { i ->
            val thing = words[i % 7] + " " + words[i * 3 % 10]
            val text = listOf("can you check the $thing?", "the $thing is back, thanks", "merged the $thing", "found it, thanks", "?", "can you have a look at it?", "the $thing is empty")[i * 5 % 7]
            obs(text, CHANNEL, "Person ${i % 11}", i / 4L, id = "b$i")
        }
        val deriver = ItemDeriver(PROFILE, PARIS)
        deriver.derive(mapOf(CHANNEL to all))
        val start = System.nanoTime()
        val items = deriver.derive(mapOf(CHANNEL to all))
        val millis = (System.nanoTime() - start) / 1_000_000
        println("busy channel: ${millis} ms, ${items.size} items")
        assertTrue("$millis ms", millis < 1_500)
    }

    @Test fun `every message is cited by some item in any order of arrival`() {
        val lines = listOf(0 says "hey", 0 says "the export is empty", 1 says "can you check?", 2 says "it blocks the payout", 40 says "found it", 41 says "but the header is broken", 42 says "?", 90 says "thanks!")
        val all = observed(DM, lines)
        for (seen in 1..all.size) for (o in listOf(all.take(seen), all.takeLast(seen))) {
            assertEquals(o.map { it.id }.toSet(), derive(DM, *o.shuffled().toTypedArray()).flatMap { it.sources }.toSet())
        }
    }
}
