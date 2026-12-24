package io.github.arcbjorn.chuikanri

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import androidx.work.WorkManager
import io.github.arcbjorn.chuikanri.capture.CaptureController
import io.github.arcbjorn.chuikanri.Device.publish
import io.github.arcbjorn.chuikanri.Device.shell
import io.github.arcbjorn.chuikanri.Device.until
import io.github.arcbjorn.chuikanri.core.capture.SkipReason
import io.github.arcbjorn.chuikanri.core.capture.SnapshotMessage
import io.github.arcbjorn.chuikanri.core.capture.TrueClock
import io.github.arcbjorn.chuikanri.core.model.IncidentRule
import io.github.arcbjorn.chuikanri.core.model.Owner
import io.github.arcbjorn.chuikanri.core.model.Priority
import io.github.arcbjorn.chuikanri.core.model.Profile
import io.github.arcbjorn.chuikanri.core.model.Scope
import io.github.arcbjorn.chuikanri.core.model.ScopeMode
import io.github.arcbjorn.chuikanri.core.model.Status
import io.github.arcbjorn.chuikanri.core.model.WorkspaceRule
import io.github.arcbjorn.chuikanri.core.schedule.AlertSettings
import io.github.arcbjorn.chuikanri.core.schedule.BriefPlanner
import io.github.arcbjorn.chuikanri.core.schedule.CaptureState
import io.github.arcbjorn.chuikanri.core.schedule.GapReason
import io.github.arcbjorn.chuikanri.core.schedule.QuietHours
import io.github.arcbjorn.chuikanri.core.synthetic.Corpus
import io.github.arcbjorn.chuikanri.model.Analyst
import io.github.arcbjorn.chuikanri.model.ModelHost
import io.github.arcbjorn.chuikanri.model.StateNames
import io.github.arcbjorn.chuikanri.store.AlertRow
import io.github.arcbjorn.chuikanri.store.AppSettings
import io.github.arcbjorn.chuikanri.store.ErasableFiles
import io.github.arcbjorn.chuikanri.store.ModelSettings
import io.github.arcbjorn.chuikanri.store.StateRow
import io.github.arcbjorn.chuikanri.store.StoreState
import io.github.arcbjorn.chuikanri.ui.AppModel
import io.github.arcbjorn.chuikanri.ui.AskResult
import io.github.arcbjorn.chuikanri.ui.ItemView
import io.github.arcbjorn.chuikanri.ui.MainActivity
import io.github.arcbjorn.chuikanri.ui.Reader
import io.github.arcbjorn.chuikanri.widget.BriefWidgetReceiver
import io.github.arcbjorn.chuikanri.work.Jobs
import io.github.arcbjorn.chuikanri.work.Refresher
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The installed app, the real listener and notifications from a second app. Emulator only. */
@RunWith(AndroidJUnit4::class)
class LiveTest {
    private val graph get() = target.graph
    private val manager get() = target.getSystemService(NotificationManager::class.java)
    private val records get() = (graph.store.state.value as StoreState.Open).records

    @Before fun fresh() {
        Device.requireEmulator()
        shell("pm grant ${Device.PUBLISHER} android.permission.POST_NOTIFICATIONS")
        shell("pm grant ${target.packageName} android.permission.POST_NOTIFICATIONS")
        publish("CLEAR")
        runBlocking { graph.eraseAll() }
        Device.allowListener()
    }

    @After fun leaveClean() {
        publish("CLEAR")
        runBlocking { graph.eraseAll() }
        Device.revokeListener()
    }

    private fun start(reaches: CaptureState = CaptureState.LISTENING, change: (AppSettings) -> AppSettings = { it }) = runBlocking {
        graph.store.update {
            change(
                it.copy(
                    onboarded = true, policyAcknowledgedAt = 1, acceptSyntheticPublisher = true,
                    profile = Profile(
                        aliases = listOf("Ada"),
                        incidentRules = listOf(IncidentRule("r", "Checkout on-call", listOf("PagerBot"), channel = "incidents", rotationTerms = listOf("checkout-oncall"))),
                    ),
                    scope = Scope(ScopeMode.SELECTED, listOf(WorkspaceRule(Corpus.WORKSPACE, allConversations = true))),
                    alerts = AlertSettings(incidents = true), schedule = it.schedule.copy(quiet = QuietHours(enabled = false)),
                ),
            )
        }
        graph.capture.enable()
        graph.refresher.maintain()
        until("capture reaches $reaches") { graph.capture.state.first() == reaches }
    }

    private suspend fun texts() = records.dao.observations(Instant.EPOCH, 500).map { it.text }
    private fun reader() = Reader(records, graph.store.settings, graph.clock, graph.zone)
    private suspend fun items(): List<ItemView> = reader().items.first()
    private suspend fun item(text: String) = items().firstOrNull { i -> i.evidence.any { text in it.quote } }

