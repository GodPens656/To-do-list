package ru.diary.compose

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.minutes

/** Backstop for a lost one-shot alarm, including when exact alarm access is revoked. */
class ReminderRecoveryService : JobService() {
    private var running: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        running = CoroutineScope(Dispatchers.Main).launch {
            try {
                withContext(Dispatchers.IO) { AndroidReminders.recover(applicationContext) }
                jobFinished(params, false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "Failed to recover reminders", error)
                jobFinished(params, true)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running?.cancel()
        return true
    }

    internal companion object {
        private const val TAG = "ReminderRecovery"
        private const val JOB_ID = 1

        fun configure(context: Context, intervalMinutes: Int?) {
            val jobs = context.getSystemService(JobScheduler::class.java)
            try {
                if (intervalMinutes == null) {
                    jobs.cancel(JOB_ID)
                    return
                }
                val period = maxOf(JobInfo.getMinPeriodMillis(), intervalMinutes.minutes.inWholeMilliseconds)
                if (jobs.getPendingJob(JOB_ID)?.intervalMillis == period) return
                val job = JobInfo.Builder(JOB_ID, ComponentName(context, ReminderRecoveryService::class.java))
                    .setPeriodic(period)
                    .setPersisted(true)
                    .build()
                if (jobs.schedule(job) != JobScheduler.RESULT_SUCCESS) Log.w(TAG, "Recovery job unavailable")
            } catch (error: RuntimeException) {
                Log.w(TAG, "Cannot configure reminder recovery", error)
            }
        }
    }
}
