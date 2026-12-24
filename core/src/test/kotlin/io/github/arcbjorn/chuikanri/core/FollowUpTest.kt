package io.github.arcbjorn.chuikanri.core

import io.github.arcbjorn.chuikanri.core.model.Conversation
import io.github.arcbjorn.chuikanri.core.model.ConversationKind
import io.github.arcbjorn.chuikanri.core.model.Owner
import io.github.arcbjorn.chuikanri.core.model.Priority
import io.github.arcbjorn.chuikanri.core.model.Status
import io.github.arcbjorn.chuikanri.core.rank.Decision
import io.github.arcbjorn.chuikanri.core.rank.Decisions
import io.github.arcbjorn.chuikanri.core.rank.DerivedItem
import io.github.arcbjorn.chuikanri.core.rank.ReasonCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What later messages must not do to a request. An open request that sinks is worse than a settled one that stays. */
class FollowUpTest {
    private class Line(val minute: Long, val sender: String, val text: String)

    private fun Int.from(sender: String, text: String) = Line(toLong(), sender, text)
    private infix fun Int.says(text: String) = Line(toLong(), "Sam Rivera", text)

    private fun items(c: Conversation, vararg lines: Line): List<DerivedItem> =
        derive(c, *lines.mapIndexed { i, l -> obs(l.text, c, l.sender, l.minute, id = "m$i") }.toTypedArray())

    /** The item whose main source is this message. */
    private fun List<DerivedItem>.of(index: Int) = singleOrNull { it.evidence.first().observationId == "m$index" }
    private fun DerivedItem?.over() = this != null && reasons.first().code.let { it == ReasonCode.SETTLED || it == ReasonCode.WITHDRAWN }

    private fun check(title: String, wrong: List<String>) = assertTrue("$title\n" + wrong.joinToString("\n"), wrong.isEmpty())

    @Test fun `explanations and symptoms end nothing`() {
        val cases = """
            can you review the coupon change?|no migration needed
            can you review the coupon change?|no need to test it, just read the code
            can you review the coupon change?|the coupon tests are green
            can you send me the numbers for the board?|no need to do it today
            can you check the export job?|I tried it myself but it times out
            can you look at the tablet in the lobby?|it turns off by itself
            can you sign the contract?|I got it from legal this morning
            can you sign the contract?|I'll do that
            can you review the contract?|sent you the file by mail
            can you review the contract?|got it, thanks!
            can you review my PR for the login page?|fixed the lint errors
            can you look at the login page?|the page loads again and again
            can you fix the login error?|the login error is back
            can you review the slides later today?|the slides are ready
            can you pick up the visitors at 10?|the visitors are here
            can you check the payout job?|the error rate of the payout job is up to 12%
            can you check the export?|just noticed the export also misses the totals
            can you fill in the tax form?|this explains how: https://example.com/tax
            can you send me the invoice template?|perfect, thanks!
            can you send me the invoice template?|tomorrow works, thanks!
            can you send me the invoice template?|I have the call at 3, thanks!
            can we get the sales numbers by noon?|thanks!
            when can I have the new contract?|thanks!
        """.trimIndent().lines().map { it.split('|') }
        val wrong = cases.flatMap { (ask, next) ->
            listOf(1, 30).filter { items(DM, 0 says ask, it says next).of(0)?.priority != Priority.P1 }.map { "$ask | $next | $it" }
        }
        check("must stay at the top", wrong)
        assertEquals(Priority.P1, items(DM, 0 says "can you review the coupon change?", 0 says "thanks for checking!").of(0)?.priority)
    }

    @Test fun `an answer to somebody else ends nothing`() {
        val ask = 0.from("Kim", "@ada can you restart the export worker?")
        val cases = listOf(
            listOf(ask, 2.from("Kim", "@omar can you check the invoice template?"), 5.from("Omar", "on it")),
            listOf(ask, 2.from("Kim", "@omar can you check the invoice template?"), 5.from("Omar", "done")),
            listOf(ask, 300.from("Omar", "@kim can you book the room?"), 302.from("Kim", "on it")),
            listOf(ask, 9.from("Omar", "Deployed search-service to production")),
            listOf(ask, 9.from("Omar", "I'll send it to you by mail in a minute")),
            listOf(0.from("Kim", "@ada can you review #42?"), 9.from("Buildbot", "Merged #88")),
            listOf(0.from("Kim", "@ada can you review #42?"), 9.from("Omar", "I fixed #88")),
        )
        check("must stay at the top", cases.filter { items(CHANNEL, *it.toTypedArray()).of(0)?.priority != Priority.P1 }.map { c -> c.joinToString(" | ") { it.text } })
    }

