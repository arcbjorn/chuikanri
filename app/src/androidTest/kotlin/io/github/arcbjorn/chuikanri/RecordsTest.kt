package io.github.arcbjorn.chuikanri

import io.github.arcbjorn.chuikanri.model.StateNames
import io.github.arcbjorn.chuikanri.store.CaptureSettings
import io.github.arcbjorn.chuikanri.store.StateRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import io.github.arcbjorn.chuikanri.store.CoverageRow
import io.github.arcbjorn.chuikanri.core.schedule.GapReason
import io.github.arcbjorn.chuikanri.capture.CaptureController
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.arcbjorn.chuikanri.core.capture.Shape
import io.github.arcbjorn.chuikanri.core.capture.SkipReason
import io.github.arcbjorn.chuikanri.core.capture.SnapshotMessage
import io.github.arcbjorn.chuikanri.core.model.Priority
import io.github.arcbjorn.chuikanri.core.model.Scope
import io.github.arcbjorn.chuikanri.core.model.ScopeMode
import io.github.arcbjorn.chuikanri.core.model.Status
import io.github.arcbjorn.chuikanri.core.model.WorkspaceRule
import io.github.arcbjorn.chuikanri.core.schedule.BriefKind
import io.github.arcbjorn.chuikanri.core.schedule.Retention
import io.github.arcbjorn.chuikanri.store.AppSettings
import io.github.arcbjorn.chuikanri.store.Records
import io.github.arcbjorn.chuikanri.ui.Reader
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

@RunWith(AndroidJUnit4::class)
class RecordsTest {
    private val box = Sandbox()
    private val clock = TestClock()
    private val start = clock.now
    private val settings = capturing(start)

    @After fun clean() = box.close()

    private fun run(block: suspend (Records) -> Unit) = runBlocking {
        val store = box.store()
        checkNotNull(store.update { settings }) { "store did not open: ${store.state.value}" }
        checkNotNull(store.write(store.currentGeneration) { block(it) })
        Unit
    }

    private fun reader(r: Records, s: AppSettings = settings) = Reader(r, flowOf(s), clock, { ZoneOffset.UTC })
    private suspend fun Records.put(text: String, minutesAgo: Long = 0, sender: String = "Mika", s: AppSettings = settings, workspace: String? = "Acme") =
        ingest(dm(text, clock.now.minus(Duration.ofMinutes(minutesAgo)), sender, "k-$sender-$text", workspace), ADAPTER, s, clock.now)

    @Test fun aNotificationBecomesARankedItemWithItsEvidence() = run { r ->
        r.put("Ada, can you review #42 today? We're blocked.")
        r.deriveAll(settings, clock.now, ZoneOffset.UTC)
        val item = reader(r).today.first().top.single()
        assertEquals(Priority.P1, item.priority)
        assertEquals("today", item.deadline?.literal)
        assertTrue(item.evidence.single().quote in "Ada, can you review #42 today? We're blocked.")
    }

    @Test fun repostsStayOneAndRealRepeatsStayTwo() = run { r ->
        fun m(text: String, second: Long) = SnapshotMessage("Mika", text, start.minusSeconds(100 - second), false)
        suspend fun post(vararg m: SnapshotMessage) = r.ingest(dm("", start).copy(messages = m.toList()), ADAPTER, settings, start).stored
        assertEquals(2, post(m("A", 1), m("B", 2)))
        assertEquals(1, post(m("A", 1), m("B", 2), m("C", 3)))
        assertEquals(0, post(m("A", 1), m("B", 2), m("C", 3)))
        assertEquals(2, post(m("A", 1), m("B", 2), m("C", 3), m("OK", 4), m("OK", 5)))
    }

