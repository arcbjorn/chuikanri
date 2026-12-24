package io.github.arcbjorn.chuikanri

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import io.github.arcbjorn.chuikanri.ui.MainActivity
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull

/** Drives the screen by visible text, like a person would. */
object Screen {
    val device: UiDevice by lazy {
        Configurator.getInstance().uiAutomationFlags = Device.KEEP_SERVICES
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    }
    private const val WAIT = 8_000L

    fun launch() = target.startActivity(Intent(target, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    fun see(text: String, wait: Long = WAIT) = assertNotNull("expected on screen: $text", device.wait(Until.findObject(By.textContains(text)), wait))
    fun gone(text: String) = assertNull("must not be on screen: $text", device.findObject(By.textContains(text)))
    /** The screen may redraw between finding a text and tapping it. Then it has to be found again. */
    fun tap(text: String) {
        repeat(3) {
            try {
                return find(text).click()
            } catch (_: StaleObjectException) {
                device.waitForIdle()
            }
        }
        find(text).click()
    }

    /** Looks for the text and scrolls down a little at a time until it is there. */
    fun find(text: String): UiObject2 {
        repeat(8) { round ->
            device.wait(Until.findObject(By.text(text)), if (round == 0) 3_000 else 700)?.let { return it }
            device.findObject(By.scrollable(true))?.scroll(Direction.DOWN, 0.5f)
        }
        throw AssertionError("not found on screen: $text")
    }

    /** Types into the field with this label. */
    fun type(label: String, text: String) {
        tap(label)
        device.wait(Until.findObject(By.focused(true).clazz("android.widget.EditText")), WAIT).text = text
    }

    fun dump(): String = java.io.ByteArrayOutputStream().also { device.dumpWindowHierarchy(it) }.toString()
}