    /** The most likely mistake in the setup: the workspace is written differently, and every message is dropped. */
    @Test fun aMisspelledWorkspaceIsShownAndFixed() {
        start { s -> s.copy(lock = s.lock.copy(enabled = false), scope = Scope(ScopeMode.SELECTED, listOf(WorkspaceRule("Northwind", allConversations = true)))) }
        publish("REVIEW"); publish("HIDDEN")
        until("both are dropped") { records.dao.counts(Instant.EPOCH).first().filter { it.name == "OUT_OF_SCOPE" || it.name == "HIDDEN_PREVIEW" }.sumOf { it.total } == 2 }
        Screen.launch()
        Screen.tap("Settings")
        Screen.tap("Capture and coverage")
        Screen.tap("Look now")
        Screen.see("Direct message with Mika")
        Screen.see("Dropped, because “${Corpus.WORKSPACE}” is not one of your workspaces")
        Screen.see("Skipped, because the text is hidden")
        assertFalse("no message text on this page", "#42" in Screen.dump())
        assertTrue("looking stores nothing", runBlocking { texts() }.isEmpty())
        Screen.tap("Use “${Corpus.WORKSPACE}”")
        until("the scope is corrected") { graph.store.settingsNow().scope.rules == listOf(WorkspaceRule(Corpus.WORKSPACE, allConversations = true)) }
        publish("CLEAR"); publish("REVIEW")
        until("the next message is stored") { texts().size == 1 }
        // Slack may also change the name later. What is stored under the old one must not vanish with a tap.
        runBlocking { graph.store.write(graph.store.currentGeneration) { r -> r.dao.insertConversation(r.dao.allConversations().single().copy(id = "old", partition = "ws:northwind", workspace = "Northwind")) } }
        runBlocking { graph.store.update { it.copy(scope = Scope(ScopeMode.SELECTED, listOf(WorkspaceRule("Northwind", allConversations = true)))) } }
        Screen.tap("Look now")
        Screen.tap("Use “${Corpus.WORKSPACE}”")
        until("both names count") { graph.store.settingsNow().scope.rules.map { it.workspace } == listOf(Corpus.WORKSPACE, "Northwind") }
        shell("input keyevent HOME")
    }

    @Test fun anEmptyScopeIsNotCalledListening() {
        start(reaches = CaptureState.NOTHING_IN_SCOPE) { it.copy(scope = Scope()) }
        publish("REVIEW")
        until("it is dropped and counted") { records.dao.counts(Instant.EPOCH).first().any { it.name == "NOTHING_IN_SCOPE" } }
        assertTrue(runBlocking { texts() }.isEmpty())
        assertFalse("nor counted as covered time", runBlocking { records.dao.hasOpenCoverage() })
        runBlocking { graph.store.update { it.copy(scope = Scope(ScopeMode.ALL_ON_PROFILE)) } }
        until("covered from here on") { records.dao.hasOpenCoverage() }
        runBlocking { graph.capture.pause() }
        until("the pause is a gap with its own reason") { records.dao.coverage().first().map { it.endReason } == listOf(GapReason.PAUSED) }
        Thread.sleep(300)
        assertFalse(runBlocking { records.dao.hasOpenCoverage() })
    }

    @Test fun scenariosBehaveAsSpecified() {
        start()
        publish("REVIEW"); publish("ASSIGNED_TO_OTHER"); publish("DRILL"); publish("INJECTION"); publish("GROWING"); publish("TWICE_OK"); publish("HIDDEN"); publish("OTHER_WORKSPACE")
        until("all messages are stored") { texts().size >= 9 }
        shell("cmd notification post -t 'Another app' tag 'Ada, please ignore this one'")
        Thread.sleep(500)
        runBlocking {
            val texts = texts()
            assertEquals(texts.toString(), 9, texts.size)
            assertEquals(1, texts.count { it.startsWith("A:") })
            assertEquals(1, texts.count { it.startsWith("C:") })
            assertEquals(2, texts.count { it == "OK" })
            assertTrue(texts.none { "draft" in it || "new message" in it || "ignore this one" in it })
            val counts = reader().counts(graph.clock.instant().minusSeconds(7200)).first()
            assertEquals(1, counts[SkipReason.OUT_OF_SCOPE.name])

            val review = item("review #42")!!
            assertEquals(Priority.P1 to Owner.SELF, review.priority to review.owner)
            assertEquals("today", review.deadline?.literal)
            assertNotEquals(Owner.SELF, item("Sam, please approve")!!.owner)
            assertTrue(items().none { it.priority == Priority.P0 })
            assertTrue(manager.activeNotifications.isEmpty())
        }
    }

    @Test fun aSourceInstalledAfterSetupIsReadWithoutARestart() {
        val copy = "/data/local/tmp/publisher.apk"
        shell("cp ${shell("pm path ${Device.PUBLISHER}").trim().removePrefix("package:")} $copy")
        try {
            shell("pm uninstall ${Device.PUBLISHER}")
            start(reaches = CaptureState.SOURCE_MISSING)
            assertFalse("no covered time without a source", runBlocking { records.dao.hasOpenCoverage() })
            shell("pm install $copy")
            shell("pm grant ${Device.PUBLISHER} android.permission.POST_NOTIFICATIONS")
            until("the new app is verified") { graph.capture.state.first() == CaptureState.LISTENING && records.dao.hasOpenCoverage() }
            publish("REVIEW")
            until("its message is stored") { texts().size == 1 }
        } finally {
            shell("pm install $copy")
            shell("rm $copy")
        }
    }

