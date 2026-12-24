package io.github.arcbjorn.chuikanri

/** Stands in for an exception whose own text may quote a message. */
class CrashWithoutText(type: String, cause: Throwable?) : Throwable(type, cause, false, true)

/** The same chain of types and places in the code, without any of the texts. */
fun Throwable.withoutText(depth: Int = 0): Throwable =
    CrashWithoutText(javaClass.name, cause?.takeIf { it !== this && depth < 8 }?.withoutText(depth + 1)).also { it.stackTrace = stackTrace }

/**
 * Android keeps a report of every crash and may send it to Google if the user shares diagnostics. Exceptions of
 * parsers and databases like to quote what they failed on, so the report only gets their type and place.
 */
fun keepTextOutOfCrashReports() {
    val system = Thread.getDefaultUncaughtExceptionHandler() ?: return
    Thread.setDefaultUncaughtExceptionHandler { thread, e -> system.uncaughtException(thread, e.withoutText()) }
}
