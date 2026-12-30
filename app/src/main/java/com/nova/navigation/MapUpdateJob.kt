package com.nova.navigation

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import kotlin.concurrent.thread

/** Android runs this about twice a day, only on unmetered Wi-Fi: Nova offline maps older than 7 days are refreshed, with the country map and the route maps (Settings 3.11). */
class MapUpdateJob : JobService() {
    override fun onStartJob(p: JobParameters): Boolean {
        thread(name = "NovaMapJob") {
            try { NovaAuto.weeklyRun(applicationContext) } catch (_: Throwable) {} finally { jobFinished(p, false) }
        }
        return true
    }

    override fun onStopJob(p: JobParameters?): Boolean { NovaTiles.cancel(); return true }

    companion object {
        private const val ID = 7802
        fun schedule(c: Context) {
            val js = c.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
            if (android.os.Build.VERSION.SDK_INT >= 24 && js.getPendingJob(ID) != null) return
            js.schedule(JobInfo.Builder(ID, ComponentName(c, MapUpdateJob::class.java))
                .setPeriodic(12L * 3600_000L)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .also { if (android.os.Build.VERSION.SDK_INT >= 26) it.setRequiresStorageNotLow(true) }
                .setPersisted(false)
                .build())
        }
    }
}
