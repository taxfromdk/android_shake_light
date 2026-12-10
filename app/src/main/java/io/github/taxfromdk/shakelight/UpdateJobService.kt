package io.github.taxfromdk.shakelight

import android.app.job.JobParameters
import android.app.job.JobService
import android.util.Log
import java.io.IOException

/** Daily background check that installs a newer release when Android allows it silently. */
class UpdateJobService : JobService() {

    override fun onStartJob(params: JobParameters): Boolean {
        Updater.worker.execute {
            try {
                val newer = Updater.check(this)
                if (newer != null) Updater.install(this, newer, silentOnly = true)
            } catch (e: IOException) {
                Log.w(TAG, "Background update failed", e)
            }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = false

    private companion object {
        const val TAG = "ShakeLight"
    }
}
