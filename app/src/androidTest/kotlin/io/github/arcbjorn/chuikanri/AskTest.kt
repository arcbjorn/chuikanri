package io.github.arcbjorn.chuikanri

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.arcbjorn.chuikanri.Device.shell
import io.github.arcbjorn.chuikanri.Screen.gone
import io.github.arcbjorn.chuikanri.Screen.launch
import io.github.arcbjorn.chuikanri.Screen.see
import io.github.arcbjorn.chuikanri.Screen.tap
import io.github.arcbjorn.chuikanri.Screen.type
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Questions typed into the demo, answered from its invented messages without a model. */
@RunWith(AndroidJUnit4::class)
class AskTest {
    @Before fun openTheDemo() {
        Device.requireEmulator()
        shell("locksettings clear --old 2468")
        runBlocking { target.graph.eraseAll() }
        launch()
        tap("Try it with invented messages")
        tap("Ask")
    }

    @After fun closeIt() {
        tap("Close demo")
        shell("input keyevent HOME")
    }

    private fun ask(question: String) {
        type("Question or words to find", question)
        tap("Search")
    }

    @Test fun questionsAreAnsweredWithTheirSources() {
        ask("who is waiting on me in #checkout?")
        see("Mina Cho: Confirm the new p95 on the dashboard")
        gone("Sam Rivera: Review #42")
        tap("Show the source")
        see("Ada, please confirm the new p95 on the dashboard before 17:00 UTC")
        Screen.device.pressBack()

        ask("What do I owe Sam?")
        see("Sam Rivera: Review #42")
        gone("Mina Cho: Confirm")

        ask("what does Leo need from me?")
        see("Leo Brandt: Can you check the ledger export job?")
        see("The sender may have withdrawn this")

        ask("what does Nora need from me?")
        see("Nora Lind: the refund export only has 3 lines since this morning … can you have a look?")

        ask("what does Jonas need from me?")
        see("Jonas Holt: can you find out why staging rejects my password?")
        see("Jonas Holt wrote later: “caps lock. I'm so sorry”")

        ask("What is due?")
        see("Every open request that names a deadline")
        see("Mina Cho: Confirm the new p95")

        ask("what was decided about query caching")
        see("Dana Fox: Roll back the connection pool change")

        ask("kubernetes")
        see("Insufficient captured evidence")
    }
}
