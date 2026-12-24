package io.github.arcbjorn.chuikanri

import android.app.UiAutomation
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.File

/** Shell access for the emulator. These tests change system settings, so they refuse to run on a real phone. */
object Device {
    const val PUBLISHER = "io.github.arcbjorn.chuikanri.publisher"
    val listener = "${target.packageName}/io.github.arcbjorn.chuikanri.capture.CaptureListener"

    /** By default a test switches off all accessibility services, and then the spy could never see anything. */
    const val KEEP_SERVICES = UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
    private val automation get() = InstrumentationRegistry.getInstrumentation().getUiAutomation(KEEP_SERVICES)

    fun requireEmulator() = check(android.os.Build.HARDWARE in setOf("ranchu", "goldfish")) { "These tests grant access and set a PIN. Run them on an emulator." }

    fun shell(command: String): String {
        val out = automation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(out).use { it.readBytes().decodeToString() }
    }

    fun allowListener() = shell("cmd notification allow_listener $listener")
    fun revokeListener() = shell("cmd notification disallow_listener $listener")
    fun publish(scenario: String) = shell("am broadcast --receiver-foreground --include-stopped-packages -a $PUBLISHER.POST -n $PUBLISHER/.ScenarioReceiver --es scenario $scenario")

    fun until(what: String, seconds: Int = 12, condition: suspend () -> Boolean) = runBlocking {
        repeat(seconds * 20) {
            if (condition()) return@runBlocking
            delay(50)
        }
        throw AssertionError("Timed out waiting until $what")
    }

    /** Every file the app owns that contains one of [words] as UTF-8 or UTF-16. */
    fun leaks(vararg words: String): List<String> {
        val needles = words.flatMap { listOf(it.toByteArray(), it.toByteArray(Charsets.UTF_16LE)) }.map { String(it, Charsets.ISO_8859_1) }
        val roots = listOf(target.dataDir, target.createDeviceProtectedStorageContext().dataDir) + target.externalCacheDirs.filterNotNull() + target.getExternalFilesDirs(null).filterNotNull()
        return roots.distinct().flatMap { it.walkTopDown().filter(File::isFile).toList() }
            .filter { f -> runCatching { f.readBytes().toString(Charsets.ISO_8859_1) }.getOrDefault("").let { text -> needles.any { it in text } } }.map { it.path }
    }
}
