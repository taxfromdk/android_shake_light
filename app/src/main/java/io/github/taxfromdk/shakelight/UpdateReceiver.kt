package io.github.taxfromdk.shakelight

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log

/** Receives the package installer's verdict on an update started by [Updater]. */
class UpdateReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(
            PackageInstaller.EXTRA_STATUS,
            PackageInstaller.STATUS_FAILURE,
        )
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = confirmationIntent(intent)
                if (intent.getBooleanExtra(EXTRA_SILENT_ONLY, true) || confirm == null) {
                    // A background update cannot show the confirmation. Drop it; the
                    // settings screen offers the update instead.
                    val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
                    if (sessionId != -1) {
                        context.packageManager.packageInstaller.abandonSession(sessionId)
                    }
                    Log.i(TAG, "Update needs confirmation; waiting for the user")
                } else {
                    context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }

            PackageInstaller.STATUS_SUCCESS -> {
                Prefs.of(context).edit().remove(Prefs.UPDATE_AVAILABLE).apply()
                Log.i(TAG, "Update installed")
            }

            else -> Log.w(
                TAG,
                "Update failed ($status): " +
                    intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE),
            )
        }
    }

    private fun confirmationIntent(intent: Intent): Intent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_INTENT)
        }

    companion object {
        private const val TAG = "ShakeLight"
        const val EXTRA_SILENT_ONLY = "silent_only"
    }
}
