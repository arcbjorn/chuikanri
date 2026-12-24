package io.github.arcbjorn.chuikanri

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import io.github.arcbjorn.chuikanri.Device.publish
import io.github.arcbjorn.chuikanri.Device.shell
import io.github.arcbjorn.chuikanri.Device.until
import io.github.arcbjorn.chuikanri.core.model.Scope
import io.github.arcbjorn.chuikanri.core.model.ScopeMode
import io.github.arcbjorn.chuikanri.core.model.WorkspaceRule
import io.github.arcbjorn.chuikanri.core.schedule.CaptureState
import io.github.arcbjorn.chuikanri.core.schedule.GapReason
import io.github.arcbjorn.chuikanri.core.synthetic.Corpus
import io.github.arcbjorn.chuikanri.store.CoverageRow
import io.github.arcbjorn.chuikanri.store.StoreState
import io.github.arcbjorn.chuikanri.work.Jobs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

/**
 * Two halves around a real restart, started by `scripts/restart_test.sh`. The script posts a message after the
 * restart and before the second half, so only the app as Android brought it back can have stored it.
 */
@RunWith(AndroidJUnit4::class)
class RestartTest {
    private val graph get() = target.graph
    private fun phase(name: String) = assumeTrue(InstrumentationRegistry.getArguments().getString("phase") == name)
    private suspend fun texts(): List<String> {
        checkNotNull(graph.store.openRecords()) { "store did not open: ${graph.store.state.value}" }
        return (graph.store.state.value as StoreState.Open).records.dao.observations(Instant.EPOCH, 500).map { it.text }
    }

    @Test fun before() {
        phase("before")
        Device.requireEmulator()
        shell("pm grant ${Device.PUBLISHER} android.permission.POST_NOTIFICATIONS")
        publish("CLEAR")
        runBlocking { graph.eraseAll() }
        Device.allowListener()
        runBlocking {
            graph.store.update {
                it.copy(
                    onboarded = true, policyAcknowledgedAt = 1, acceptSyntheticPublisher = true,
                    profile = it.profile.copy(aliases = listOf("Ada")),
                    scope = Scope(ScopeMode.SELECTED, listOf(WorkspaceRule(Corpus.WORKSPACE, allConversations = true))),
                )
            }
            graph.capture.enable()
            graph.refresher.maintain()
        }
        until("the listener is connected") { graph.capture.state.first() == CaptureState.LISTENING }
        publish("REVIEW")
        until("the message is stored") { texts().any { "#42" in it } }
        // As if the process had last been heard of two hours ago and then died.
        val now = graph.clock.instant()
        runBlocking {
            graph.store.write(graph.store.currentGeneration) { r ->
                r.dao.closeCoverage(now, "PAUSED")
                r.dao.deleteOldCoverage(now.plusSeconds(1))
                r.dao.insertCoverage(CoverageRow(start = now.minusSeconds(3 * 3600), aliveAt = now.minusSeconds(2 * 3600), end = null, endReason = null))
            }
        }
    }

    @Test fun after() {
        phase("after")
        val texts = runBlocking { texts() }
        assertEquals("the message from before the restart, once", 1, texts.count { "#42" in it })
        assertTrue("the message captured without opening the app: $texts", texts.any { "please approve" in it })
        assertTrue("the message captured after the process was killed: $texts", texts.any { "drill" in it.lowercase() })
        // Starting this test has ended the process once more, and Android takes a moment to connect the listener again.
        until("capture goes on") { graph.capture.state.first() == CaptureState.LISTENING }
        val coverage = runBlocking { (graph.store.state.value as StoreState.Open).records.dao.coverage().first() }
        assertEquals("$coverage", GapReason.PROCESS_ENDED, coverage.first().endReason)
        assertEquals("the time it was gone is a gap", coverage.first().aliveAt, coverage.first().end)
        assertTrue("$coverage", coverage.first().end!!.isBefore(graph.clock.instant().minusSeconds(2 * 3600)) && coverage.last().end == null)
        for (name in listOf(Jobs.PERIODIC, Jobs.BRIEF)) {
            assertEquals(name, 1, WorkManager.getInstance(target).getWorkInfosForUniqueWork(name).get().count { !it.state.isFinished })
        }
        publish("CLEAR")
        runBlocking { graph.eraseAll() }
        Device.revokeListener()
    }
}