    /** Android can end the process at any time and tells nobody. */
    @Test fun timeAfterTheProcessDiedIsNotCovered() = run { r ->
        val died = start.minus(Duration.ofHours(2))
        r.dao.insertCoverage(CoverageRow(start = start.minus(Duration.ofHours(3)), aliveAt = died, end = null, endReason = null))
        val capture = CaptureController(box, box.store(), CoroutineScope(Dispatchers.Default), clock, { ZoneOffset.UTC }) { _, _, _ -> }
        capture.alive(r, start)
        val row = r.dao.coverage().first().single()
        assertEquals(died.toEpochMilli() to GapReason.PROCESS_ENDED, row.end?.toEpochMilli() to row.endReason)
        r.dao.insertCoverage(CoverageRow(start = start, aliveAt = start, end = null, endReason = null))
        clock.advance(Duration.ofMinutes(20))
        capture.alive(r, clock.now)
        val own = r.dao.coverage().first().last()
        assertEquals("the period of this process goes on", clock.now.toEpochMilli() to null, own.aliveAt.toEpochMilli() to own.end)
    }

    @Test fun shapesAreCountedForWhatIsInScopeOrUnplaced() = run { r ->
        val scoped = settings.copy(scope = Scope(ScopeMode.SELECTED, listOf(WorkspaceRule("Acme", allConversations = true))))
        r.put("one", s = scoped)
        r.put("two", s = scoped, workspace = null)
        r.put("three", s = scoped, workspace = "Globex")
        val counts = reader(r, scoped).counts(start.minus(Duration.ofHours(2))).first()
        assertEquals(2, counts[Shape.NOTIFICATION.counter])
        assertEquals(1, counts[Shape.WORKSPACE_NAMED.counter])
        assertEquals(1, counts[SkipReason.OUT_OF_SCOPE.name])
        assertEquals(1, counts[SkipReason.WORKSPACE_UNKNOWN.name])
    }

    @Test fun decisionsSurviveAnotherAnalysisAndANewRequestReopens() = run { r ->
        r.put("Ada, please review #42", 30)
        r.deriveAll(settings, clock.now, ZoneOffset.UTC)
        val id = reader(r).items.first().single().id
        r.decide(id, Status.DONE, clock.now)
        r.correctPriority(id, Priority.P3, clock.now)
        r.deriveAll(settings, clock.now, ZoneOffset.UTC)
        reader(r).items.first().single().let {
            assertEquals(id, it.id)
            assertEquals(Status.DONE, it.status)
            assertTrue(it.corrected)
        }
        clock.advance(Duration.ofMinutes(5))
        r.put("Ada, please review #42 again")
        r.deriveAll(settings, clock.now, ZoneOffset.UTC)
        val again = reader(r).items.first().filter { it.status == Status.OPEN }
        assertEquals(1, again.size)
        assertTrue("reopened items say why", again.single().explanation != null || again.single().id != id)
    }

    /** One thought in several messages. The title then holds words of two messages, and both can expire. */
    @Test fun aVagueRequestBringsItsSubjectAndLosesItWithTheMessage() = run { r ->
        r.put("the refund export is empty", 30)
        r.settle(clock.now, ZoneOffset.UTC)
        val remark = reader(r).items.first().single()
        r.correctPriority(remark.id, Priority.P3, clock.now)
        r.decide(remark.id, Status.DISMISSED, clock.now)
        clock.advance(Duration.ofMinutes(1))
        r.put("can you have a look?")
        r.settle(clock.now, ZoneOffset.UTC)
        val ask = reader(r).items.first().single()
        assertEquals("the refund export is empty … can you have a look?", ask.title)
        assertEquals("choices about the remark are not about the request", Priority.P1 to Status.OPEN, ask.priority to ask.status)

        clock.advance(Duration.ofHours(settings.retentionHours.toLong()).minusMinutes(10))
        assertEquals("nothing that cites an expired message is shown", emptyList<Any>(), reader(r).items.first())
        assertTrue(r.purge(settings, clock.now, ZoneOffset.UTC))
        val left = reader(r).items.first().single()
        assertEquals(ask.id, left.id)
        assertEquals("can you have a look?", left.title)
    }

