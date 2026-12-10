package io.github.taxfromdk.shakelight

import android.content.Context
import android.content.SharedPreferences
import android.os.UserManager

object Prefs {
    const val ENABLED = "enabled"
    const val SENSITIVITY = "sensitivity"
    const val VIBRATE_ON = "vibrate"
    const val VIBRATE_OFF = "vibrate_off"
    const val VIBRATE_REFUSED = "vibrate_refused"
    const val SLEEP_WHEN_STILL = "sleep_when_still"
    const val AUTO_UPDATE = "auto_update"

    /** Version string of a newer release found by the last check, absent when up to date. */
    const val UPDATE_AVAILABLE = "update_available"

    /** Slider position 0 (hard shake needed) to 9 (light shake is enough). */
    const val SENSITIVITY_MAX = 9
    const val SENSITIVITY_DEFAULT = 6

    /**
     * Cool-off slider position: 0 to 1 second in steps of 0.05 s.
     * (The key differs from the one used when the range was 0.5 to 5 s.)
     */
    const val COOLDOWN = "cooldown_step"
    const val COOLDOWN_MAX = 20
    const val COOLDOWN_DEFAULT = 4 // 200 ms
    private const val COOLDOWN_STEP_MS = 50L

    private const val FILE = "settings"

    /**
     * Settings live in device-protected storage so the service can read them after a reboot,
     * before the phone has been unlocked for the first time.
     */
    fun of(context: Context): SharedPreferences {
        val store = context.createDeviceProtectedStorageContext()
        if (context.getSystemService(UserManager::class.java).isUserUnlocked) {
            // One-time move of settings saved by versions that used the default storage.
            store.moveSharedPreferencesFrom(context, FILE)
        }
        return store.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    }

    fun cooldownMillis(prefs: SharedPreferences): Long {
        val step = prefs.getInt(COOLDOWN, COOLDOWN_DEFAULT).coerceIn(0, COOLDOWN_MAX)
        return COOLDOWN_STEP_MS * step
    }

    fun threshold(prefs: SharedPreferences): Float {
        val level = prefs.getInt(SENSITIVITY, SENSITIVITY_DEFAULT).coerceIn(0, SENSITIVITY_MAX)
        val span = ShakeDetector.MAX_THRESHOLD - ShakeDetector.MIN_THRESHOLD
        return ShakeDetector.MAX_THRESHOLD - span * level / SENSITIVITY_MAX
    }
}
