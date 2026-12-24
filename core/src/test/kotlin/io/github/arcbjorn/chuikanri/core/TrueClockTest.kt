package io.github.arcbjorn.chuikanri.core

import io.github.arcbjorn.chuikanri.core.capture.TrueClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

class TrueClockTest {
    private val now = Instant.parse("2026-03-10T12:00:00Z")
    private fun clock(network: Instant?) = TrueClock(Clock.fixed(now, ZoneOffset.UTC)) { network }

    @Test fun `the network is right when the phone is not`() {
        for (error in listOf(Duration.ofDays(1), Duration.ofDays(-1), Duration.ofMinutes(3), Duration.ofMinutes(-3))) {
            val clock = clock(now + error)
            assertEquals(now + error, clock.instant())
            assertEquals("a time noted by the phone becomes right", now + error, now + TrueClock.correction(clock))
            assertEquals(now + error, clock.withZone(ZoneOffset.MAX).instant())
        }
    }

    @Test fun `small differences do not matter`() {
        for (seconds in listOf(-60L, 0L, 1L, 60L)) {
            val clock = clock(now.plusSeconds(seconds))
            assertEquals(now to Duration.ZERO, clock.instant() to TrueClock.correction(clock))
            assertTrue(TrueClock.isCertain(clock))
        }
    }

    @Test fun `without a time from the network the phone counts but proves nothing`() {
        val clock = clock(null)
        assertEquals(now to Duration.ZERO, clock.instant() to TrueClock.correction(clock))
        assertFalse(TrueClock.isCertain(clock))
        assertFalse("nor does any other clock", TrueClock.isCertain(Clock.systemUTC()))
    }
}
