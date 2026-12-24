package io.github.arcbjorn.chuikanri.core

import io.github.arcbjorn.chuikanri.core.model.Conversation
import io.github.arcbjorn.chuikanri.core.model.ConversationKind
import io.github.arcbjorn.chuikanri.core.model.EvidenceRole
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
            can you test the login page?|it's merged
            can you review the slides when they are ready?|the slides are ready
            can you tell the customer when the refund is done?|the refund is done
            can you check the export job?|that worked last time
            can you check the report page?|now it loads forever
            can you check the export job?|now it runs into a timeout
            can you sign the contract?|I'll drop it off at your desk
            can you review the offer?|you can skip that section with the prices
            can you review #42?|you can ignore that warning, it is old
            can you review #42?|ignore that warning, it is old
            can you call the hotel about our booking?|I can't cancel it online
            can you check the order with the printer?|or should we cancel it?
            can you merge it when the tests are green?|the tests are green now
        """.trimIndent().lines().map { it.split('|') }
        val wrong = cases.flatMap { (ask, next) ->
            listOf(1, 30).filter { items(DM, 0 says ask, it says next).of(0)?.priority != Priority.P1 }.map { "$ask | $next | $it" }
        }
        assertEquals(Priority.P1, items(DM, 0 says "can you test the login page?", 12 says "I fixed it this morning").of(0)?.priority)
        // Half an hour later these would mean that nothing is left to do.
        val soon = listOf("can you test the login page?" to "I fixed it this morning", "can you sign the contract?" to "I already signed it", "can you review #42?" to "Omar already approved it")
            .filter { (ask, next) -> items(DM, 0 says ask, 1 says next).of(0)?.priority != Priority.P1 }.map { "$it" }
        check("must stay at the top", wrong + soon)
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
            // What was said last was no request, but it is what the answer is for.
            listOf(ask, 30.from("Lena", "my badge does not open the door"), 32.from("Omar", "I'll take care of it")),
            listOf(ask, 30.from("Lena", "where is the projector?"), 31.from("Omar", "found it")),
            listOf(ask, 40.from("Buildbot", "build failed on main"), 45.from("Omar", "fixed")),
            listOf(ask, 60.from("Kim", "the staging login is broken"), 70.from("Kim", "thanks for the quick fix @omar")),
            // One of several has done their part.
            listOf(0.from("Kim", "we need two approvals, @ada and @omar please approve the budget"), 5.from("Omar", "done")),
            listOf(0.from("Kim", "@omar @ada please send me your hours for November"), 5.from("Omar", "done")),
            listOf(0.from("Kim", "@ada @omar can you both sign the form?"), 5.from("Omar", "signed")),
            listOf(0.from("Kim", "@ada please review the budget, we need two approvals"), 5.from("Omar", "approved")),
            listOf(0.from("Kim", "Omar and @ada, please send me your hours"), 5.from("Omar", "done")),
            listOf(0.from("Kim", "@ada can you review the coupon change?"), 70.from("Kim", "thanks for the quick fix @omar")),
            // Half of it, or something else
            listOf(0.from("Kim", "@ada can you review the coupon change?"), 3.from("Omar", "the first part is already merged")),
            listOf(0.from("Kim", "@ada can you review the coupon change?"), 3.from("Omar", "I already reviewed the first half")),
            listOf(0.from("Kim", "@ada can you send me the invoice template?"), 10.from("Omar", "I sent you the wrong one earlier")),
            listOf(0.from("Kim", "@ada can you sign the contract?"), 10.from("Omar", "I can check that with legal")),
            listOf(ask, 10.from("Omar", "I'll take this call, brb")),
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

    @Test fun `news next to an end can be seen when the matter is closed`() {
        fun visible(c: Conversation, vararg lines: Line) = items(c, *lines).any { item ->
            item.priority <= Priority.P2 && item.evidence.any { it.observationId == "m${lines.lastIndex}" } &&
                Decisions.effective(item.priority, item.newsAt, Decision(Status.DONE, T0.plusSeconds(9 * 60)).takeIf { item.evidence.first().observationId == "m0" }, T0.plusSeconds(90_000)).status == Status.OPEN
        }
        val cases = """
            can you review the coupon change?|merged, the release goes out tonight at 8
            can you check the export job?|works again, turns out the certificate expires on Friday
            can you check the export job?|now it runs into a timeout
            can you unlock the invoice folder?|never mind, production is down
            can you review the coupon change?|all good, can you merge it now?
            can you send me the February numbers?|ignore that, can you send me the March numbers instead?
            can you send me the February numbers?|ignore that and send me the March numbers please
            can you send me the February numbers?|never mind can you send me the March numbers instead
            can you send me the February numbers?|sorry, ignore that, please send me the March numbers instead
            can you review the coupon change?|did you see that? the server room is flooded
            can you review the coupon change?|did you see this? https://example.com/incident/77
        """.trimIndent().lines().map { it.split('|') }
        check("must be visible", cases.filter { (ask, next) -> !visible(DM, 0 says ask, 60 says next) }.map { it.joinToString(" | ") })
        assertTrue(visible(DM, 0 says "can you approve the deploy?", 12 says "we're still blocked on the deploy"))
        assertTrue(visible(CHANNEL, 0.from("Kim", "we decided to hire two people for support"), 900.from("Omar", "we changed our minds, no trip to Berlin in March")))
        assertTrue(visible(CHANNEL, 0.from("Kim", "@ada can you review the coupon change?"), 60.from("Dana Fox", "merged. I need the budget for next year from everybody by Friday")))
        assertTrue(items(CHANNEL, 0.from("Kim", "@ada can you restart the export worker?"), 10.from("Omar", "I'm on it. The refunds for the whole of May look wrong to me")).of(1) != null)
        assertTrue(items(DM, 0 says "can you review the coupon change?", 60 says "fixed, the coupon page breaks for everybody").of(1) != null)
        assertTrue(items(CHANNEL, 0.from("Kim", "@ada can you restart the export worker?"), 10.from("Omar", "I'm on it. The refunds look wrong")).of(1) != null)
        val march = items(DM, 0 says "can you send me the February numbers?", 20 says "ignore that, can you send me the March numbers instead?")
        assertTrue(march.of(0).over())
        assertEquals(Priority.P1 to "can you send me the March numbers instead?", march.of(1)?.let { it.priority to it.summary })
        val lobby = items(DM, 0 says "can you review the coupon change?", 180 says "friendly reminder\nteam photo at 11 in the lobby")
        assertTrue(lobby.of(1) != null)
        assertEquals(listOf("m0"), lobby.of(0)?.evidence?.filter { it.role != EvidenceRole.LATER }?.map { it.observationId })
    }

    @Test fun `a request next to an end is open`() {
        for (text in listOf("scrap that\ncan you look at it again?", "scrap that. are you free tomorrow?", "it works again\nare you free tomorrow?"))
            assertEquals(text, Priority.P1, items(DM, 0 says "can you approve the deploy?", 1 says text).filter { d -> d.evidence.any { it.observationId == "m1" } }.minOf { it.priority })
    }

    @Test fun `taking something back asks for nothing new`() {
        for (text in listOf("all good, did it myself", "nvm, was my mistake", "never mind, please don't bother", "all sorted, let me know if you need anything", "please ignore my last message", "ignore my question")) {
            val items = items(DM, 0 says "can you unlock the invoice folder?", 20 says text)
            assertTrue(text, items.of(0).over())
            assertTrue(text, items.none { it.priority <= Priority.P1 })
        }
        assertEquals(Priority.P3, items(DM, 0 says "all set, please find the signed contract attached").single().priority)
    }

    @Test fun `a reminder that names its request is no second one`() {
        val items = items(DM, 0 says "can you review the coupon change?", 180 says "did you see this? we need the coupon change for the launch")
        assertEquals(1, items.count { it.priority <= Priority.P1 })
    }

    @Test fun `another problem opens nothing again`() {
        for (text in listOf("production is down again", "the payout job is failing again")) {
            val items = items(DM, 0 says "can you unlock the invoice folder?", 20 says "works now, thanks", 140 says text)
            assertTrue(text, items.of(0).over())
            assertTrue(text, items.of(2) != null)
        }
    }

    @Test fun `only a name in front of can you is a name`() {
        for (word in listOf("pls", "plz", "wait,", "quickly", "kindly")) for (first in listOf("@ada the export is empty", "@ada good morning!"))
            assertEquals("$word | $first", Owner.SELF, items(CHANNEL, 0.from("Kim", first), 1.from("Kim", "$word can you restart the export worker?")).first { d -> d.evidence.any { it.observationId == "m1" } }.owner)
        assertEquals(Priority.P1, items(CHANNEL, 0.from("Kim", "@ada good morning! pls can you restart the export worker?")).single().priority)
        assertEquals(Owner.SELF, items(CHANNEL, 0.from("Kim", "@ada thanks, that helps"), 1.from("Kim", "could you put it into the wiki as well?")).of(1)?.owner)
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
            listOf(0.from("Kim", "@ada morning"), 1.from("Kim", "jonas can you take the support shift tomorrow?")),
            listOf(0.from("Kim", "@ada the export is empty"), 1.from("Kim", "omar can you restart the worker?")),
            listOf(0.from("Kim", "@ada the header is merged, thanks"), 2.from("Kim", "can you all update your branches?")),
            listOf(0.from("Omar", "morning"), 0.from("Kim", "@ada the export is empty"), 1.from("Kim", "omar can you restart the worker?")),
        )
        check("not meant for Ada", cases.filter { c -> items(CHANNEL, *c.toTypedArray()).any { it.owner == Owner.SELF && it.evidence.first().observationId == "m${c.lastIndex}" } }.map { c -> c.joinToString(" | ") { it.text } })
    }

    @Test fun `a request and hundreds of reports stay quick and visible`() {
        val lines = listOf(0.from("Buildbot", "@ada please review #41 for the header")) + (1..3000).map { it.from("Buildbot", "Deployed service-${it % 7} to production") }
        val items = items(CHANNEL, *lines.toTypedArray())
        val millis = quickest(3_000) { items(CHANNEL, *lines.toTypedArray()) }
        assertTrue("$millis ms", millis < 3_000)
        assertTrue("${items.size}", items.size > 2_900)
    }

    @Test fun `hostile reminders are read quickly`() {
        for (text in listOf("gentle ".repeat(570), "just a ".repeat(570), "?".repeat(4000) + "a", "? ".repeat(2000) + "a")) {
            val millis = quickest(1_500) { items(DM, 0 says "can you review the coupon change?", 60 says text) }
            assertTrue("$millis ms ${text.take(9)}", millis < 1_500)
        }
    }
}
