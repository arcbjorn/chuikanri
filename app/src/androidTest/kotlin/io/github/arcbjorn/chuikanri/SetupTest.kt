package io.github.arcbjorn.chuikanri

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import io.github.arcbjorn.chuikanri.Device.publish
import io.github.arcbjorn.chuikanri.Device.shell
import io.github.arcbjorn.chuikanri.Device.until
import io.github.arcbjorn.chuikanri.Screen.device
import io.github.arcbjorn.chuikanri.Screen.find
import io.github.arcbjorn.chuikanri.Screen.launch
import io.github.arcbjorn.chuikanri.Screen.see
import io.github.arcbjorn.chuikanri.Screen.tap
import io.github.arcbjorn.chuikanri.Screen.type
import io.github.arcbjorn.chuikanri.core.schedule.CaptureState
import io.github.arcbjorn.chuikanri.core.synthetic.Corpus
import io.github.arcbjorn.chuikanri.ui.Reader
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.regex.Pattern

/** The whole way from the first screen to a ranked message, through the real interface. */
@RunWith(AndroidJUnit4::class)
class SetupTest {
    private val graph get() = target.graph

    @Before fun fresh() {
        Device.requireEmulator()
        shell("locksettings clear --old 2468")
        shell("pm grant ${Device.PUBLISHER} android.permission.POST_NOTIFICATIONS")
        shell("cmd connectivity airplane-mode enable")
        publish("CLEAR")
        runBlocking { graph.eraseAll() }
        shell("locksettings set-pin 2468")
    }

    @After fun clean() {
        shell("input keyevent HOME")
        shell("locksettings clear --old 2468")
        publish("CLEAR")
        runBlocking { graph.eraseAll() }
        Device.revokeListener()
        shell("cmd connectivity airplane-mode disable")
    }

    private fun setUp() {
        launch()
        tap("Set it up")
        type("Your names", "Ada")
        tap("Continue")
        see("What may be captured?")
        assertFalse(runBlocking { graph.store.settingsNow().capture.enabled })
        tap("Selected workspaces and channels")
        type("Workspace name, exactly as Slack shows it", Corpus.WORKSPACE)
        tap("Every conversation in it")
        tap("Continue")
        see("Are you allowed to do this?")
        assertFalse("continue needs the confirmation", find("Continue").let { it.isEnabled && it.parent.isEnabled })
        device.findObject(By.checkable(true)).click()
        tap("Continue")
        see("Android has no Slack-only option")
        // A person does this in Android settings. The test uses the shell instead.
        Device.allowListener()
        see("Access is granted")
        tap("Continue")
        see("Step 5 of 5")
        assertFalse(runBlocking { graph.store.settingsNow().capture.enabled })
        tap("Start capture")
        // Slack is not on this emulator, so the test source is switched on the way a tester would do it.
        runBlocking { graph.store.update { it.copy(acceptSyntheticPublisher = true) } }
        until("it listens") { graph.capture.state.first() == CaptureState.LISTENING }
        see("Listening")
        tap("Open Today")
        see("Based on captured notifications")
    }

    private fun unlock() {
        until("the system asks for the PIN") { "Unlock Chūi kanri" in Screen.dump() }
        shell("input text 2468"); shell("input keyevent ENTER")
    }

    @Test fun setupLeadsToAWorkingBrief() {
        setUp()
        see("No Slack notifications were captured")
        publish("REVIEW")
        see("Ada, can you review #42 today?")
        tap("Ada, can you review #42 today?")
        see("Names you in a request")
        find("Open in Slack")
        device.pressBack()
        tap("Done")
        see("No open requests in 1 captured message")
    }

    /**
     * Imports real weights through the system file picker and reads a message with them, without a network.
     * Needs the file in Downloads and `-e realModel gemma-4-E2B-it.litertlm`. An emulator says nothing about speed.
     */
    @Test fun realModelReadsAMessageOffline() {
        val name = InstrumentationRegistry.getArguments().getString("realModel")
        assumeTrue("no model given", name != null)
        assertEquals("1", shell("settings get global airplane_mode_on").trim())
        setUp()
        publish("REVIEW")
        see("Ada, can you review #42 today?")
        tap("Settings")
        tap("Local model")
        find("Choose a file").click()
        // The app's own screen names the file too, so look only inside the picker.
        val file = device.wait(Until.findObject(By.pkg(Pattern.compile(".*documentsui")).textStartsWith(name!!.take(12))), 10_000)
        checkNotNull(file) { "the picker does not show $name" }.click()
        // Choosing a file leaves the app, so it is locked again.
        unlock()
        until("the model passed its test", 170) { graph.store.settingsNow().model.file != null }
        val settings = runBlocking { graph.store.settingsNow() }
        assertTrue(File(target.noBackupFilesDir, "models/${settings.model.file}").length() > 1_000_000_000)
        runBlocking { graph.refresher.run(manual = true) }
        val items = runBlocking { Reader(graph.store.openRecords()!!, graph.store.settings, graph.clock, graph.zone).items.first() }
        val out = android.os.Bundle().apply { putString("model", "${settings.model.name}, ${graph.host.status.value}, ${graph.analyst.status.value}, reading=${items.map { it.reading }}") }
        InstrumentationRegistry.getInstrumentation().sendStatus(2, out)
        assertEquals(1, items.size)
        assertTrue(items.single().reading.orEmpty().contains("42"))
        // The weights are in a process of their own, and its log must not show what it read.
        val model = shell("pidof ${target.packageName}:model").trim()
        assertTrue("the model has its own process", model.isNotEmpty() && model != android.os.Process.myPid().toString())
        val log = shell("logcat -d --pid=$model")
        assertTrue("the log was read", log.length > 100)
        assertTrue(log, "#42" !in log && "review" !in log)
    }
}
