package io.github.arcbjorn.chuikanri.core

import io.github.arcbjorn.chuikanri.core.capture.Timekeeper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

class TimekeeperTest {
    private val now = Instant.parse("2026-03-10T12:00:00Z")
    private fun keeper(network: Instant?) = Timekeeper(Clock.fixed(now, ZoneOffset.UTC)) { network }

    @Test fun `a wrong clock never widens anything`() {
        for (error in listOf(Duration.ofDays(1), Duration.ofDays(-1), Duration.ofMinutes(3), Duration.ofMinutes(-3))) {
            val time = keeper(now + error)
            assertNull("$error", time.confirmed())
            assertEquals("$error", maxOf(now, now + error), time.latest())
            assertEquals("$error", minOf(now, now + error), time.earliest())
        }
    }

    @Test fun `small differences do not matter`() {
        for (seconds in listOf(-60L, 0L, 1L, 60L)) {
            val time = keeper(now.plusSeconds(seconds))
            assertEquals(listOf(now, now, now), listOf(time.confirmed(), time.latest(), time.earliest()))
        }
    }

    @Test fun `without a time from the network the clock counts but proves nothing`() {
        val time = keeper(null)
        assertNull(time.confirmed())
        assertEquals(now to now, time.latest() to time.earliest())
    }
}