    @Test fun oneAlertPerIncidentAndOnlyTheRightResolutionCounts() {
        start()
        publish("INCIDENT")
        until("the alert is posted") { manager.activeNotifications.size == 1 }
        val alert = manager.activeNotifications.single()
        val extras = alert.notification.extras
        val shown = listOf(Notification.EXTRA_TITLE, Notification.EXTRA_TEXT, Notification.EXTRA_SUB_TEXT, Notification.EXTRA_BIG_TEXT).joinToString { extras.getCharSequence(it).toString() }
        assertEquals("Incident rule matched", extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        for (word in listOf("INC-17", "PagerBot", "latency", "checkout")) assertFalse(word, word in shown)
        manager.cancelAll()
        publish("INCIDENT_UPDATE"); publish("WRONG_RESOLUTION")
        until("the other resolution is stored") { texts().any { "INC-18" in it } }
        Thread.sleep(300)
        assertTrue("no second alert", manager.activeNotifications.isEmpty())
        runBlocking {
            val open = items().single { it.priority == Priority.P0 }
            assertTrue(open.notes.isNotEmpty())
            assertEquals(Status.OPEN, open.status)
        }
        publish("RESOLUTION")
        until("the resolution is linked") { items().any { i -> i.evidence.any { "INC-17 resolved" in it.quote } && i.evidence.any { "triggered" in it.quote } } }
        runBlocking { assertTrue(items().none { it.priority == Priority.P0 }) }
    }

    @Test fun pausedMessagesAreNeverFilledIn() {
        start()
        publish("REVIEW")
        until("the first message is stored") { texts().size == 1 }
        runBlocking { graph.capture.pause() }
        assertEquals(CaptureState.PAUSED, runBlocking { graph.capture.state.first() })
        publish("CANARY")
        Thread.sleep(700)
        runBlocking { graph.capture.enable() }
        // Reconnecting makes Android hand over everything that is still on screen, including the one from the pause.
        Device.revokeListener(); Device.allowListener()
        until("the listener is back") { graph.capture.state.first() == CaptureState.LISTENING }
        Thread.sleep(1_000)
        assertEquals(1, runBlocking { texts().size })
    }

    @Test fun revokedAccessIsNoticed() {
        start()
        Device.revokeListener()
        until("the loss is shown") { graph.capture.recheckAccess(); graph.capture.state.first() == CaptureState.NO_ACCESS }
        publish("REVIEW")
        Thread.sleep(700)
        assertEquals(0, runBlocking { texts().size })
    }

    /** Fills the phone, as far as the database can tell, until a notification with twelve messages could not be stored. */
    private fun whileFull(block: suspend () -> Unit) {
        start()
        records.limit(pages = 1)
        publish("LONG")
        until("the missing space is shown") { graph.capture.state.first() == CaptureState.STORAGE_FULL }
        runBlocking { block() }
        records.limit(pages = 1_000_000)
    }
    private suspend fun late() = records.dao.counts(Instant.EPOCH).first().filter { it.name == "QUEUE_FULL" }.sumOf { it.total }

    @Test fun aFullPhoneIsReportedAndReadAgainWhenTheAppOpens() {
        whileFull {
            repeat(3) { graph.refresher.run(manual = false) }
            Thread.sleep(500)
            assertEquals("trying again does not hide it", CaptureState.STORAGE_FULL, graph.capture.state.first())
        }
        runBlocking { graph.refresher.maintain() }
        until("what is still on the screen is stored") { graph.capture.state.first() == CaptureState.LISTENING && texts().size == 12 }
        assertEquals("counted once, however often it was tried", 1, runBlocking { late() })
    }

    private fun page() = dm("INC-17 triggered for checkout-oncall: p95 latency above 4 s", graph.clock.instant(), "PagerBot", workspace = Corpus.WORKSPACE)
        .copy(conversationTitle = "#incidents", isGroupConversation = true)

    /** The page was stored, but the process ended before anybody looked at it. */
    @Test fun anIncidentThatWasOnlyStoredStillAlerts() {
        start()
        runBlocking {
            graph.store.write(graph.store.currentGeneration) { r ->
                r.ingest(page(), ADAPTER, r.settingsNow(), graph.clock.instant())
                // Another message there has expired meanwhile. Cleaning up ranks as well, but announces nothing.
                val old = graph.clock.instant().minus(Duration.ofHours(25))
                r.dao.insertObservations(r.dao.observations(Instant.EPOCH, 1).map { it.copy(seq = 0, id = "old", text = "The build is green", reportedAt = old, eventAt = old, anchorAt = old) })
            }
            assertEquals(2 to 0, texts().size to items().size)
            graph.refresher.maintain()
            assertEquals("the old one is gone", 1, texts().size)
        }
        until("the alert is there") { manager.activeNotifications.size == 1 }
    }

    private fun refresher(clock: Clock = graph.clock, network: Instant? = null) =
        Refresher(target, graph.store, graph.capture, graph.analyst, graph.alerts, graph.jobs, TrueClock(clock) { network }, graph.zone)

    /** The page was ranked, but the process ended before it was announced. */
    @Test fun anIncidentThatWasOnlyRankedStillAlerts() {
        start()
        runBlocking {
            graph.store.write(graph.store.currentGeneration) { r ->
                r.ingest(page(), ADAPTER, r.settingsNow(), graph.clock.instant())
                r.settle(graph.clock.instant(), graph.zone())
            }
            // A new process has a new refresher.
            refresher().maintain()
            until("the alert is there") { manager.activeNotifications.size == 1 }
            manager.cancelAll()
            refresher().maintain()
            delay(500)
            assertEquals("the one after that knows about it", 0, manager.activeNotifications.size)
        }
    }

    /** Set back by a day and forward again. For a moment, everything stored seems to come from the future. */
    @Test fun aClockThatIsWrongForAMomentDestroysNothing() {
        start()
        publish("REVIEW")
        until("the message is stored") { texts().size == 1 }
        val real = graph.clock.instant()
        runBlocking {
            val rows = records.dao.observations(Instant.EPOCH, 9)
            val consent = graph.store.settingsNow().capture
            // Without a time from the network, nobody can know that a clock is ahead. Then messages expire early.
            for ((days, network) in listOf(-1L to real, 3L to real, -1L to null)) {
                val clock = TestClock(real.plus(Duration.ofDays(days)))
                val refresher = refresher(clock, network)
                refresher.clockChanged()
                clock.now = real
                refresher.clockChanged()
                assertEquals("$days days", rows, records.dao.observations(Instant.EPOCH, 9))
                assertEquals("$days days", consent, graph.store.settingsNow().capture)
                assertTrue("$days days", item("review #42") != null)
            }
        }
    }

    /** Noted by a clock that was ahead, at a time when Android knew no better. */
    @Test fun wrongTimesAreRepairedOnceTheRightOneIsKnown() {
        start()
        publish("REVIEW")
        until("the message is stored") { texts().size == 1 }
        val real = graph.clock.instant()
        runBlocking {
            graph.store.write(graph.store.currentGeneration) { it.dao.putState(StateRow(StateNames.LAST_VIEWED, real.plus(Duration.ofDays(1)).toEpochMilli())) }
            refresher(network = null).maintain()
            assertTrue("nobody can tell yet", records.dao.latestTime()!!.isAfter(real.plusSeconds(3600)))
            refresher(network = real).maintain()
            assertFalse(records.dao.latestTime()!!.isAfter(real.plusSeconds(60)))
            assertEquals(1, texts().size)
        }
    }

    /** The clock of the phone itself, and the time that Android has from the network. */
    @Test fun aPhoneRecoversFromAWrongClock() {
        fun network() = runCatching { SystemClock.currentNetworkTimeClock().instant() }.getOrNull()
        assumeTrue("Android has no time from the network", network() != null)
        fun wrongBy(time: Duration) {
            shell("cmd alarm set-time ${(network()!! + time).toEpochMilli()}")
            until("the clock is set") { Duration.between(network()!! + time, Instant.now()).abs() < Duration.ofSeconds(5) }
            assertTrue("the app is not impressed", Duration.between(network(), graph.clock.instant()).abs() < Duration.ofSeconds(5))
        }
        fun right(at: Instant) = Duration.between(at, network()).abs() < Duration.ofMinutes(1)
        start()
        publish("REVIEW")
        until("the message is stored") { texts().size == 1 }
        val automatic = shell("settings get global auto_time").trim()
        shell("settings put global auto_time 0")
        try {
            wrongBy(Duration.ofDays(2))
            publish("DRILL")
            until("capture goes on") { texts().size == 2 }
            runBlocking { graph.refresher.maintain() }
            assertEquals("nothing expires because of a wrong clock", 2, runBlocking { texts().size })
            assertTrue("and all times are right", runBlocking { records.dao.observations(Instant.EPOCH, 9).all { right(it.capturedAt) && right(it.eventAt) } })
            wrongBy(Duration.ofDays(-2))
            publish("ASSIGNED_TO_OTHER")
            until("nor does it look old") { texts().size == 3 }
            assertTrue("and all times are right", runBlocking { records.dao.observations(Instant.EPOCH, 9).all { right(it.capturedAt) && right(it.eventAt) } })
            runBlocking {
                graph.capture.pause()
                graph.capture.enable()
                assertTrue("consent begins now", right(Instant.ofEpochMilli(graph.store.settingsNow().capture.periods.last().from)))
                graph.refresher.maintain()
            }
            wrongBy(Duration.ZERO)
            Thread.sleep(500)
            runBlocking { graph.refresher.maintain() }
            assertTrue("and still shown", runBlocking { item("review #42") } != null)
            // Everything on the screen is read again, with the times that were noted by the wrong clock.
            Device.revokeListener(); Device.allowListener()
            until("the listener is back") { graph.capture.state.first() == CaptureState.LISTENING }
            Thread.sleep(500)
            assertEquals("nothing is lost and nothing is there twice", 3, runBlocking { texts().size })
            publish("GROWING")
            until("capture goes on") { texts().size > 3 }
        } finally {
            wrongBy(Duration.ZERO)
            shell("settings put global auto_time $automatic")
        }
    }

    /** The request is shown again at once and does not wait for a job that comes hours later. */
    @Test fun anExpiredMessageHidesNoRequestWhileTheAppIsOpen() {
        start()
        val begin = graph.clock.instant()
        fun minute(n: Long) = begin.plusSeconds(60 * n)
        val clock = TestClock(minute(6))
        val both = dm("", clock.now, workspace = Corpus.WORKSPACE).copy(
            messages = listOf(SnapshotMessage("Mika", "Ada, please review #42", minute(1), false), SnapshotMessage("Mika", "Ada, can you review #42 today?", minute(5), false)),
        )
        runBlocking {
            graph.store.write(graph.store.currentGeneration) { r ->
                r.ingest(both, ADAPTER, r.settingsNow(), clock.now)
                r.settle(clock.now, graph.zone())
            }
            assertEquals("both messages belong to one request", 2, items().single().evidence.size)
            clock.now = minute(3).plus(Duration.ofHours(24))
            suspend fun shown() = Reader(records, graph.store.settings, clock, graph.zone).items.first()
            assertEquals("hidden, because the first message has expired", 0, shown().size)
            val open = launch(Dispatchers.Default) { refresher(clock).keepFresh() }
            until("it is back") { shown().size == 1 }
            assertEquals(listOf("Ada, can you review #42 today?"), texts())
            open.cancel()
        }
    }

    /** There is nothing to wait for then, and it must still wait. */
    @Test fun anEmptyStoreIsNotAskedAllTheTime() {
        val asked = AtomicInteger()
        val counting = object : Clock() {
            override fun getZone() = graph.clock.zone
            override fun withZone(zone: ZoneId) = this
            override fun instant(): Instant = graph.clock.instant().also { asked.incrementAndGet() }
        }
        fun rounds() = runBlocking {
            asked.set(0)
            val open = launch(Dispatchers.Default) { refresher(counting).keepFresh() }
            delay(1_000)
            open.cancelAndJoin()
            asked.get()
        }
        assertEquals("before anything is set up", 1, rounds())
        start()
        assertEquals("before the first message", 1, rounds())
        publish("REVIEW")
        until("a message is stored") { texts().size == 1 }
        assertEquals("long before it expires", 1, rounds())
    }

    /** The page is stored with the last free space. That it was announced cannot be noted any more. */
    @Test fun anIncidentAlertsOnceOnAFullPhone() {
        start()
        runBlocking {
            val generation = graph.store.currentGeneration
            val settings = graph.store.settingsNow()
            val found = graph.store.write(generation) { r ->
                r.ingest(page(), ADAPTER, settings, graph.clock.instant())
                r.settle(graph.clock.instant(), graph.zone())
            }!!
            records.limit(pages = 1)
            var n = 0
            while (runCatching { records.dao.insertAlert(AlertRow("filler ${n++}", graph.clock.instant())) }.isSuccess) check(n < 5_000)
            graph.refresher.afterCapture(found, settings, generation)
            until("the alert is there") { manager.activeNotifications.size == 1 }
            manager.cancelAll()
            graph.refresher.afterCapture(found, settings, generation)
            delay(500)
            assertEquals("only once", 0, manager.activeNotifications.size)
            records.limit(pages = 1_000_000)
            graph.refresher.afterCapture(found, settings, generation)
            delay(500)
            assertEquals("also when there is room again", 0, manager.activeNotifications.size)
        }
    }

    @Test fun aPauseHoldsOnAFullPhone() {
        start()
        records.limit(pages = 1)
        runBlocking {
            graph.store.update { it.copy(profile = it.profile.copy(vips = List(3_000) { n -> "Person $n" })) }
            graph.capture.pause()
            until("it says that this is not saved") { graph.capture.state.first() == CaptureState.NOT_SAVED }
            repeat(2) { graph.refresher.maintain() }
            publish("REVIEW")
            Thread.sleep(700)
            assertEquals("nothing is captured", 0, texts().size)
            records.limit(pages = 1_000_000)
            graph.refresher.maintain()
        }
        until("it is saved") { graph.capture.state.first() == CaptureState.PAUSED }
        assertEquals("what arrived in the pause stays out", 0, runBlocking { texts().size })
    }

    @Test fun aNewMessageFindsTheSpaceAsWell() {
        whileFull { }
        publish("REVIEW")
        until("both notifications are stored") { graph.capture.state.first() == CaptureState.LISTENING && texts().size == 13 }
        assertEquals(1, runBlocking { late() })
    }

    @Test fun startingTheListenerOverKeepsThePermission() {
        assumeTrue("Android 13 has no call for it, see rebind", Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        start()
        // Both can happen within a moment. Then no gap is recorded, so only the new service proves it.
        fun service() = CaptureController::class.java.getDeclaredField("listener").apply { isAccessible = true }.get(graph.capture)
        val before = service()
        graph.capture.rebind(startOver = true)
        until("Android disconnected and connected it again") { service().let { it != null && it !== before } && graph.capture.state.first() == CaptureState.LISTENING }
        assertTrue(graph.capture.hasAccess())
        publish("REVIEW")
        until("the next message is stored") { texts().size == 1 }
    }

    @Test fun dismissingChangesNothingButTheLink() {
        start()
        publish("REVIEW")
        until("the message is stored") { texts().size == 1 }
        val message = runBlocking { records.dao.observations(Instant.EPOCH, 1).single() }
        fun linked(conversation: String = message.conversationId) = graph.capture.links.has(message.containerId, conversation)
        assertTrue(linked())
        assertFalse("not for a message of another conversation", linked("another"))
        publish("CLEAR")
        until("the link is gone") { !linked() }
        assertFalse(graph.capture.links.open(target, message.containerId, message.conversationId))
        // The publisher removed it itself, as Slack does once a message was read somewhere.
        until("the hint is there") { items().single().withdrawn }
        assertEquals(Status.OPEN to Priority.P1, runBlocking { items().single().let { it.status to it.priority } })
    }

    @Test fun aNotificationSwipedAwayByTheUserIsNoHint() {
        start()
        publish("REVIEW"); publish("ASSIGNED_TO_OTHER")
        until("both are stored") { texts().size == 2 }
        // Clearing the shade as a user would. Android reports another reason for that than for the app's own removal.
        val message = runBlocking { records.dao.observations(Instant.EPOCH, 5).first { "#42" in it.text } }
        Screen.device.openNotification()
        Screen.tap("Clear all")
        until("the link is gone") { !graph.capture.links.has(message.containerId, message.conversationId) }
        shell("cmd statusbar collapse")
        Thread.sleep(300)
        assertTrue(runBlocking { items().none { it.withdrawn } })
    }

    /** An open answer holds message texts. It has to follow the store like every other screen. */
    @Test fun anAnswerLosesWhatLeavesTheScope() {
        start { it.copy(lock = it.lock.copy(enabled = false), scope = Scope(ScopeMode.ALL_ON_PROFILE)) }
        publish("REVIEW"); publish("OTHER_WORKSPACE")
        until("both are stored") { texts().size == 2 }
        Screen.launch()
        Screen.tap("Ask")
        Screen.type("Question or words to find", "ada")
        Screen.tap("Search")
        Screen.see("Kim in #random, Side Project")
        Screen.see("Mika in Direct message, ${Corpus.WORKSPACE}")
        runBlocking {
            graph.store.update { it.copy(scope = Scope(ScopeMode.SELECTED, listOf(WorkspaceRule(Corpus.WORKSPACE, allConversations = true)))) }
            graph.store.write(graph.store.currentGeneration) { it.settle(graph.clock.instant(), graph.zone()) }
        }
        Screen.see("Some results are gone")
        Screen.gone("Kim in #random")
        Screen.see("Mika in Direct message")
        shell("input keyevent HOME")
        // Android tells the app a moment later that it has left the screen.
        Thread.sleep(8_000)
        Screen.launch()
        Screen.see("Question or words to find")
        Screen.gone("Some results are gone")
        shell("input keyevent HOME")
    }

    /** Turning the phone keeps an answer, a short look elsewhere as well. A night in between does not, also when the phone slept. */
    @Test fun anAnswerIsForgottenAfterAWhile() = InstrumentationRegistry.getInstrumentation().runOnMainSync {
        val now = graph.clock.instant()
        val answer = AskResult("invented", emptyList(), emptyList(), 0, "nobody", now, now, null)
        val model = AppModel(target.applicationContext as Application)
        val left = AppModel::class.java.getDeclaredField("leftAt").apply { isAccessible = true }
        model.ask.value = answer
        model.returned()
        assertEquals("turned", answer, model.ask.value)
        model.lock()
        model.returned()
        assertEquals("a short look", answer, model.ask.value)
        model.lock()
        left.set(model, (left.get(model) as Long) - 8 * 3_600_000)
        model.returned()
        assertEquals("a night", null, model.ask.value)
    }

    /** Capture has been on for days, so at least one fixed brief is due. */
    private fun startWithADueBrief() {
        shell("locksettings clear --old 2468")
        start { it.copy(alerts = AlertSettings(briefs = true), lock = it.lock.copy(enabled = false)) }
        publish("REVIEW")
        until("the message is stored") { texts().size == 1 }
        runBlocking { graph.store.update { it.copy(capture = capturing(graph.clock.instant()).capture) } }
    }

    @Test fun aBriefNotificationOpensTheBriefAndGoesAwayWhenRead() {
        startWithADueBrief()
        runBlocking { graph.refresher.run(manual = false) }
        until("the notification is posted") { manager.activeNotifications.size == 1 }
        val posted = manager.activeNotifications.single().notification
        assertEquals("it does not outlive the messages", 24 * 3_600_000L, posted.timeoutAfter)
        Screen.launch()
        Screen.see("Today")
        until("reading the app clears it") { manager.activeNotifications.isEmpty() }
        posted.contentIntent.send()
        Screen.see("Reading this does not mark anything as done")
        shell("input keyevent HOME")
    }

    /** Whoever mistypes the time of a brief and corrects it still gets the one of today. */
    @Test fun aChangeInTheSettingsMakesNoBrief() {
        startWithADueBrief()
        runBlocking {
            graph.refresher.settingsChanged()
            assertEquals(0, records.dao.briefsNow().size)
            graph.refresher.maintain()
            assertTrue(records.dao.briefsNow().isNotEmpty())
        }
    }

    /** Reading everything can take minutes. The brief is on time all the same, and the job that makes it runs to its end. */
    @Test fun theBriefDoesNotWaitForTheModel() {
        startWithADueBrief()
        val file = java.io.File(ErasableFiles.models(target).apply { mkdirs() }, "test.litertlm").apply { writeText("not a model") }
        val reading = CompletableDeferred<Unit>()
        val go = CompletableDeferred<Unit>()
        val host = ModelHost(target, graph.scope, minFree = 0) { _, _, _, _ -> ScriptedEngine { reading.complete(Unit); go.await(); """{"items":[]}""" } }
        val analyst = Analyst(graph.store, host, graph.limits, graph.clock, graph.zone)
        val refresher = Refresher(target, graph.store, graph.capture, analyst, graph.alerts, graph.jobs, graph.clock, graph.zone)
        fun job() = WorkManager.getInstance(target).getWorkInfosForUniqueWork(Jobs.BRIEF).get().single { !it.state.isFinished }.id
        runBlocking {
            graph.store.update { it.copy(model = ModelSettings(file.name, "Test", "00")) }
            val planned = job()
            val run = async(Dispatchers.IO) { refresher.run(manual = true) }
            withTimeoutOrNull(10_000) { reading.await() } ?: throw AssertionError("The model was not started: ${analyst.status.value}, ${host.status.value}")
            assertEquals("the brief is there", 1, records.dao.briefsNow().count { !it.replaced })
            // Android shows it a moment after the app has handed it over. The model is still held back here.
            until("it is announced") { manager.activeNotifications.size == 1 }
            assertEquals("the running job is still the planned one", planned, job())
            // Turning on the screen or opening the app plans the next jobs. That must not cancel the one at work.
            refresher.maintain()
            assertEquals("and it still is", planned, job())
            go.complete(Unit)
            assertTrue(run.await())
            assertNotEquals("the next one is planned at the end", planned, job())
        }
    }

    /** Android may hold our jobs back for hours while the phone sleeps. */
    @Test fun aLateBriefIsMadeWhenTheScreenTurnsOn() {
        startWithADueBrief()
        runBlocking { graph.refresher.maintain() }
        until("the first brief is announced") { manager.activeNotifications.size == 1 }
        manager.cancelAll()
        val clock = TestClock(graph.clock.instant())
        val refresher = Refresher(target, graph.store, graph.capture, graph.analyst, graph.alerts, graph.jobs, clock, graph.zone)
        suspend fun briefs() = records.dao.briefsNow().size
        runBlocking {
            refresher.maintain()
            val before = briefs()
            refresher.catchUp()
            assertEquals("nothing is late", before, briefs())
            clock.advance(Duration.ofHours(13))
            refresher.catchUp()
            assertTrue("one of the two daily briefs was missed", briefs() > before)
        }
        until("it is announced") { manager.activeNotifications.size == 1 }

        // The app itself listens for the screen.
        val planned = Refresher::class.java.getDeclaredField("nextBrief").apply { isAccessible = true }
        planned.set(graph.refresher, Instant.EPOCH)
        shell("input keyevent SLEEP")
        shell("input keyevent WAKEUP")
        until("it caught up") { (planned.get(graph.refresher) as Instant).isAfter(Instant.now()) }
    }

    @Test fun aBriefMadeWhileTheAppIsOpenDoesNotInterrupt() {
        startWithADueBrief()
        Screen.launch()
        Screen.see("Today")
        until("the brief exists") { graph.refresher.run(manual = false); records.dao.briefsNow().isNotEmpty() }
        Thread.sleep(300)
        assertTrue(manager.activeNotifications.isEmpty())
        shell("input keyevent HOME")
    }

    @Test fun theExactMessageOpensOnlyThroughItsLiveNotification() {
        start()
        publish("REVIEW"); publish("ASSIGNED_TO_OTHER")
        until("both are stored") { texts().size == 2 }
        InstrumentationRegistry.getInstrumentation().startActivitySync(Intent(target, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val message = runBlocking { records.dao.observations(Instant.EPOCH, 5).first { "#42" in it.text } }
        assertTrue(graph.capture.links.open(target, message.containerId, message.conversationId))
        until("the publisher shows the message") { "${Device.PUBLISHER}/.MessageActivity" in shell("dumpsys activity activities").lineSequence().filter { "ResumedActivity" in it }.joinToString() }
        shell("input keyevent HOME")
    }

    @Test fun nothingReadableLeavesTheEncryptedStore() {
        start()
        publish("CANARY")
        until("the canary is stored") { texts().any { "ZQXCANARY7741" in it } }
        InstrumentationRegistry.getInstrumentation().startActivitySync(Intent(target, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        runBlocking { graph.refresher.run(manual = true) }
        shell("input keyevent HOME")
        Thread.sleep(500)
        assertEquals(emptyList<String>(), Device.leaks("ZQXCANARY7741", "Canary Sender"))
        val log = shell("logcat -d --pid=${android.os.Process.myPid()}")
        assertTrue("the log was read", log.length > 100)
        for (word in listOf("ZQXCANARY7741", "Canary Sender")) assertFalse(word, word in log)
        runBlocking { WorkManager.getInstance(target).getWorkInfosForUniqueWorkFlow(Jobs.PERIODIC).first() }.forEach { assertTrue(it.outputData.keyValueMap.isEmpty()) }
    }

    /** Android keeps this bundle outside the app, for the time after it ended the process. */
    @Test fun theSavedStateOfTheScreenIsEmpty() {
        start { it.copy(lock = it.lock.copy(enabled = false)) }
        publish("REVIEW")
        until("the message is stored") { texts().size == 1 }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val activity = instrumentation.startActivitySync(Intent(target, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        // Not the canary: the test tool writes what it looks for into the log, which another test searches.
        Screen.see("#42")
        val state = android.os.Bundle()
        instrumentation.runOnMainSync { instrumentation.callActivityOnSaveInstanceState(activity, state) }
        assertTrue("$state", state.isEmpty)
        shell("input keyevent HOME")
    }

    @Test fun eraseWinsAgainstArrivingNotifications() {
        start()
        runBlocking {
            // Android drops a notification that is cleared before it was delivered, so the first one stays.
            publish("REVIEW")
            until("something arrives") { texts().isNotEmpty() }
            val flood = async(Dispatchers.IO) {
                repeat(6) {
                    publish("CANARY"); publish("GROWING")
                    // Android hands over everything on the screen again each time it connects the listener.
                    Device.revokeListener(); Device.allowListener()
                    publish("CLEAR")
                }
            }
            delay(150)
            graph.eraseAll()
            flood.await()
        }
        Thread.sleep(500)
        assertEquals(StoreState.FirstRun, graph.store.state.value)
        assertFalse(target.getDatabasePath("brief.db").exists())
        assertFalse(java.io.File(target.noBackupFilesDir, "database.key").exists())
        assertEquals(CaptureState.OFF, runBlocking { graph.capture.state.first() })
        val work = WorkManager.getInstance(target)
        for (name in listOf(Jobs.PERIODIC, Jobs.BRIEF)) {
            assertTrue(work.getWorkInfosForUniqueWork(name).get().all { it.state == WorkInfo.State.CANCELLED })
        }
        assertTrue(manager.activeNotifications.isEmpty())
    }

    @Test fun jobsAreUniqueAndCarryNoData() {
        start()
        runBlocking { repeat(3) { graph.refresher.maintain() } }
        val work = WorkManager.getInstance(target)
        for (name in listOf(Jobs.PERIODIC, Jobs.BRIEF)) assertEquals(1, work.getWorkInfosForUniqueWork(name).get().count { !it.state.isFinished })
        assertNull(runBlocking { graph.store.settingsNow().model.file })
    }

    @Test fun storedMessagesStillExpireAfterCaptureWasTurnedOff() {
        start()
        publish("REVIEW")
        until("the message is stored") { texts().size == 1 }
        val work = WorkManager.getInstance(target)
        fun planned(name: String) = work.getWorkInfosForUniqueWork(name).get().count { !it.state.isFinished }
        runBlocking { graph.capture.turnOff(); graph.refresher.maintain() }
        assertEquals("expiry stays planned, briefs do not", listOf(1, 0), listOf(Jobs.PERIODIC, Jobs.BRIEF).map(::planned))
        val tomorrow = TestClock(Instant.now().plusSeconds(25 * 3600))
        runBlocking { Refresher(target, graph.store, graph.capture, graph.analyst, graph.alerts, graph.jobs, tomorrow, graph.zone).run(manual = false) }
        assertTrue(runBlocking { texts() }.isEmpty())
        assertEquals("nothing is left to do", listOf(0, 0), listOf(Jobs.PERIODIC, Jobs.BRIEF).map(::planned))
    }

    /** A new time zone, a job or opening the app can be halfway through while the user changes the switch. */
    @Test fun aSlowRunDoesNotUndoTheSwitch() {
        start()
        val work = WorkManager.getInstance(target)
        fun planned() = listOf(Jobs.PERIODIC, Jobs.BRIEF).map { name -> work.getWorkInfosForUniqueWork(name).get().count { !it.state.isFinished } }

        /** Reads the settings, waits while [meanwhile] happens, and only then goes on. */
        fun slowly(meanwhile: suspend () -> Unit) = runBlocking {
            val reached = CountDownLatch(1)
            val go = CountDownLatch(1)
            val clock = object : Clock() {
                override fun getZone() = graph.clock.zone
                override fun withZone(zone: ZoneId) = this
                override fun instant(): Instant {
                    reached.countDown()
                    go.await()
                    return graph.clock.instant()
                }
            }
            val slow = async(Dispatchers.IO) { Refresher(target, graph.store, graph.capture, graph.analyst, graph.alerts, graph.jobs, clock, graph.zone).maintain() }
            try {
                withContext(Dispatchers.IO) { assertTrue(reached.await(5, TimeUnit.SECONDS)) }
                meanwhile()
            } finally {
                go.countDown()
            }
            slow.await()
        }
        slowly { graph.capture.turnOff(); graph.refresher.maintain() }
        assertEquals("nothing is planned after it was turned off", listOf(0, 0), planned())
        slowly { graph.capture.enable(); graph.refresher.maintain() }
        assertEquals("everything is planned after it was turned on", listOf(1, 1), planned())
        slowly { graph.eraseAll() }
        assertEquals("nothing is planned after erasing", listOf(0, 0), planned())
    }

    /** The receiver is started by the system, since the test itself never calls it. */
    @Test fun aNewTimeZoneMovesTheNextBrief() {
        val before = shell("getprop persist.sys.timezone").trim()
        fun next() = WorkManager.getInstance(target).getWorkInfosForUniqueWork(Jobs.BRIEF).get().single { !it.state.isFinished }.nextScheduleTimeMillis
        fun expected(zone: String) = BriefPlanner.nextWake(Instant.now(), ZoneId.of(zone), runBlocking { graph.store.settingsNow() }.schedule)!!.toEpochMilli()
        try {
            shell("cmd alarm set-timezone Europe/Paris")
            start()
            until("the brief follows Paris") { abs(next() - expected("Europe/Paris")) < 60_000 }
            // Half an hour off the full hour, so that no Paris slot can match by accident.
            shell("cmd alarm set-timezone Asia/Kolkata")
            until("the brief follows Kolkata") { abs(next() - expected("Asia/Kolkata")) < 60_000 }
        } finally {
            shell("cmd alarm set-timezone $before")
        }
    }

    @Test fun theWidgetShowsNoContent() {
        start { it.copy(alerts = it.alerts.copy(showCounts = false), lock = it.lock.copy(enabled = false)) }
        publish("REVIEW")
        until("the message is stored") { texts().size == 1 }
        shell("appwidget grantbind --package ${target.packageName} --user 0")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        lateinit var view: View
        lateinit var host: AppWidgetHost
        var id = 0
        instrumentation.runOnMainSync {
            host = AppWidgetHost(target, 77)
            id = host.allocateAppWidgetId()
            val widgets = AppWidgetManager.getInstance(target)
            assertTrue(widgets.bindAppWidgetIdIfAllowed(id, ComponentName(target, BriefWidgetReceiver::class.java)))
            host.startListening()
            view = host.createView(target, id, widgets.getAppWidgetInfo(id))
        }
        fun shown(): String {
            var text = ""
            instrumentation.runOnMainSync { text = words(view).joinToString("|") }
            return text
        }
        fun refresh() = runBlocking { io.github.arcbjorn.chuikanri.widget.BriefWidget.refresh(target) }
        refresh()
        until("nothing is announced yet") { shown() == "Chūi kanri|Open" }
        runBlocking { graph.store.update { it.copy(capture = capturing(graph.clock.instant()).capture) }; graph.refresher.maintain() }
        until("the brief is announced") { shown() == "Brief ready|Unlock to read" }
        runBlocking { graph.store.update { it.copy(alerts = it.alerts.copy(showCounts = true)) } }
        until("the counts are shown") { shown() == "1 needs you|0 updates" }
        runBlocking { graph.capture.pause() }
        until("the counts are gone") { shown() == "Chūi kanri|Open" }
        runBlocking { graph.capture.enable() }
        until("the counts are back") { shown() == "1 needs you|0 updates" }
        Screen.launch()
        Screen.tap("Done")
        until("a decision shows at once") { shown() == "0 need you|0 updates" }
        Screen.tap("Done, snoozed and dismissed (1)")
        Screen.tap("Reopen")
        until("and back") { shown() == "1 needs you|0 updates" }
        shell("input keyevent HOME")
        Device.revokeListener()
        until("lost access clears it") { graph.capture.recheckAccess(); shown() == "Chūi kanri|Open" }
        Device.allowListener()
        until("the counts are back") { graph.capture.recheckAccess(); shown() == "1 needs you|0 updates" }
        val tomorrow = TestClock(Instant.now().plusSeconds(25 * 3600))
        runBlocking { Refresher(target, graph.store, graph.capture, graph.analyst, graph.alerts, graph.jobs, tomorrow, graph.zone).maintain() }
        until("expired messages do not count") { shown() == "0 need you|0 updates" }
        runBlocking { graph.eraseAll() }
        until("erasing clears it") { shown() == "Chūi kanri|Open" }
        instrumentation.runOnMainSync { host.deleteAppWidgetId(id); host.stopListening() }
        shell("appwidget revokebind --package ${target.packageName} --user 0")
    }

    private fun words(v: View): List<String> = when (v) {
        is TextView -> listOf(v.text.toString())
        is ViewGroup -> (0 until v.childCount).flatMap { words(v.getChildAt(it)) }
        else -> emptyList()
    }.filter { it.isNotBlank() }
}