    @Test fun `what else a message says is not lost with the matter it ends`() {
        val cases = """
            can you review the coupon change?|thanks for the quick review! The payout job is failing since then, customers can't pay
            can you unlock the invoice folder?|never mind. We decided to move all invoices to the new archive
        """.trimIndent().lines().map { it.split('|') }
        for ((ask, next) in cases) {
            val items = items(DM, 0 says ask, 60 says next)
            assertTrue(next, items.of(0).over())
            assertEquals(next, Priority.P2, items.of(1)?.priority)
        }
        val quiet = items(DM, 0 says "can you send me the number of the caterer?", 60 says "never mind, found it. The new neighbours want to come along on Friday, about ten of them")
        assertTrue(quiet.of(0).over())
        assertTrue("it has a place of its own", quiet.of(1) != null)
        val channel = items(CHANNEL, 0.from("Kim", "@ada can you restart the export worker?"), 5.from("Omar", "I'm on it. By the way production is down since noon"))
        assertTrue(channel.of(0).over())
        assertTrue("${channel.of(1)?.priority}", channel.of(1)!!.priority <= Priority.P2)
    }

    @Test fun `remarks about something else keep their place`() {
        val bot = items(CHANNEL, 0.from("Buildbot", "@ada please review #41 for the header"), 1.from("Buildbot", "Nightly build failed on main"), 2.from("Buildbot", "Nightly build failed on release"))
        assertEquals(listOf(Priority.P2, Priority.P2), listOf(1, 2).map { bot.of(it)?.priority })
        val down = items(DM, 0 says "can you send me the invoice template?", 1 says "production is down", 2 says "production is down for all customers in Germany")
        assertEquals(listOf(Priority.P2, Priority.P2), listOf(1, 2).map { down.of(it)?.priority })
        val vague = items(DM, 0 says "the release of the new mobile app moves to Friday", 1 says "production is down", 2 says "can you have a look?")
        assertEquals("one of the two is named by the request, the other has its own place", 2, vague.count { it.priority <= Priority.P2 })
    }

    @Test fun `a request that starts like a reminder is a request`() {
        for (text in listOf(
            "Quick reminder! The offsite form closes tonight, please fill it in", "Friendly reminder\nplease send me your timesheet by Friday",
            "any news? also can you send me the March invoices?", "did you see that? production is down for all customers",
        )) assertEquals(text, Priority.P1, items(DM, 0 says "can you review the coupon change?", 180 says text).of(1)?.priority)
        val blocked = items(DM, 0 says "we're blocked on the invoice export", 120 says "any news?")
        assertEquals(Priority.P1, blocked.single().priority)
    }

    @Test fun `a second request in a row has its own place`() {
        for (text in listOf(
            "before you leave, can you lock the server room?", "for the audit, can you send me the March invoices?", "on my way, can you open the door?",
            "at 3 we have the audit call, can you join?", "if you have time, could you also restart the export worker?", "on Friday we have the audit, can you prepare the numbers?",
        )) {
            val items = items(DM, 0 says "can you review the coupon change?", 1 says text)
            assertEquals(text, listOf(Priority.P1, Priority.P1), listOf(0, 1).map { items.of(it)?.priority })
            assertEquals(text, null, items.of(0)?.deadline)
        }
    }

