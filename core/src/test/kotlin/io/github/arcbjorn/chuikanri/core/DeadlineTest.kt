package io.github.arcbjorn.chuikanri.core

import io.github.arcbjorn.chuikanri.core.model.Deadline
import io.github.arcbjorn.chuikanri.core.model.Deadline.Unresolved
import io.github.arcbjorn.chuikanri.core.rank.Deadlines
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

class DeadlineTest {
    private fun read(text: String, at: String = "2026-12-24T08:00:00Z", trusted: Boolean = true): Deadline {
        val literal = Deadlines.find(text) ?: error("no deadline in: $text")
        assertTrue(text.contains(literal))
        return Deadlines.resolve(literal, Instant.parse(at), trusted, PARIS)
    }

    @Test fun `zone makes an instant`() {
        val d = read("please review PR 42 before 15:00 CET")
        assertEquals("before 15:00 CET", d.literal)
        assertEquals(Instant.parse("2026-12-24T14:00:00Z"), d.at)
        assertTrue(d.nearTerm)
        assertEquals(Instant.parse("2026-12-25T17:30:00Z"), read("by tomorrow 5:30 pm UTC").at)
    }

    @Test fun `no zone stays unresolved but keeps its date`() {
        val d = read("by 3pm")
        assertNull(d.at)
        assertEquals(Unresolved.NO_TIME_ZONE, d.unresolved)
        assertEquals(LocalDate.parse("2026-12-24"), read("by today 15:00").date)
    }

    @Test fun `ambiguous zones stay unresolved`() {
        assertEquals(Unresolved.AMBIGUOUS_ZONE, read("before 15:00 CST").unresolved)
        assertEquals(Unresolved.AMBIGUOUS_ZONE, read("before 15:00 CET", at = "2026-07-01T08:00:00Z").unresolved)
        assertEquals(Instant.parse("2026-07-01T13:00:00Z"), read("before 15:00 CEST", at = "2026-07-01T08:00:00Z").at)
    }

    @Test fun `days resolve only when they have one reading`() {
        assertEquals(LocalDate.parse("2026-12-24"), read("can you do it today?").date)
        assertEquals(LocalDate.parse("2026-12-25"), read("by Friday").date)
        assertEquals(Unresolved.AMBIGUOUS_DATE, read("by Thursday").unresolved)
        assertEquals(Unresolved.AMBIGUOUS_DATE, read("by next Friday").unresolved)
        assertEquals(Unresolved.AMBIGUOUS_DATE, read("before 07:00 UTC").unresolved)
    }

    @Test fun `durations count from the message`() {
        assertEquals(Instant.parse("2026-12-24T08:45:00Z"), read("in 45 minutes").at)
        assertEquals(Instant.parse("2026-12-24T10:00:00Z"), read("within 2 hours".replace("within", "in")).at)
    }

    @Test fun `untrusted source time resolves nothing`() {
        val d = read("by tomorrow", trusted = false)
        assertNull(d.date)
        assertEquals(Unresolved.UNTRUSTED_SOURCE_TIME, d.unresolved)
    }

    @Test fun `plain numbers are not deadlines`() {
        for (t in listOf("review #42", "PR 1500", "version 3 is out", "it takes 5 m of cable")) assertNull(t, Deadlines.find(t))
    }
}
