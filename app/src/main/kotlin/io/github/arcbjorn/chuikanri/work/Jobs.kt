package io.github.arcbjorn.chuikanri.work

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.arcbjorn.chuikanri.core.schedule.ScheduleConfig
import io.github.arcbjorn.chuikanri.core.schedule.ScheduleMode
import io.github.arcbjorn.chuikanri.graph
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant

/**
 * Two unique jobs, both without any input data: a periodic one for expiry and analysis, and one aimed at
 * the next fixed brief. Android may run either late, and the planner copes with that.
 */
class Jobs(private val context: Context) {
    private val manager get() = WorkManager.getInstance(context)

    fun schedule(config: ScheduleConfig, nextBrief: Instant?, now: Instant) {
        val every = if (config.mode == ScheduleMode.ON_DEMAND) Duration.ofHours(2) else Duration.ofMinutes(config.analysisMinutes.coerceAtLeast(15).toLong())
        manager.enqueueUniquePeriodicWork(
            PERIODIC,
            ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<RefreshWorker>(every).setInitialDelay(every).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, Duration.ofMinutes(5)).build(),
        )
        if (nextBrief == null) {
            manager.cancelUniqueWork(BRIEF)
        } else {
            manager.enqueueUniqueWork(
                BRIEF,
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<BriefWorker>().setInitialDelay(Duration.between(now, nextBrief).coerceAtLeast(Duration.ZERO).plusSeconds(1)).build(),
            )
        }
    }

    fun cancelAll() {
        manager.cancelUniqueWork(PERIODIC)
        manager.cancelUniqueWork(BRIEF)
        manager.pruneWork()
    }

    companion object {
        const val PERIODIC = "refresh"
        const val BRIEF = "brief"
    }
}

/** Expiry, analysis and any brief that is due. */
class RefreshWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        applicationContext.graph.refresher.run(manual = false)
        // What is left waits for the next period. Retrying sooner would only cost battery.
        return Result.success()
    }
}

class BriefWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        // Running this also schedules the following brief, which would replace and cancel this very job.
        applicationContext.graph.scope.launch { applicationContext.graph.refresher.run(manual = false) }.join()
        return Result.success()
    }
}

/** A new time zone or clock setting moves the next local brief. */
class ClockChangeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_TIMEZONE_CHANGED && intent.action != Intent.ACTION_TIME_CHANGED) return
        val pending = goAsync()
        context.graph.scope.launch {
            try {
                context.graph.refresher.maintain()
            } finally {
                pending.finish()
            }
        }
    }
}