    /** Without times of their own, messages of one notification all get the same one. */
    @Test fun messagesWithTheSameTimeKeepTheirOrder() = run { r ->
        for (n in 1..8) {
            val lines = listOf("the refund export is empty", "should be around 900", "can you have a look?").map { SnapshotMessage("Kim $n", it, start.minusSeconds(60), false) }
            r.ingest(dm("", start, sender = "Kim $n").copy(messages = lines), ADAPTER, settings, start)
        }
        r.settle(clock.now, ZoneOffset.UTC)
        val items = reader(r).items.first()
        assertEquals(List(8) { "the refund export is empty … can you have a look?" }, items.map { it.title })
        for (item in items) {
            val shown = reader(r).messages(item.evidence.map { it.observationId }, settings)
            assertEquals(listOf("the refund export is empty", "should be around 900", "can you have a look?"), shown.map { it.text })
        }
    }

    @Test fun whatSeemsSettledComesLast() = run { r ->
        r.put("can you unlock the invoice folder today?", 50)
        r.put("found it, thanks!", 30)
        r.put("does anyone know why the build is slow?", 20, sender = "Kim")
        r.put("Ada, please review #42", 10, sender = "Sam")
        r.settle(clock.now, ZoneOffset.UTC)
        val today = reader(r).today.first()
        assertEquals(emptyList<String>(), today.top.filter { it.over }.map { it.title })
        assertEquals("can you unlock the invoice folder today?", today.reply.last().title)
        assertEquals("A later message suggests that this is settled", today.reply.last().reasons.first())
        r.correctPriority(today.reply.last().id, Priority.P1, clock.now)
        assertEquals("its deadline counts again", "can you unlock the invoice folder today?", reader(r).today.first().top.first().title)
    }

    /** Most ends are for the user to recognize. The words are shown with the request, and nothing else follows from them. */
    @Test fun whatWasWrittenLaterIsShownWithTheRequest() = run { r ->
        r.put("can you find out why staging rejects my password?", 50)
        r.settle(clock.now, ZoneOffset.UTC)
        val before = reader(r).items.first().single()
        assertEquals(emptyList<String>(), before.later)
        r.put("caps lock. I'm so sorry", 30)
        r.settle(clock.now, ZoneOffset.UTC)
        val ask = reader(r).items.first().first { it.id == before.id }
        assertEquals(listOf("Mika wrote later: “caps lock. I'm so sorry”"), ask.later)
        assertEquals("it still counts as open and rests on one message", Triple(Priority.P1, Status.OPEN, 1), Triple(ask.priority, ask.status, ask.sources))
        assertEquals("both can be read", 2, reader(r).messages(ask.evidence.map { it.observationId }, settings).size)
        r.decide(ask.id, Status.DONE, clock.now)
        clock.advance(Duration.ofMinutes(5))
        r.put("coffee is on me tomorrow")
        r.settle(clock.now, ZoneOffset.UTC)
        assertEquals("a remark does not open it again", Status.DONE, reader(r).items.first().first { it.id == ask.id }.status)
    }

    /** Slack holds notifications back while somebody is active at a computer, so a message can arrive long after it was sent. */
    @Test fun aMessageThatArrivesLateIsStillNews() = run { r ->
        r.put("Ada, please review #42", 30)
        r.deriveAll(settings, clock.now, ZoneOffset.UTC)
        r.decide(reader(r).items.first().single().id, Status.DONE, clock.now)
        val looked = clock.now
        clock.advance(Duration.ofMinutes(8))
        // Sent before the user looked and decided, delivered after.
        r.put("Ada, #42 has changed, please review it again", 12)
        r.put("Ada, can you check the rollout?", 10, "Jun")
        r.deriveAll(settings, clock.now, ZoneOffset.UTC)
        val items = reader(r).items.first()
        assertEquals(setOf("Mika", "Jun"), items.filter { it.status == Status.OPEN }.map { it.sender }.toSet())
        assertTrue(items.all { it.lastAt.isBefore(looked) && it.arrivedAt.isAfter(looked) })
    }

