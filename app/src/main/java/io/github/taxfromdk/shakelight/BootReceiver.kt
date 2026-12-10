package io.github.taxfromdk.shakelight

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Restarts shake detection after a reboot or an app update.
 *
 * LOCKED_BOOT_COMPLETED arrives before the phone has been unlocked for the first time, so the
 * gesture works straight after a restart.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            -> {
                ShakeService.sync(context)
                Updater.schedule(context)
            }
        }
    }
}