    @Test fun `a question without a subject does not take over an old request`() {
        val plants = items(CHANNEL, 0.from("Kim", "can someone water the plants on floor 4?"), 180.from("Kim", "@ada do you have a minute?"))
        assertEquals(Priority.P1 to Owner.SELF, plants.of(1)?.let { it.priority to it.owner })
        assertEquals("@ada do you have a minute?", plants.of(1)?.summary)
        assertEquals(Owner.UNCERTAIN, plants.of(0)?.owner)
        val look = items(CHANNEL, 0.from("Kim", "can someone water the plants on floor 4?"), 180.from("Kim", "@ada can you look at it?"))
        assertEquals(Owner.UNCERTAIN to Owner.SELF, look.of(0)?.owner to look.of(1)?.owner)
        val free = items(DM, 0 says "can you review the coupon change?", 120 says "are you free tomorrow?")
        assertEquals(null, free.of(0)?.deadline)
        assertEquals(Priority.P1, free.of(1)?.priority)
        val lunch = items(CHANNEL, 0.from("Kim", "lunch at 12:30 today, the tacos place"), 200.from("Omar", "@ada do you have a minute?"))
        assertEquals("@ada do you have a minute?", lunch.of(1)?.summary)
        val export = items(CHANNEL, 0.from("Kim", "the refund export is empty since this morning"), 6.from("Omar", "@ivan can you have a look?"), 12.from("Lena", "@ada can you check it too?"))
        assertEquals("Kim: the refund export is empty since this morning … @ada can you check it too?", export.of(2)?.summary)
    }

    @Test fun `a later message does not change what an earlier one meant`() {
        val lines = arrayOf(0 says "can you review the contract with the agency?", 30 says "can you unlock the invoice folder?", 40 says "never mind, found it")
        val before = items(DM, *lines)
        val after = items(DM, *lines, 180 says "any news?")
        for (items in listOf(before, after)) {
            assertEquals(Priority.P1, items.of(0)?.priority)
            assertTrue(items.of(1).over())
        }
        assertEquals(setOf("m0", "m3"), after.of(0)!!.evidence.map { it.observationId }.toSet())
        val minute = items(DM, 0 says "can you send me the contract?", 300 says "do you have a minute?", 360 says "got the contract, thanks!")
        assertEquals(Priority.P1, minute.of(1)?.priority)
    }

    @Test fun `it was not over after all`() {
        for (text in listOf("hm no, still locked", "spoke too soon, it is locked again", "still not working", "sorry, same error again")) {
            val item = items(DM, 0 says "can you unlock the invoice folder?", 20 says "works now, thanks", 25 says text).of(0)
            assertEquals(text, Priority.P1, item?.priority)
            assertEquals(text, "m2", item!!.evidence.last().observationId)
            val done = Decision(Status.DONE, T0.plusSeconds(22 * 60))
            assertEquals(text, Status.OPEN, Decisions.effective(item.priority, item.newsAt, done, T0.plusSeconds(3600)).status)
        }
    }

    @Test fun `naming somebody is not speaking to them`() {
        val cases = listOf(
            listOf(0.from("Kim", "@ada is on holiday until Monday"), 1.from("Kim", "can you take the customer call?")),
            listOf(0.from("Kim", "thanks @ada, that fixed it"), 1.from("Kim", "where is the new offer template?")),
            listOf(0.from("Kim", "thanks @ada for the fix"), 1.from("Kim", "we're stuck with the deploy though")),
            listOf(0.from("Kim", "the build is red, cc @ada"), 1.from("Kim", "can you revert your commit?")),
            listOf(0.from("Kim", "talked to @ada, she is fine with the new layout"), 1.from("Kim", "can you merge it then?")),
            listOf(0.from("Kim", "@ada the export is empty"), 1.from("Kim", "omar can you restart the worker?")),
        )
        check("not meant for Ada", cases.filter { c -> items(CHANNEL, *c.toTypedArray()).any { it.owner == Owner.SELF && it.evidence.first().observationId == "m1" } }.map { c -> c.joinToString(" | ") { it.text } })
    }

    @Test fun `a request and hundreds of reports stay quick and visible`() {
        val lines = listOf(0.from("Buildbot", "@ada please review #41 for the header")) + (1..3000).map { it.from("Buildbot", "Deployed service-${it % 7} to production") }
        val start = System.nanoTime()
        val items = items(CHANNEL, *lines.toTypedArray())
        val millis = (System.nanoTime() - start) / 1_000_000
        assertTrue("$millis ms", millis < 3_000)
        assertTrue("${items.size}", items.size > 2_900)
    }

    @Test fun `hostile reminders are read quickly`() {
        for (text in listOf("gentle ".repeat(570), "just a ".repeat(570), "?".repeat(4000) + "a", "? ".repeat(2000) + "a")) {
            val start = System.nanoTime()
            items(DM, 0 says "can you review the coupon change?", 60 says text)
            val millis = (System.nanoTime() - start) / 1_000_000
            assertTrue("$millis ms ${text.take(9)}", millis < 1_500)
        }
    }
}