    @Test fun briefsFollowThePriorityTheUserSetAndKnowWhatIsNew() = run { r ->
        // Long enough that nothing expires on the way, whatever time it is now.
        val settings = settings.copy(retentionHours = 72)
        r.put("Ada, please review #42", 30)
        r.put("Ada, can you check the rollout?", 30, "Jun")
        r.deriveAll(settings, clock.now, ZoneOffset.UTC)
        r.correctPriority(reader(r, settings).items.first().single { it.sender == "Jun" }.id, Priority.P3, clock.now)
        // Every slot of the last day is covered, so that what follows is a digest.
        val zone = ZoneOffset.UTC
        val noon = clock.now.atZone(zone).toLocalDate().plusDays(1).atTime(11, 0).toInstant(zone)
        val first = checkNotNull(r.createDueBrief(settings, noon, zone))
        assertEquals("both arrived before it", 1, first.relevant)
        // Small talk makes a digest due. It does not make anything new.
        clock.now = noon.plus(Duration.ofMinutes(90))
        r.put("thanks!", 0, "Kim", settings)
        r.deriveAll(settings, clock.now, zone)
        val chatter = checkNotNull(r.createDueBrief(settings, noon.plus(Duration.ofMinutes(125)), zone))
        assertEquals(io.github.arcbjorn.chuikanri.core.schedule.BriefKind.DIGEST, chatter.due.kind)
        assertEquals(1 to 0, chatter.relevant to chatter.fresh)
        clock.now = noon.plus(Duration.ofMinutes(200))
        r.put("Ada, can you approve the refund?", 120, "Lea", settings)
        r.deriveAll(settings, clock.now, zone)
        val news = checkNotNull(r.createDueBrief(settings, noon.plus(Duration.ofMinutes(255)), zone))
        assertEquals("sent before the last digest, arrived after it", 2 to 1, news.relevant to news.fresh)
    }

    @Test fun aWithdrawnNotificationIsAHintUntilItComesBack() = run { r ->
        val snapshot = dm("Ada, please review #42", clock.now)
        suspend fun changed() = r.settle(clock.now, ZoneOffset.UTC).isNotEmpty()
        r.ingest(snapshot, ADAPTER, settings, clock.now)
        val container = Records.containerId(snapshot.sourceId, snapshot.key)
        r.withdraw(container, clock.now)
        assertTrue(changed())
        reader(r).items.first().single().let {
            assertTrue(it.withdrawn)
            assertEquals(Status.OPEN to Priority.P1, it.status to it.priority)
            assertFalse("a hint is no contradiction", it.conflicting)
        }
        r.withdraw(container, clock.now)
        assertFalse("nothing left to change", changed())
        r.ingest(snapshot, ADAPTER, settings, clock.now)
        assertTrue(changed())
        assertFalse(reader(r).items.first().single().withdrawn)
        r.ingest(snapshot, ADAPTER, settings, clock.now)
        assertFalse("a repost changes nothing", changed())
    }

    @Test fun expiredMessagesDisappearEvenWhenCleanupIsLate() = run { r ->
        r.put("Ada, please review #42", 23 * 60)
        r.put("Ada, please check the rollout", 60, "Jun")
        r.deriveAll(settings, clock.now, ZoneOffset.UTC)
        assertEquals(2, reader(r).items.first().size)
        clock.advance(Duration.ofHours(2))
        // Nothing has been purged yet. Reading has to apply the limit on its own.
        assertEquals(listOf("Jun"), reader(r).items.first().map { it.sender })
        val cutoff = Retention.cutoff(clock.now, 24)
        assertEquals(1, r.search(io.github.arcbjorn.chuikanri.core.ask.SearchFilter(), emptyList(), cutoff).total)
        assertTrue(r.purge(settings, clock.now, ZoneOffset.UTC))
        assertEquals(1, r.dao.observations(Instant.EPOCH, 10).size)
        assertEquals(1, r.dao.allConversations().size)
        // The same old notification is posted again. It must not come back to life.
        val old = clock.now.minus(Duration.ofHours(25))
        val result = r.ingest(dm("Ada, please review #42", old), ADAPTER, settings, clock.now)
        assertEquals(0, result.stored)
    }

