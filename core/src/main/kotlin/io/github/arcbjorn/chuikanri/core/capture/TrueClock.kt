package io.github.arcbjorn.chuikanri.core.capture

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/**
 * The clock of a phone can be wrong, set by hand or after an empty battery. Android often knows the time from the
 * network as well, and then that one counts. Everything here depends on the time: what is deleted, what consent
 * covers, what is news. So the whole app uses this clock, and no place has to think about it.
 */
class TrueClock(private val phone: Clock, private val network: () -> Instant?) : Clock() {
    /** Small differences are normal. The phone's own time goes on evenly, so it is kept while it is right. */
    override fun instant(): Instant {
        val here = phone.instant()
        return network()?.takeIf { Duration.between(here, it).abs() > TOLERANCE } ?: here
    }

    override fun getZone(): ZoneId = phone.zone
    override fun withZone(zone: ZoneId): Clock = TrueClock(phone.withZone(zone), network)

    companion object {
        private val TOLERANCE: Duration = Duration.ofMinutes(2)

        /** Without a time from the network nobody can tell whether the phone is right. */
        fun isCertain(clock: Clock): Boolean = clock is TrueClock && clock.network() != null

        /** What is missing from a time that the phone has just noted itself. */
        fun correction(clock: Clock): Duration = if (clock is TrueClock) clock.network()?.let { net ->
            Duration.between(clock.phone.instant(), net).takeIf { it.abs() > TOLERANCE }
        } ?: Duration.ZERO else Duration.ZERO
    }
}
