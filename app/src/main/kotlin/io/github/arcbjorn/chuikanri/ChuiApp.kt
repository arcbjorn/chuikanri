package io.github.arcbjorn.chuikanri

import android.app.Application
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import io.github.arcbjorn.chuikanri.capture.CaptureController
import io.github.arcbjorn.chuikanri.core.capture.Timekeeper
import io.github.arcbjorn.chuikanri.demo.Demo
import io.github.arcbjorn.chuikanri.model.Analyst
import io.github.arcbjorn.chuikanri.model.DeviceLimits
import io.github.arcbjorn.chuikanri.model.EngineLoader
import io.github.arcbjorn.chuikanri.model.ModelHost
import io.github.arcbjorn.chuikanri.model.ModelProcess
import io.github.arcbjorn.chuikanri.store.Store
import io.github.arcbjorn.chuikanri.store.StoreState
import io.github.arcbjorn.chuikanri.work.Alerts
import io.github.arcbjorn.chuikanri.work.Jobs
import io.github.arcbjorn.chuikanri.work.Refresher
import java.time.DateTimeException
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Clock
import java.time.ZoneId

class ChuiApp : Application() {
    lateinit var graph: Graph
        private set

    override fun onCreate() {
        super.onCreate()
        keepTextOutOfCrashReports()
        // The process of the model starts here as well. It must never open the database or read a notification.
        if (getProcessName() != packageName) return
        graph = Graph(this)
        graph.start()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (!::graph.isInitialized) return
        // The weights are by far the largest thing we hold. They come back on the next run.
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) graph.releaseModelIfIdle()
    }
}

val Context.graph: Graph get() = (applicationContext as ChuiApp).graph

/** What Android itself has learned from the network since the phone started. The app has no access to the network. */
private fun networkTime(): Instant? = try {
    SystemClock.currentNetworkTimeClock().instant()
} catch (_: DateTimeException) {
    null
}

/** Everything that lives as long as the process, wired by hand. */
class Graph(
    private val app: Context,
    val clock: Clock = Clock.systemUTC(),
    loader: EngineLoader = ModelProcess(app),
) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val zone: () -> ZoneId = { ZoneId.systemDefault() }
    private val time = Timekeeper(clock, ::networkTime)
    val store = Store(app)
    val host = ModelHost(app, scope, loader)
    val limits = DeviceLimits(app)
    val alerts = Alerts(app)
    val jobs = Jobs(app)
    val analyst = Analyst(store, host, limits, clock, zone)
    val capture = CaptureController(app, store, scope, clock, zone, time) { items, settings, generation ->
        refresher.afterCapture(items, settings, generation)
    }
    val refresher: Refresher by lazy { Refresher(app, store, capture, analyst, alerts, jobs, clock, zone, time) }
    val demo by lazy { Demo(app, clock, zone) }
    private var manual: Job? = null

    fun start() {
        capture.start()
        scope.launch {
            store.openRecords()
            // What an interrupted import left behind. Without a readable store nobody knows which file is in use.
            if (store.state.value !is StoreState.Unavailable) host.clean(store.settingsNow().model.file)
            refresher.maintain()
        }
        app.registerReceiver(
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    scope.launch { refresher.catchUp() }
                }
            },
            IntentFilter(Intent.ACTION_SCREEN_ON), Context.RECEIVER_NOT_EXPORTED,
        )
        // The user took the access away in Android's settings, so nothing of this app should stay on the screen.
        scope.launch { capture.accessGranted.drop(1).filter { !it }.collect { refresher.clearSurfaces() } }
    }

    /** A refresh the user asked for. A second tap while one is running changes nothing. */
    fun refresh() {
        if (manual?.isActive == true) return
        manual = scope.launch { refresher.run(manual = true) }
    }

    /** The app came to the front: expire, catch up on missed briefs and, when it is time, analyze. */
    fun opened() {
        scope.launch { refresher.opened() }
    }

    /** Ends any analysis, including one that a job or opening the app started. */
    suspend fun stopAnalysis() {
        analyst.stop()
        manual?.cancel()
    }

    fun releaseModelIfIdle() {
        if (!host.busy) scope.launch { host.close() }
    }

    /** Stops everything that could write, then deletes. The system's notification access has to be revoked separately. */
    suspend fun eraseAll() {
        capture.shut()
        store.erase {
            jobs.cancelAll()
            alerts.cancelAll()
            // Cancelled generations stop within moments. Should one hang, its result is refused by the generation check.
            withTimeoutOrNull(10_000) {
                stopAnalysis()
                host.close()
            }
        }
        // A run that was halfway through may have planned its jobs again.
        refresher.reschedule()
        refresher.clearSurfaces()
    }
}