    @Test fun hiddenUnknownAndForeignContentIsCountedButNeverStored() = run { r ->
        val narrow = settings.copy(scope = Scope(ScopeMode.SELECTED, listOf(WorkspaceRule("Acme", channels = listOf("infra")))))
        assertEquals(SkipReason.WORKSPACE_UNKNOWN, r.put("secret plan", s = narrow, workspace = null).skipped)
        assertEquals(SkipReason.OUT_OF_SCOPE, r.put("Acme: secret plan", s = narrow, workspace = "Other").skipped)
        r.put("You have a new message", s = narrow, sender = "Slack")
        assertEquals(0, r.dao.observations(Instant.EPOCH, 10).size)
        assertEquals(0, r.dao.allConversations().size)
        val counts = reader(r).counts(start.minusSeconds(7200)).first()
        assertEquals(1, counts[SkipReason.WORKSPACE_UNKNOWN.name])
        assertEquals(1, counts[SkipReason.OUT_OF_SCOPE.name])
    }

    @Test fun narrowingTheScopeRemovesWhatNoLongerFits() = run { r ->
        r.put("Ada, please review #42", 5)
        r.put("Ada, please pay the bill", 5, "Kim", workspace = "Side Project")
        r.deriveAll(settings, clock.now, ZoneOffset.UTC)
        val narrow = settings.copy(scope = Scope(ScopeMode.SELECTED, listOf(WorkspaceRule("Acme", allConversations = true))))
        r.saveSettings(narrow)
        r.settle(clock.now, ZoneOffset.UTC)
        assertEquals(listOf("Mika"), r.dao.observations(Instant.EPOCH, 10).map { it.sender })
        assertEquals(listOf("Mika"), reader(r).items.first().map { it.sender })
    }

    /** The older message arrives second. It used to take the name of the request, which then disappeared. */
    @Test fun aLateMessageHidesNoRequest() = run { r ->
        r.put("We changed our minds. Ada, can you pull the branch?", 5)
        r.settle(clock.now, ZoneOffset.UTC)
        val request = reader(r).items.first().single()
        r.decide(request.id, Status.DONE, clock.now)
        clock.advance(Duration.ofMinutes(10))
        r.put("We decided to go with Postgres.", 20)
        repeat(3) {
            r.settle(clock.now, ZoneOffset.UTC)
            val items = reader(r).items.first().filter { it.priority < Priority.P3 }
            assertEquals("$items", 2, items.size)
            assertEquals("the decision stays with the request", listOf(Priority.P1), items.filter { it.status == Status.DONE }.map { it.priority })
            r.put("Thanks, round $it", 1)
        }
    }

    /** The clock ran three days ahead for a while. What was noted in that time must not block anything afterwards. */
    @Test fun aClockThatRanAheadLeavesNothingBehind() = run { r ->
        val real = clock.now
        clock.advance(Duration.ofDays(3))
        r.put("Ada, please review #42", 1)
        r.settle(clock.now, ZoneOffset.UTC)
        r.decide(reader(r).items.first().single().id, Status.DONE, clock.now)
        r.markSeen(Instant.EPOCH, clock.now, settings, clock.now)
        assertTrue(r.createDueBrief(settings, clock.now, ZoneOffset.UTC) != null)
        r.saveSettings(settings.copy(capture = settings.capture.pause(clock.now).start(clock.now.plusSeconds(60))))
        clock.advance(Duration.ofMinutes(2))
        r.count("X", 1, clock.now)

        clock.now = real.plus(Duration.ofMinutes(5))
        assertTrue(r.correctTimes(clock.now))
        assertFalse("once is enough", r.correctTimes(clock.now))
        r.settle(clock.now, ZoneOffset.UTC)
        val item = reader(r, r.settingsNow()).items.first().single()
        assertEquals(Status.DONE, item.status)
        assertTrue("${item.lastAt}", !item.lastAt.isAfter(clock.now) && item.lastAt.isAfter(real.minusSeconds(600)))
        assertEquals("a new request is new", 1, r.put("Ada, #42 is still waiting, can you review it?", s = r.settingsNow()).stored)
        r.settle(clock.now, ZoneOffset.UTC)
        assertEquals(Status.OPEN, reader(r, r.settingsNow()).items.first().first().status)
        assertTrue("news can be seen again", !r.lastSeen()!!.isAfter(clock.now))
        assertEquals("no brief from the future", 0, r.dao.briefsNow().size)
        val day = generateSequence(clock.now) { it.plus(Duration.ofMinutes(30)) }.take(49).mapNotNull { at -> runBlocking { r.createDueBrief(settings, at, ZoneOffset.UTC) } }.toList()
        assertTrue("the briefs of the next day are made", day.map { it.due.kind }.containsAll(listOf(BriefKind.MORNING, BriefKind.CLOSEOUT)))
        val consent = r.settingsNow().capture.periods.last()
        assertEquals("it begins again now", clock.now.toEpochMilli() to null, consent.from to consent.to)
    }

