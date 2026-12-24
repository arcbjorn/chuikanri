package io.github.arcbjorn.chuikanri.core

import io.github.arcbjorn.chuikanri.core.capture.CaptureWindows
import io.github.arcbjorn.chuikanri.core.capture.NotificationSnapshot
import io.github.arcbjorn.chuikanri.core.capture.SnapshotMessage
import io.github.arcbjorn.chuikanri.core.model.Identity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration

class ReconcilerTest {
    private val a = message("A", minute = 0)
    private val b = message("B", minute = 1)
    private val c = message("C", minute = 2)

    private fun lines(vararg l: String, at: Long = 0, key: String = "k") = NotificationSnapshot(
        "slack", key, null, null, T0.plusSeconds(at * 60), T0.plusSeconds(at * 60), title = "#dev", subText = "Acme",
        text = l.singleOrNull(), lines = if (l.size > 1) l.toList() else emptyList(),
    )

    @Test fun `growing window then repost gives three observations`() {
        val r = Replay().post(snapshot(a, b)).post(snapshot(a, b, c)).post(snapshot(a, b, c))
        assertEquals(listOf("A", "B", "C"), r.texts)
    }

    @Test fun `a clock that was set back brings no message from a pause`() {
        val windows = CaptureWindows(listOf(T0 to T0.plusSeconds(7200), T0.plusSeconds(14400) to null))
        fun posted(claim: Long) = Replay(windows).post(snapshot(message("A").copy(at = null, claimedAt = T0.plusSeconds(claim)))).texts
        assertEquals("sent in the pause", emptyList<String>(), posted(10_000))
        assertEquals("sent before and after it", listOf("A") to listOf("A"), posted(3_600) to posted(15_000))
    }

    @Test fun `two identical messages are both kept`() {
        val later = Replay().post(snapshot(message("OK", minute = 0))).post(snapshot(message("OK", minute = 0), message("OK", minute = 3)))
        assertEquals(listOf("OK", "OK"), later.texts)
        val sameTime = Replay().post(snapshot(message("OK"))).post(snapshot(message("OK"), message("OK"))).post(snapshot(message("OK"), message("OK")))
        assertEquals(2, sameTime.stored.size)
    }

    @Test fun `window that drops old messages adds nothing twice`() {
        val r = Replay().post(snapshot(a, b, c)).post(snapshot(b, c)).post(snapshot(c, message("D", minute = 5)))
        assertEquals(listOf("A", "B", "C", "D"), r.texts)
    }

    @Test fun `undated lines keep order and multiplicity`() {
        val r = Replay().post(lines("Sam: one")).post(lines("Sam: one", "Sam: OK")).post(lines("Sam: one", "Sam: OK", "Sam: OK"))
        assertEquals(listOf("one", "OK", "OK"), r.texts)
        r.post(lines("Sam: one", "Sam: OK", "Sam: OK"))
        assertEquals(3, r.stored.size)
    }

    @Test fun `single line posted again later is kept but marked ambiguous`() {
        val r = Replay().post(lines("Sam: OK", at = 0)).post(lines("Sam: OK", at = 0)).post(lines("Sam: OK", at = 9))
        assertEquals(2, r.stored.size)
        assertEquals(Identity.AMBIGUOUS, r.stored.values.last().identity)
    }

    @Test fun `rebuilt timestamps are not new messages`() {
        fun shifted(m: SnapshotMessage) = m.copy(at = m.at!!.plusSeconds(30))
        val r = Replay().post(snapshot(a, b)).post(snapshot(shifted(a), shifted(b), message("C", minute = 9)))
        assertEquals(listOf("A", "B", "C"), r.texts)
    }

    @Test fun `edit keeps both versions`() {
        val r = Replay().post(snapshot(message("review 41"))).post(snapshot(message("review 42")))
        assertEquals(listOf("review 41", "review 42"), r.texts)
        assertNotNull(r.stored.values.last().revisionOf)
    }

    @Test fun `same message in two notifications is one observation`() {
        val r = Replay().post(snapshot(a, key = "k1")).post(snapshot(a, key = "k2"))
        assertEquals(1, r.stored.size)
    }

    @Test fun `expired messages do not come back through a repost`() {
        val cutoff = T0.plusSeconds(90)
        val r = Replay(cutoff = cutoff).post(snapshot(a, b, c)).post(snapshot(a, b, c))
        assertEquals(listOf("C"), r.texts)
        // Undated text is anchored to its first capture even when the notification is posted again.
        val undated = Replay().post(lines("Sam: hello", at = 0))
        val first = undated.stored.values.single().anchorAt
        undated.post(lines("Sam: hello", at = 0), now = T0.plus(Duration.ofHours(20)))
        assertEquals(1, undated.stored.size)
        assertEquals(first, undated.stored.values.single().anchorAt)
    }

    @Test fun `nothing from before consent or from a pause is stored`() {
        val windows = CaptureWindows(listOf(T0 to T0.plusSeconds(30), T0.plusSeconds(100) to null))
        val r = Replay(windows).post(snapshot(message("old", minute = -5), a, b, c))
        assertEquals(listOf("A", "C"), r.texts)
        assertEquals(2, r.last!!.unauthorized)
        val backlog = Replay().post(lines("Sam: one", "Sam: two")).post(lines("Sam: one", "Sam: two", "Sam: three"))
        assertEquals(listOf("three"), backlog.texts)
    }

    @Test fun `long history stays bounded`() {
        val r = Replay()
        repeat(30) { i -> r.post(snapshot(*(0..49).map { message("m${i * 10 + it}", minute = (i * 10 + it).toLong()) }.toTypedArray())) }
        assertTrue(r.last!!.window.size <= 200)
        assertEquals(340, r.stored.size)
    }
}
