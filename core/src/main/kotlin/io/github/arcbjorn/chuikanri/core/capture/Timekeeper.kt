package io.github.arcbjorn.chuikanri.core.capture

import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * The clock of a phone can be wrong, set by hand or after an empty battery. Android often knows the time from the
 * network as well. Neither is sure to be right, so where a mistake could do harm, this gives the harmless one.
 */
class Timekeeper(private val clock: Clock, private val network: () -> Instant?) {
    /** The time, when clock and network agree about it. Only then can a time after it be called wrong. */
    fun confirmed(): Instant? = clock.instant().takeIf { now -> network()?.let { near(now, it) } == true }

    /** When consent begins. It is never earlier than it was given. */
    fun latest(): Instant = clock.instant().let { now -> maxOf(now, differing(now) ?: now) }

    /** When consent ends, and how old a message is before it is deleted for good. */
    fun earliest(): Instant = clock.instant().let { now -> minOf(now, differing(now) ?: now) }

    /** Clocks are never exactly the same. A message of this second must not count as one from before. */
    private fun differing(now: Instant) = network()?.takeIf { !near(now, it) }

    private fun near(a: Instant, b: Instant) = Duration.between(a, b).abs() <= TOLERANCE

    companion object {
        val TOLERANCE: Duration = Duration.ofMinutes(2)
    }
}