    /** Consent only ever shrinks. When a period really ended is unknown, so nothing more may come in through it. */
    @Test fun aWrongClockNeverWidensConsent() {
        val now = start.plus(Duration.ofHours(4))
        val limit = now.plus(Duration.ofMinutes(10))
        fun at(hour: Long) = start.plus(Duration.ofHours(hour))
        fun allowed(c: CaptureSettings) = (-30L..80L).filter { c.windows().contains(at(it)) }

        // One day ahead: paused at 1 and turned on again at 3.
        val ahead = CaptureSettings().start(at(0)).pause(at(25)).start(at(27))
        assertEquals("only from now on", (4L..80L).toList(), allowed(ahead.shrunk(limit, now)))
        assertTrue(ahead.shrunk(limit, now).running)
        // Paused while it was ahead. It stays paused, and no period goes on into the future.
        val paused = CaptureSettings().start(at(24)).pause(at(26)).shrunk(limit, now)
        assertEquals(true to emptyList<Long>(), paused.paused to allowed(paused))
        assertTrue("paused is not turned off", paused.enabled)
        // What is right stays as it is.
        val right = CaptureSettings().start(at(0)).pause(at(1)).start(at(2))
        assertEquals(right, right.shrunk(limit, now))
    }

    /** Android ends a process whenever it likes, also between storing a message and ranking it. */
    @Test fun nothingStaysUnrankedWhenTheProcessEndedTooEarly() = run { r ->
        suspend fun shown() = reader(r).items.first().map { it.sender }.sortedBy { it }
        r.put("Ada, please review #42", 5)
        assertEquals("only stored so far", emptyList<String>(), shown())
        assertEquals(listOf(Priority.P1), r.settle(clock.now, ZoneOffset.UTC).map { it.second.priority })
        assertEquals(listOf("Mika"), shown())
        assertEquals("nothing is owed any more", 0, r.settle(clock.now, ZoneOffset.UTC).size)

        r.put("Ada, please pay the bill", 4, "Kim", workspace = "Side Project")
        r.derive(r.dao.allConversations().first { it.workspace == "Side Project" }.partition, settings, clock.now, ZoneOffset.UTC)
        assertEquals("ranked in the normal way", 0, r.settle(clock.now, ZoneOffset.UTC).size)

        // The new scope was saved, and then the process ended.
        r.saveSettings(settings.copy(scope = Scope(ScopeMode.SELECTED, listOf(WorkspaceRule("Acme", allConversations = true)))))
        r.settle(clock.now, ZoneOffset.UTC)
        assertEquals(listOf("Mika"), r.dao.observations(Instant.EPOCH, 10).map { it.sender })
        assertEquals(listOf("Mika"), shown())
    }

    /** New rules and another time zone count for what is stored already, without waiting for the next message. */
    @Test fun anUpdateRanksWhatIsAlreadyThere() = run { r ->
        r.put("Ada, please review #42", 5)
        r.settle(clock.now, ZoneOffset.UTC)
        val row = r.dao.itemsIn(r.dao.allConversations().single().partition).single()
        r.decide(row.id, Status.DONE, clock.now)
        // As older rules might have left it.
        r.dao.putItems(listOf(row.copy(priority = Priority.P3)))
        assertEquals("the same app ranks nothing twice", 0, r.settle(clock.now, ZoneOffset.UTC).size)
        r.dao.putState(StateRow(StateNames.RANKED_BY, 1))
        assertEquals("another version does", 1, r.settle(clock.now, ZoneOffset.UTC).size)
        val item = reader(r).items.first().single()
        assertEquals("what the user decided stays", Triple(row.id, Priority.P1, Status.DONE), Triple(item.id, item.rulePriority, item.status))
        assertEquals(0, r.settle(clock.now, ZoneOffset.UTC).size)
        assertEquals("another time zone", 1, r.settle(clock.now, ZoneOffset.ofHours(9)).size)
    }

