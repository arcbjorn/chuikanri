package io.github.arcbjorn.chuikanri

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.Until
import io.github.arcbjorn.chuikanri.Device.shell
import io.github.arcbjorn.chuikanri.Screen.device
import io.github.arcbjorn.chuikanri.Screen.launch
import io.github.arcbjorn.chuikanri.Screen.see
import io.github.arcbjorn.chuikanri.Screen.tap
import io.github.arcbjorn.chuikanri.ui.SettingPage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

/** Everything that can be tapped has a name for TalkBack and is large enough for a finger, on every screen. */
@RunWith(AndroidJUnit4::class)
class AccessibilityTest {
    private val problems = LinkedHashSet<String>()
    private var tappable = 0
    /** The navigation bar of the system can have one with the same name. */
    private val back = By.pkg(target.packageName).desc("Back")

    @Before fun start() {
        Device.requireEmulator()
        shell("locksettings clear --old 2468")
        runBlocking { target.graph.eraseAll() }
    }

    @After fun home() {
        shell("input keyevent HOME")
        runBlocking { target.graph.eraseAll() }
    }

    @Test fun theDemo() {
        launch()
        tap("Try it with invented messages")
        see("Review #42")
        look("Today")
        tap("Review #42")
        see("Model interpretation")
        look("Evidence")
        device.pressBack()
        for (tab in listOf("Briefings", "Ask", "Settings")) {
            tap(tab)
            look(tab)
        }
        tap("Close demo")
        result()
    }

    @Test fun theSettings() {
        runBlocking { checkNotNull(target.graph.store.update { capturing(Instant.now()).copy(lock = it.lock.copy(enabled = false)) }) }
        launch()
        tap("Settings")
        look("Settings")
        // On a small screen the first rows are out of sight now.
        repeat(5) { device.findObject(By.scrollable(true))?.scroll(Direction.UP, 1f) }
        for (page in SettingPage.entries) {
            tap(page.title)
            // While one screen replaces the other, the rows of the old one are still there and already empty.
            assertTrue(page.title, device.wait(Until.hasObject(back), 5_000))
            look(page.title)
            device.pressBack()
            assertTrue("back from ${page.title}", device.wait(Until.gone(back), 5_000))
        }
        result()
    }

    private fun result() {
        assertTrue("only $tappable things to tap were seen", tappable > 20)
        assertEquals("", problems.joinToString("\n"))
    }

    /** Looks at the screen from top to bottom. */
    private fun look(screen: String) {
        repeat(12) {
            device.waitForIdle()
            val root = InstrumentationRegistry.getInstrumentation().getUiAutomation(Device.KEEP_SERVICES).rootInActiveWindow ?: return@repeat
            visit(screen, root, null)
            try {
                val list = device.findObject(By.scrollable(true)) ?: return
                if (!list.scroll(Direction.DOWN, 0.6f)) return
            } catch (_: StaleObjectException) {
                // The screen was redrawn in between. The next round finds the list again.
            }
        }
    }

    private fun visit(screen: String, node: AccessibilityNodeInfo, list: Rect?) {
        val bounds = Rect().also(node::getBoundsInScreen)
        if ((node.isClickable || node.isCheckable) && node.isVisibleToUser) {
            tappable++
            val name = name(node)
            if (name.isBlank()) problems += "$screen: a ${node.className} at $bounds has no name"
            // Something that is only partly scrolled into view looks smaller than it is.
            val cut = list != null && (bounds.top <= list.top || bounds.bottom >= list.bottom)
            val least = 48 * target.resources.displayMetrics.density - 1
            if (!cut && (bounds.width() < least || bounds.height() < least)) problems += "$screen: \"$name\" is only ${bounds.width()} by ${bounds.height()} pixels, not $least"
        }
        val inside = if (node.isScrollable) bounds else list
        for (i in 0 until node.childCount) node.getChild(i)?.let { visit(screen, it, inside) }
    }

    /** TalkBack reads the text inside of something tappable as its name, but not what can be tapped by itself. */
    private fun name(node: AccessibilityNodeInfo): String {
        val own = listOfNotNull(node.contentDescription, node.text, node.hintText)
        val inside = (0 until node.childCount).mapNotNull(node::getChild).filter { !it.isClickable }.map(::name)
        return (own + inside).filter { it.isNotBlank() }.joinToString(" ")
    }
}
