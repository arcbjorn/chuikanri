package io.github.arcbjorn.chuikanri

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.arcbjorn.chuikanri.core.capture.Shape
import io.github.arcbjorn.chuikanri.core.capture.SkipReason
import io.github.arcbjorn.chuikanri.core.capture.SnapshotMessage
import io.github.arcbjorn.chuikanri.core.model.Priority
import io.github.arcbjorn.chuikanri.core.model.Scope
import io.github.arcbjorn.chuikanri.core.model.ScopeMode
import io.github.arcbjorn.chuikanri.core.model.Status
import io.github.arcbjorn.chuikanri.core.model.WorkspaceRule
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

    @Test fun expiredMessagesDisappearEvenWhenCleanupIsLate() = run { r ->
        r.put("Ada, please review #42", 23 * 60)
        r.put("Ada, please check the rollout", 60, "Jun")
        r.deriveAll(settings, clock.now, ZoneOffset.UTC)
        assertEquals(2, reader(r).items.first().size)
        clock.advance(Duration.ofHours(2))
        // Nothing has been purged yet. Reading has to apply the limit on its own.
        assertEquals(listOf("Jun"), reader(r).items.first().map { it.sender })
        val cutoff = Retention.cutoff(clock.now, 24)
        assertEquals(1, r.search(io.github.arcbjorn.chuikanri.core.ask.SearchFilter(), emptyList(), cutoff).size)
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
        r.applyScope(narrow, clock.now, ZoneOffset.UTC)
        assertEquals(listOf("Mika"), r.dao.observations(Instant.EPOCH, 10).map { it.sender })
        assertEquals(listOf("Mika"), reader(r).items.first().map { it.sender })
    }

    @Test fun messagesFromAPauseAreNotFilledIn() = run { r ->
        val before = start.minus(Duration.ofHours(3))
        val paused = settings.copy(capture = settings.capture.pause(before).start(start.minus(Duration.ofHours(1))))
        assertEquals(1, r.put("Ada, before the pause", 200, s = paused).stored)
        assertEquals(0, r.put("Ada, during the pause", 120, s = paused).stored)
        assertEquals(1, r.put("Ada, after the pause", 10, s = paused).stored)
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
