package io.github.arcbjorn.chuikanri

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.arcbjorn.chuikanri.core.ask.SearchFilter
import io.github.arcbjorn.chuikanri.store.ObservationRow
import io.github.arcbjorn.chuikanri.ui.Reader
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Duration
import java.time.ZoneOffset
import kotlin.system.measureTimeMillis

/** Three busy days. The limits are generous, they are there to notice work that grows out of hand. */
@RunWith(AndroidJUnit4::class)
class LoadTest {
    private val box = Sandbox()
    private val clock = TestClock()
    private val settings = capturing(clock.now).copy(retentionHours = 72)

    @After fun clean() = box.close()

    @Test fun oneMoreMessageStaysCheapAndSearchReachesTheOldest() = runBlocking {
        val store = box.store()
        checkNotNull(store.update { settings })
        val texts = javaClass.classLoader!!.getResourceAsStream("messages/dev.tsv")!!.bufferedReader().readLines().filter { it.isNotBlank() }.map { it.split("\t").last() }
        store.write(store.currentGeneration) { r ->
            // One real message per conversation, then copies of it with other words and times.
            val first = clock.now.minus(Duration.ofHours(71))
            for (c in 0 until PLACES) r.ingest(dm("Hello from $c", first, "Person $c"), ADAPTER, settings, clock.now)
            val patterns = r.dao.observations(first.minusSeconds(1), PLACES)
            fun copy(n: Int): ObservationRow = first.plusSeconds(60 + n * 40L).let { at ->
                patterns[n % PLACES].copy(seq = 0, id = "copy-$n", text = if (n == 0) "The zebra crossing is painted" else "${texts[n % texts.size]} ($n)", reportedAt = at, eventAt = at, anchorAt = at)
            }
            r.dao.insertObservations((0 until MESSAGES).map(::copy))
            r.deriveAll(settings, clock.now, ZoneOffset.UTC)

            var items = 0
            val list = measureTimeMillis { items = Reader(r, flowOf(settings), clock, { ZoneOffset.UTC }).items.first().size }
            assertTrue("$items items", items > MESSAGES / 2)
            val one = measureTimeMillis {
                val stored = r.ingest(dm("Ada, can you look at build 7?", clock.now), ADAPTER, settings, clock.now)
                r.derive(stored.partition!!, settings, clock.now, ZoneOffset.UTC)
            }
            var total = 0
            val search = measureTimeMillis {
                val cutoff = clock.now.minus(Duration.ofHours(72))
                assertEquals("copy-0", r.search(SearchFilter(), listOf("zebra"), cutoff).hits.single().observation.id)
                r.search(SearchFilter(), emptyList(), cutoff).let { total = it.total; assertEquals(20, it.hits.size) }
            }
            assertEquals("nothing is left out in silence", MESSAGES + PLACES + 1, total)
            println("one message ${one}ms, list ${list}ms, two searches ${search}ms")
            assertTrue("one more message took ${one}ms", one < 3_000)
            assertTrue("the list took ${list}ms", list < 3_000)
        }
        Unit
    }

    private companion object {
        const val MESSAGES = 6_000
        const val PLACES = 40
    }
}
