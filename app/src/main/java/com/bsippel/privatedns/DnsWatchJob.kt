package com.bsippel.privatedns

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context

/**
 * Wakes up whenever the Private DNS setting changes so the widget updates
 * right after you flip it in Settings. Content-trigger jobs fire once, so it
 * re-arms itself each time.
 */
class DnsWatchJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        PrivateDns.refreshUi(this)
        schedule(this)
        return false
    }

    override fun onStopJob(params: JobParameters) = false

    companion object {
        private const val JOB_ID = 1

        fun schedule(context: Context) {
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, DnsWatchJob::class.java))
                .addTriggerContentUri(JobInfo.TriggerContentUri(PrivateDns.modeUri, 0))
                .addTriggerContentUri(JobInfo.TriggerContentUri(PrivateDns.specifierUri, 0))
                .setTriggerContentUpdateDelay(0)
                .setTriggerContentMaxDelay(500)
                .build()
            context.getSystemService(JobScheduler::class.java).schedule(job)
        }

        fun cancel(context: Context) =
            context.getSystemService(JobScheduler::class.java).cancel(JOB_ID)
    }
}
