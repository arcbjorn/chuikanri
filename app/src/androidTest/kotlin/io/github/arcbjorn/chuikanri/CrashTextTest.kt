package io.github.arcbjorn.chuikanri

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CrashTextTest {
    private val secret = "ZQXCRASH"
    private val crash = IllegalStateException("could not parse $secret", IllegalArgumentException(secret)).apply { addSuppressed(RuntimeException(secret)) }

    @Test fun aReportNamesThePlaceButNotTheText() {
        val report = crash.withoutText()
        assertFalse(secret in report.stackTraceToString())
        assertTrue("IllegalStateException" in report.toString() && "IllegalArgumentException" in report.cause.toString())
        assertEquals(crash.stackTrace.toList(), report.stackTrace.toList())
    }

    @Test fun aLoopOfCausesEnds() {
        val outer = RuntimeException(secret)
        outer.initCause(RuntimeException(secret, outer))
        assertFalse(secret in outer.withoutText().stackTraceToString())
    }

    /** What the app installed at start-up is what Android's own handler gets to see. */
    @Test fun theAppPassesOnlyTheSafeVersionToAndroid() {
        val before = Thread.getDefaultUncaughtExceptionHandler()
        var reported: Throwable? = null
        try {
            Thread.setDefaultUncaughtExceptionHandler { _, e -> reported = e }
            keepTextOutOfCrashReports()
            Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), crash)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before)
        }
        assertFalse(secret in reported!!.stackTraceToString())
    }
}
