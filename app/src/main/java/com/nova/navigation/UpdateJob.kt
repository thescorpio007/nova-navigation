package com.nova.navigation

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import kotlin.concurrent.thread

/** After Shut off, Android runs this about once a day: it only looks for a new build and posts a notification. */
class UpdateJob : JobService() {
    override fun onStartJob(p: JobParameters): Boolean {
        thread {
            try { UpdateWatcher.notifyNew(applicationContext) } catch (_: Throwable) {} finally { jobFinished(p, false) }
        }
        return true
    }

    override fun onStopJob(p: JobParameters?): Boolean = false

    companion object {
        private const val ID = 7801
        fun schedule(c: Context) {
            val js = c.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
            js.schedule(JobInfo.Builder(ID, ComponentName(c, UpdateJob::class.java))
                .setPeriodic(24L * 3600_000L)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(false)
                .build())
        }
        fun cancel(c: Context) { try { (c.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler).cancel(ID) } catch (_: Throwable) {} }
    }
}
