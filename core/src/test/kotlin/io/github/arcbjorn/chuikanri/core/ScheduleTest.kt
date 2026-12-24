package io.github.arcbjorn.chuikanri.core

import io.github.arcbjorn.chuikanri.core.ask.Intent
import io.github.arcbjorn.chuikanri.core.ask.LexicalSearch
import io.github.arcbjorn.chuikanri.core.ask.QuestionReader
import io.github.arcbjorn.chuikanri.core.ask.SearchFilter
import io.github.arcbjorn.chuikanri.core.schedule.AlertPolicy
import io.github.arcbjorn.chuikanri.core.schedule.AlertSettings
import io.github.arcbjorn.chuikanri.core.schedule.AlertVerdict
import io.github.arcbjorn.chuikanri.core.schedule.BriefKind
import io.github.arcbjorn.chuikanri.core.schedule.BriefPlanner
import io.github.arcbjorn.chuikanri.core.schedule.BriefState
import io.github.arcbjorn.chuikanri.core.schedule.CaptureState
import io.github.arcbjorn.chuikanri.core.schedule.Coverage
import io.github.arcbjorn.chuikanri.core.schedule.CoverageInterval
import io.github.arcbjorn.chuikanri.core.schedule.Gap
import io.github.arcbjorn.chuikanri.core.schedule.GapReason
import io.github.arcbjorn.chuikanri.core.schedule.InferenceState
import io.github.arcbjorn.chuikanri.core.schedule.LocalSchedule
import io.github.arcbjorn.chuikanri.core.schedule.QuietHours
import io.github.arcbjorn.chuikanri.core.schedule.Retention
import io.github.arcbjorn.chuikanri.core.schedule.ScheduleConfig
import io.github.arcbjorn.chuikanri.core.schedule.ScheduleMode
import io.github.arcbjorn.chuikanri.core.schedule.StatusText
import io.github.arcbjorn.chuikanri.core.schedule.TodayFacts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class ScheduleTest {
    private val config = ScheduleConfig()
    private fun at(s: String) = Instant.parse(s)
    private fun local(s: String) = java.time.LocalDateTime.parse(s).atZone(PARIS).toInstant()
    private fun state(last: Instant? = null, done: Set<String> = emptySet(), newest: Instant? = null, since: Instant = at("2026-01-01T00:00:00Z")) =
        BriefState(last, done, newest, since)

    @Test fun `morning stays at local time across both DST changes`() {
        assertEquals(at("2027-03-27T07:30:00Z"), LocalSchedule.next(at("2027-03-26T12:00:00Z"), config.morning, PARIS))
        assertEquals(at("2027-03-28T06:30:00Z"), LocalSchedule.next(at("2027-03-27T12:00:00Z"), config.morning, PARIS))
        assertEquals(at("2027-10-31T07:30:00Z"), LocalSchedule.next(at("2027-10-30T12:00:00Z"), config.morning, PARIS))
    }

    @Test fun `times inside the gap and the overlap happen once`() {
        val gap = LocalSchedule.next(at("2027-03-27T12:00:00Z"), 150, PARIS)
        assertEquals(at("2027-03-28T01:30:00Z"), gap)
        assertEquals(LocalDate.parse("2027-03-29"), LocalSchedule.next(gap, 150, PARIS).atZone(PARIS).toLocalDate())
        val overlap = LocalSchedule.next(at("2027-10-30T12:00:00Z"), 150, PARIS)
        assertEquals(at("2027-10-31T00:30:00Z"), overlap)
        assertEquals(LocalDate.parse("2027-11-01"), LocalSchedule.next(overlap, 150, PARIS).atZone(PARIS).toLocalDate())
    }

    @Test fun `each slot fires once even when the job repeats or is late`() {
        val late = local("2027-03-28T11:05")
        val due = BriefPlanner.due(late, PARIS, config, state(done = setOf("CLOSEOUT:2027-03-27")))!!
        assertEquals("MORNING:2027-03-28", due.slot)
        assertEquals(local("2027-03-27T17:30"), due.from)
        assertNull(BriefPlanner.due(late.plusSeconds(60), PARIS, config, state(last = late, done = setOf("CLOSEOUT:2027-03-27", due.slot), newest = late)))
    }

    @Test fun `several missed slots give one brief that covers them`() {
        val due = BriefPlanner.due(local("2027-03-28T18:00"), PARIS, config, state(done = setOf("CLOSEOUT:2027-03-27")))!!
        assertEquals(BriefKind.CLOSEOUT, due.kind)
        assertEquals(listOf("MORNING:2027-03-28"), due.replaces)
        // An old slot never comes back after a later one was delivered.
        assertNull(BriefPlanner.due(local("2027-03-28T18:10"), PARIS, config, state(last = local("2027-03-28T18:00"), done = setOf("CLOSEOUT:2027-03-28"))))
    }

    @Test fun `travelling west does not repeat the morning brief`() {
        val done = setOf("MORNING:2027-03-28", "CLOSEOUT:2027-03-27")
        val newYork = ZoneId.of("America/New_York")
        assertNull(BriefPlanner.due(at("2027-03-28T12:45:00Z"), newYork, config, state(last = at("2027-03-28T06:30:00Z"), done = done)))
    }

    @Test fun `digest needs new material and stays clear of fixed briefs`() {
        val done = setOf("MORNING:2027-05-04", "CLOSEOUT:2027-05-03")
        val morning = local("2027-05-04T08:30")
        fun due(time: String, newest: String?) = BriefPlanner.due(local("2027-05-04T$time"), PARIS, config, state(morning, done, newest?.let { local("2027-05-04T$it") }))
        assertNull(due("10:00", "09:50"))
        assertNull(due("11:00", null))
        assertNull(due("11:00", "08:00"))
        assertEquals(BriefKind.DIGEST, due("11:00", "10:50")!!.kind)
        assertNull(due("17:00", "16:50"))
        assertNull(BriefPlanner.due(local("2027-05-04T11:00"), PARIS, config.copy(mode = ScheduleMode.ON_DEMAND), state(morning, done, local("2027-05-04T10:50"))))
        val night = BriefPlanner.due(local("2027-05-04T23:30"), PARIS, config, state(local("2027-05-04T17:30"), done + "CLOSEOUT:2027-05-04", local("2027-05-04T23:00")))
        assertNull(night)
    }

    @Test fun `nothing is due for the time before capture started`() {
        assertNull(BriefPlanner.due(local("2027-05-04T09:00"), PARIS, config, state(since = local("2027-05-04T08:45"))))
    }

    @Test fun `quiet hours wrap around midnight`() {
        val q = QuietHours()
        assertTrue(q.contains(local("2027-05-04T23:00"), PARIS))
        assertTrue(q.contains(local("2027-05-04T06:59"), PARIS))
        assertFalse(q.contains(local("2027-05-04T07:00"), PARIS))
        assertFalse(q.copy(enabled = false).contains(local("2027-05-04T23:00"), PARIS))
    }

    @Test fun `only an enabled fresh rule based page alerts and only once`() {
        val page = obs("Triggered: INC-17 payments-oncall latency", PAGES, "PagerBot")
        val item = derive(PAGES, page).single()
        val on = AlertSettings(incidents = true)
        val now = page.eventAt.plusSeconds(20)
        fun verdict(s: AlertSettings = on, sent: Boolean = false, capturing: Boolean = true, at: Instant = now, i: io.github.arcbjorn.chuikanri.core.rank.DerivedItem = item) =
            AlertPolicy.incident(i, s, QuietHours(), capturing, sent, at, PARIS)
        assertEquals(AlertVerdict.SEND, verdict())
        assertEquals(AlertVerdict.OFF, verdict(AlertSettings()))
        assertEquals(AlertVerdict.ALREADY_SENT, verdict(sent = true))
        assertEquals(AlertVerdict.PAUSED, verdict(capturing = false))
        assertEquals(AlertVerdict.TOO_OLD, verdict(at = now.plus(Duration.ofHours(2))))
        assertEquals(AlertVerdict.NOT_A_PAGE, verdict(i = derive(DM, obs("P0 urgent page me")).single()))
        val night = local("2026-12-24T23:30")
        val nightPage = derive(PAGES, page.copy(reportedAt = night)).single()
        assertEquals(AlertVerdict.QUIET_HOURS, verdict(i = nightPage, at = night))
        assertEquals(AlertVerdict.SEND, verdict(on.copy(incidentsInQuietHours = true), i = nightPage, at = night))
    }

    @Test fun `gaps say why`() {
        val h = Duration.ofHours(1)
        val gaps = Coverage.gaps(
            listOf(
                CoverageInterval(T0.plus(h), T0.plus(h.multipliedBy(2)), GapReason.PAUSED),
                CoverageInterval(T0.plus(h.multipliedBy(3)), T0.plus(h.multipliedBy(4)), GapReason.PROCESS_ENDED),
                CoverageInterval(T0.plus(h.multipliedBy(4)).plusSeconds(5), null, null),
            ),
            T0, T0.plus(h.multipliedBy(6)),
        )
        assertEquals(
            listOf(Gap(T0, T0.plus(h), GapReason.NOT_CAPTURING), Gap(T0.plus(h.multipliedBy(2)), T0.plus(h.multipliedBy(3)), GapReason.PAUSED)),
            gaps,
        )
        assertEquals(1, Coverage.gaps(emptyList(), T0, T0.plus(h)).size)
    }

    @Test fun `every kind of quiet reads differently`() {
        val base = TodayFacts(CaptureState.LISTENING, 0, 0, 0, 0, InferenceState.READY, 0)
        val texts = listOf(
            StatusText.empty(base), StatusText.empty(base.copy(observations = 4)), StatusText.empty(base.copy(hiddenPreviews = 2)), StatusText.empty(base.copy(excluded = 3)),
            StatusText.headline(base.copy(capture = CaptureState.PAUSED)), StatusText.headline(base.copy(capture = CaptureState.DISCONNECTED)),
            StatusText.inference(base.copy(inference = InferenceState.DEFERRED_BATTERY)), StatusText.inference(base.copy(inference = InferenceState.OVERRUN)),
        )
        assertEquals(texts.size, texts.filterNotNull().toSet().size)
        texts.forEach { assertFalse(it!!.contains("all clear", true) || it.contains("caught up", true)) }
    }

    @Test fun `retention accepts only the offered choices`() {
        assertEquals(T0.minus(Duration.ofHours(6)), Retention.cutoff(T0, 6))
        assertEquals(T0.minus(Duration.ofHours(24)), Retention.cutoff(T0, 100_000))
    }

    @Test fun `questions are understood without a model`() {
        val now = local("2026-12-24T12:00")
        fun read(q: String) = QuestionReader.read(q, now, PARIS)
        assertEquals(Intent.WAITING_ON_ME, read("Who might be waiting on me?").intent)
        val changed = read("What changed since 07:30?")
        assertEquals(Intent.CHANGES, changed.intent)
        assertEquals(local("2026-12-24T07:30"), changed.since)
        assertTrue(changed.terms.isEmpty())
        val requests = read("Which requests mention checkout latency?")
        assertEquals(Intent.REQUESTS, requests.intent)
        assertEquals(listOf("checkout", "latency"), requests.terms)
        assertEquals(local("2026-12-23T22:00"), read("anything after 22:00").since)
        assertEquals(now.minus(Duration.ofHours(3)), read("deploys in the last 3 hours").since)
        assertEquals(Intent.GENERAL, read("ledger rollback").intent)
    }

    @Test fun `search filters first and ranks full matches higher`() {
        val other = conversation(io.github.arcbjorn.chuikanri.core.model.ConversationKind.CHANNEL, "ml", "Globex")
        val rows = listOf(
            obs("Checkout latency doubled after the rollout", CHANNEL) to CHANNEL, obs("latency latency latency", CHANNEL, minute = 1) to CHANNEL,
            obs("Lunch?", CHANNEL, minute = 2) to CHANNEL, obs("Checkout latency is fine", other, minute = 3) to other,
        )
        val scoped = rows.filter { SearchFilter(partition = CHANNEL.partition).accepts(it.first, it.second) }
        val hits = LexicalSearch.search(scoped, listOf("checkout", "latency")).hits
        assertEquals(listOf("Checkout latency doubled after the rollout", "latency latency latency"), hits.map { it.observation.text })
        assertTrue(LexicalSearch.search(rows, listOf("kubernetes")).hits.isEmpty())
        assertNotEquals(CHANNEL.partition, other.partition)
        assertFalse(SearchFilter(from = T0.plusSeconds(1)).accepts(rows[0].first, CHANNEL))
        assertFalse(SearchFilter(person = "dana").accepts(rows[0].first, CHANNEL))
        assertTrue(SearchFilter(channel = "#Payments").accepts(rows[0].first, CHANNEL))
    }
}
