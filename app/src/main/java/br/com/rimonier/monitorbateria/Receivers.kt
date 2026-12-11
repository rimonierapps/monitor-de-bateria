package br.com.rimonier.monitorbateria

import android.app.job.JobParameters
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class DailyReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val pending = goAsync()
        Thread {
            try { Store.collect(c, true); Store.schedule(c); Store.schedulePeriodic(c) } finally { pending.finish() }
        }.start()
    }
}

class SampleJob : JobService() {
    override fun onStartJob(p: JobParameters): Boolean {
        Thread {
            try {
                val due = System.currentTimeMillis() - Store.prefs(this).getLong("lastNative", 0) > 12 * HOUR
                Store.collect(this, due)
            } finally { jobFinished(p, false) }
        }.start()
        return true
    }

    override fun onStopJob(p: JobParameters): Boolean = true
}
