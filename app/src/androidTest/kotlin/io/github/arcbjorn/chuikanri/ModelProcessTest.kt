package io.github.arcbjorn.chuikanri

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.arcbjorn.chuikanri.Device.shell
import io.github.arcbjorn.chuikanri.Device.until
import io.github.arcbjorn.chuikanri.core.inference.ComputeBackend
import io.github.arcbjorn.chuikanri.core.inference.EngineError
import io.github.arcbjorn.chuikanri.core.inference.EngineException
import io.github.arcbjorn.chuikanri.core.inference.GenerationRequest
import io.github.arcbjorn.chuikanri.core.schedule.InferenceState
import io.github.arcbjorn.chuikanri.model.Analyst
import io.github.arcbjorn.chuikanri.model.DeviceLimits
import io.github.arcbjorn.chuikanri.model.FakeModelService
import io.github.arcbjorn.chuikanri.model.ModelHost
import io.github.arcbjorn.chuikanri.model.ModelProcess
import io.github.arcbjorn.chuikanri.store.ErasableFiles
import io.github.arcbjorn.chuikanri.store.ModelSettings
import io.github.arcbjorn.chuikanri.ui.Reader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Duration
import java.time.ZoneOffset
import kotlin.system.measureTimeMillis

/** A real second process that really crashes and hangs. Only the model in it is a stand-in. */
@RunWith(AndroidJUnit4::class)
class ModelProcessTest {
    private val box = Sandbox()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val host = ModelHost(box, scope, minFree = 0, ModelProcess(target, FakeModelService::class.java))
    private val process = "${target.packageName}:fakemodel"

    @After fun clean() {
        runBlocking { host.close() }
        scope.cancel()
        box.close()
    }

    private fun model(name: String = "model") = ModelSettings("$name.litertlm", "Stand-in", "abc").also {
        File(ErasableFiles.models(box).apply { mkdirs() }, it.file!!).writeText("not read by the stand-in")
    }

    private fun pid() = shell("pidof $process").trim()
    private fun ask(text: String, timeout: Long = 20_000) = GenerationRequest("", text, "{}", 10, timeout)
    private suspend fun error(settings: ModelSettings, request: GenerationRequest) = (runCatching { host.use(settings) { it.generate(request) } }.exceptionOrNull() as? EngineException)?.error

    @Test fun itsMemoryAndItsProcessGoAwayWithTheModel() = runBlocking {
        host.use(model()) { engine ->
            assertEquals("""{"items":[]}""", engine.generate(ask("hello")).text)
            assertTrue("${engine.memory()} KB", engine.memory()!! > 1_000)
            assertNotEquals(android.os.Process.myPid().toString(), pid())
            val files = shell("run-as ${target.packageName} ls -l /proc/${pid()}/fd")
            assertTrue("the process was looked at", "->" in files)
            assertFalse("the model has no business in the database", "brief.db" in files)
        }
        host.close()
        assertEquals("", pid())
    }

    @Test fun aCrashEndsOnlyTheModelAndTheCpuIsNext() = runBlocking {
        val settings = model()
        assertEquals(EngineError.CRASHED, error(settings, ask("CRASH")))
        assertEquals(EngineError.CRASHED, host.status.value.lastError)
        assertTrue(host.status.value.gpuFailed)
        host.use(settings) { engine ->
            assertEquals(ComputeBackend.CPU, engine.backend)
            engine.generate(ask("hello"))
        }
        Unit
    }

    /** The way Android's memory limit ends it. Nothing was being read, so this says nothing about the GPU. */
    @Test fun aProcessThatIsKilledWhileIdleComesBackOnlyWhenItIsNeeded() = runBlocking {
        val settings = model()
        host.use(settings) { }
        android.os.Process.killProcess(pid().toInt())
        until("it is gone") { pid() == "" }
        repeat(25) {
            delay(100)
            assertEquals("Android must not start an empty one", "", pid())
        }
        assertEquals(ComputeBackend.GPU, host.use(settings) { engine -> engine.generate(ask("hello")); engine.backend })
        assertFalse(host.status.value.gpuFailed)
    }

    /** From Android 17 on, both processes share one limit. Android must choose the model and not the one that captures. */
    @Test fun theMemoryLimitEndsTheModelAndNotTheApp() = runBlocking {
        val status = shell("am memory-limiter status")
        assumeTrue("this Android limits no memory: $status", "limits=true" in status && "killing=true" in status)
        val settings = model()
        val uid = android.os.Process.myUid()
        shell("am memory-limiter manual -u $uid 1024MB")
        try {
            assertEquals(EngineError.OUT_OF_MEMORY, error(settings, ask("MEMORY", timeout = 180_000)))
        } finally {
            shell("am memory-limiter manual -u $uid none")
        }
        assertEquals("the next one starts as usual", """{"items":[]}""", host.use(settings) { it.generate(ask("hello")).text })
    }

    @Test fun aGpuThatCrashesOrGarblesIsNotUsed() = runBlocking {
        for (name in listOf("gpu-crashes", "gpu-garbles")) {
            host.retryGpu()
            assertEquals(name, ComputeBackend.CPU, host.use(model(name)) { it.backend })
            assertTrue(name, host.status.value.gpuFailed)
        }
        host.retryGpu()
        assertEquals(ComputeBackend.GPU, host.use(model()) { it.backend })
    }

    @Test fun aCallThatNeverReturnsIsEnded() = runBlocking {
        val settings = model()
        val took = measureTimeMillis { assertEquals(EngineError.TIMEOUT, error(settings, ask("HANG", timeout = 100))) }
        assertTrue("${took}ms", took < 15_000)
        until("the hanging process is gone") { pid() == "" }
        assertEquals("""{"items":[]}""", host.use(settings) { it.generate(ask("hello")).text })
    }

    @Test fun stoppingDoesNotWaitForNativeCode() = runBlocking {
        val settings = model()
        val run = async(Dispatchers.Default) { host.use(settings) { it.generate(ask("HANG")) } }
        until("the model is working") { host.status.value.loaded }
        delay(300)
        val took = measureTimeMillis { run.cancelAndJoin() }
        assertTrue("${took}ms", took < 6_000)
        until("the hanging process is gone") { pid() == "" }
    }

    /** One message ends the process whenever the model reads it. Everything else still gets read, in the same run. */
    @Test fun aMessageThatCrashesTheModelCostsOnlyItsOwnReading() = runBlocking {
        val clock = TestClock()
        val store = box.store()
        val settings = capturing(clock.now).copy(model = model())
        checkNotNull(store.update { settings })
        store.write(store.currentGeneration) { r ->
            r.ingest(dm("CRASH", clock.now.minusSeconds(30), "Kim"), ADAPTER, settings, clock.now)
            r.ingest(dm("Fine", clock.now.minusSeconds(60), "Mika"), ADAPTER, settings, clock.now)
            r.ingest(dm("Fine as well", clock.now.minusSeconds(90), "Sam"), ADAPTER, settings, clock.now)
        }
        val analyst = Analyst(store, host, DeviceLimits(target), clock) { ZoneOffset.UTC }
        assertTrue(analyst.run(true, Duration.ofMinutes(5)))
        assertEquals(InferenceState.READY to 0, analyst.status.value.let { it.state to it.pending })
        val today = Reader((store.state.value as io.github.arcbjorn.chuikanri.store.StoreState.Open).records, flowOf(settings), clock, { ZoneOffset.UTC }).today.first()
        assertEquals("only that message", 1, today.unread)
        assertTrue(today.lastAnalysis != null)
    }
}
