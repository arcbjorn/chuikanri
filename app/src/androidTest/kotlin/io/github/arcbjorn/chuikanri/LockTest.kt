package io.github.arcbjorn.chuikanri

import android.os.Build
import android.view.WindowManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import io.github.arcbjorn.chuikanri.Device.shell
import io.github.arcbjorn.chuikanri.Device.until
import io.github.arcbjorn.chuikanri.Screen.device
import io.github.arcbjorn.chuikanri.Screen.dump
import io.github.arcbjorn.chuikanri.Screen.gone
import io.github.arcbjorn.chuikanri.Screen.launch
import io.github.arcbjorn.chuikanri.Screen.see
import io.github.arcbjorn.chuikanri.Screen.tap
import io.github.arcbjorn.chuikanri.ui.MainActivity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** First run, demo, lock and erase, the way a person sees them. Sets a PIN, so emulator only. */
@RunWith(AndroidJUnit4::class)
class LockTest {
    private val graph get() = target.graph
    private val secret = "Ada, please review ZQXLOCK today"

    @Before fun fresh() {
        Device.requireEmulator()
        runBlocking { graph.eraseAll() }
        shell("locksettings clear --old 2468")
    }

    @After fun clean() {
        shell("input keyevent HOME")
        shell("locksettings clear --old 2468")
        runBlocking { graph.eraseAll() }
    }

    private fun fill() = runBlocking {
        val settings = capturing(graph.clock.instant())
        checkNotNull(graph.store.update { settings })
        graph.store.write(graph.store.currentGeneration) { r ->
            r.ingest(dm(secret, graph.clock.instant()), ADAPTER, settings, graph.clock.instant())
            r.deriveAll(settings, graph.clock.instant(), graph.zone())
        }
    }

    private fun stopped(): Boolean {
        var found = false
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            found = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.STOPPED).any { it is MainActivity }
        }
        return found
    }

    @Test fun detailsStayHiddenUntilThePinIsEntered() {
        shell("locksettings set-pin 2468")
        fill()
        launch()
        // The system prompt comes up by itself. Behind it there is only the lock screen of the app.
        until("the system asks for the PIN") { "Unlock Chūi kanri" in dump() }
        assertTrue("ZQXLOCK" !in dump())
        shell("input text 2468"); shell("input keyevent ENTER")
        see("ZQXLOCK")
        device.pressHome()
        // The app locks when Android stops it. On a busy device that is a moment after it left the screen.
        until("Android has stopped the app") { stopped() }
        launch()
        until("it is locked again") { "Unlock Chūi kanri" in dump() }
        assertTrue("ZQXLOCK" !in dump())
        // Leaving the prompt must not open anything.
        device.pressBack()
        // On Android 13 the first step back only closes the keyboard.
        if (!device.wait(Until.gone(By.textContains("Unlock Chūi kanri")), 2_000)) device.pressBack()
        see("Locked")
        gone("ZQXLOCK")
    }

    @Test fun withoutAScreenLockNothingIsShown() {
        fill()
        launch()
        see("no screen lock")
        gone("ZQXLOCK")
    }

    @Test fun firstRunLeadsToTheDemoAndBackWithoutStoringAnything() {
        launch()
        tap("Try it with invented messages")
        see("DEMO")
        see("Review #42")
        tap("Review #42")
        see("Model interpretation")
        device.pressBack()
        tap("Settings")
        see("DEMO")
        tap("Close demo")
        see("See what needs you in Slack")
        assertTrue(!target.getDatabasePath("brief.db").exists())
        assertTrue(!java.io.File(target.noBackupFilesDir, "database.key").exists())
    }

    @Test fun onlyTheDemoMayBeCapturedInAScreenshot() {
        val monitor = InstrumentationRegistry.getInstrumentation().addMonitor(MainActivity::class.java.name, null, false)
        launch()
        val activity = monitor.waitForActivityWithTimeout(6_000)
        fun secure() = activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
        until("the window is secure") { secure() }
        tap("Try it with invented messages")
        until("the demo can be captured") { !secure() }
        tap("Close demo")
        until("it is secure again") { secure() }
    }

    /** TalkBack declares itself an accessibility tool and still works. So does this test, which reads the same text. */
    @Test fun otherAccessibilityServicesCannotReadMessages() {
        assumeTrue("Android 13 has no such protection", Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        val spy = "${target.packageName}.test/io.github.arcbjorn.chuikanri.spy"
        fun spyOn(word: String) = shell("am broadcast --receiver-foreground -n $spy.SpyReceiver --es word $word").substringAfter("data=\"", "").substringBefore('"')
        fill()
        runBlocking { graph.store.update { it.copy(lock = it.lock.copy(enabled = false)) } }
        try {
            shell("settings put secure enabled_accessibility_services $spy.SpyService")
            until("the spy runs") { spyOn("x") != "off" }
            shell("am start -W -a android.settings.SETTINGS")
            until("the spy can read another app") { spyOn("Settings") == "visible" || spyOn("Network") == "visible" }
            launch()
            see("ZQXLOCK")
            repeat(5) {
                assertEquals("hidden", spyOn("ZQXLOCK"))
                Thread.sleep(200)
            }
        } finally {
            shell("settings delete secure enabled_accessibility_services")
        }
    }

    @Test fun eraseFromSettingsReturnsToTheFirstScreen() {
        fill()
        runBlocking { graph.store.update { it.copy(lock = it.lock.copy(enabled = false)) } }
        launch()
        see("ZQXLOCK")
        tap("Settings")
        tap("Erase everything")
        until("the button is there") { device.findObjects(By.text("Erase everything")).size >= 2 }
        device.findObjects(By.text("Erase everything")).last().click()
        tap("Erase")
        see("See what needs you in Slack")
        assertTrue(!target.getDatabasePath("brief.db").exists())
    }
}