    /** Should a message ever end the process while it is ranked, it must not do so at every start. */
    @Test fun rankingIsNotTriedForever() = run { r ->
        r.put("Ada, please review #42", 5)
        val owed = r.dao.owed().single()
        // As if the process had ended before the result was saved, so that only the count is there.
        suspend fun after(attempts: Long) = r.dao.putState(owed.copy(value = attempts)).let { r.settle(clock.now, ZoneOffset.UTC).size }
        assertEquals(listOf(1, 1, 0), listOf(after(1), after(2), after(3)))
        assertEquals(0, r.dao.owed().size)
        r.put("Ada, please pay the bill", 4)
        assertEquals("a new message is a new reason", 2, r.settle(clock.now, ZoneOffset.UTC).size)
    }

    @Test fun messagesFromAPauseAreNotFilledIn() = run { r ->
        val before = start.minus(Duration.ofHours(3))
        val paused = settings.copy(capture = settings.capture.pause(before).start(start.minus(Duration.ofHours(1))))
        assertEquals(1, r.put("Ada, before the pause", 200, s = paused).stored)
        assertEquals(0, r.put("Ada, during the pause", 120, s = paused).stored)
        assertEquals(1, r.put("Ada, after the pause", 10, s = paused).stored)
    }

    @Test fun lookingAtAPeriodHidesNothingFromTheListOfNews() = run { r ->
        val s = settings.copy(retentionHours = 48)
        fun ago(hours: Long) = start.minus(Duration.ofHours(hours))
        suspend fun look(from: Long, to: Long) = r.markSeen(ago(from), ago(to), s, clock.now).let { r.lastSeen()?.let { Duration.between(it, start).toHours() } }
        assertEquals("something older was never shown", null, look(from = 20, to = 10))
        assertEquals(10L, look(from = 60, to = 10))
        assertEquals("not beyond what was shown", 4L, look(from = 11, to = 4))
        assertEquals("three hours in between were not shown", 4L, look(from = 1, to = 0))
        assertEquals("never backwards", 4L, look(from = 40, to = 20))
    }

    /** With 6 hours of retention, the morning brief is long expired when the next one is due. */
    @Test fun aShortRetentionDoesNotRepeatABrief() = run { r ->
        val short = settings.copy(retentionHours = 6)
        val slots = ArrayList<String>()
        repeat(4 * 30) {
            r.purge(short, clock.now, ZoneOffset.UTC)
            r.createDueBrief(short, clock.now, ZoneOffset.UTC)?.let { slots += it.due.slot }
            clock.advance(Duration.ofMinutes(15))
        }
        assertEquals("$slots", slots.distinct(), slots)
        assertEquals("both fixed briefs of a day at least once", 2, slots.map { it.substringBefore(':') }.distinct().size)
    }

    @Test fun aBriefIsCreatedOnceAndLosesExpiredItems() = run { r ->
        r.put("Ada, please review #42", 30)
        r.deriveAll(settings, clock.now, ZoneOffset.UTC)
        val made = generateSequence(clock.now) { it.plus(Duration.ofMinutes(30)) }.take(48).firstNotNullOf { at -> runBlocking { r.createDueBrief(settings, at, ZoneOffset.UTC) }?.let { it to at } }
        assertNull(r.createDueBrief(settings, made.second, ZoneOffset.UTC))
        assertNull(r.createDueBrief(settings, made.second.plusSeconds(60), ZoneOffset.UTC))
        clock.now = made.second
        val brief = reader(r).briefs.first().first()
        assertEquals(1, reader(r).briefItems(brief.id).first().size)
        clock.now = start.plus(Duration.ofHours(25))
        r.purge(settings, clock.now, ZoneOffset.UTC)
        assertTrue(reader(r).briefItems(brief.id).first().isEmpty())
        assertFalse(reader(r).items.first().any())
    }
}
