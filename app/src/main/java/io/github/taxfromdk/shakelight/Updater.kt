package io.github.taxfromdk.shakelight

import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Updates the app from its GitHub releases, without an app store.
 *
 * The newest version is read from where `releases/latest` redirects to, and the APK is handed
 * to Android's package installer. Android only accepts an update signed with the same key as
 * the installed app, so a tampered download cannot be installed.
 *
 * Android installs an update without asking only when the app was last installed by itself.
 * The first update therefore needs a confirmation in the app; later ones can be silent.
 */
object Updater {
    private const val TAG = "ShakeLight"
    private const val REPO = "https://github.com/taxfromdk/android_shake_light"
    private const val APK_NAME = "shakelight.apk"
    private const val TIMEOUT_MILLIS = 20_000
    private const val JOB_ID = 1
    private const val DAY_MILLIS = 24 * 60 * 60 * 1000L

    /** Network work runs here, one task at a time. */
    val worker: ExecutorService = Executors.newSingleThreadExecutor()

    fun installedVersion(context: Context): String =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0"

    /** True when [candidate] is a higher dotted version number than [current]. */
    fun isNewer(candidate: String, current: String): Boolean {
        val a = candidate.split('.').map { it.toIntOrNull() ?: 0 }
        val b = current.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** Extracts "1.8" from ".../releases/tag/v1.8". Null if it is not a version tag. */
    fun versionFromReleaseUrl(url: String): String? =
        url.substringAfterLast("/tag/", "")
            .removePrefix("v")
            .takeIf { it.matches(Regex("""\d+(\.\d+)*""")) }

    /**
     * Asks GitHub for the newest release and remembers the answer for the settings screen.
     * Returns the newer version, or null when the app is up to date. Blocks on the network.
     */
    @Throws(IOException::class)
    fun check(context: Context): String? {
        val connection = URL("$REPO/releases/latest").openConnection() as HttpURLConnection
        val latest = try {
            connection.instanceFollowRedirects = false
            connection.requestMethod = "HEAD"
            connection.connectTimeout = TIMEOUT_MILLIS
            connection.readTimeout = TIMEOUT_MILLIS
            connection.getHeaderField("Location")?.let(::versionFromReleaseUrl)
                ?: throw IOException("No release found (HTTP ${connection.responseCode})")
        } finally {
            connection.disconnect()
        }

        val installed = installedVersion(context)
        val newer = latest.takeIf { isNewer(it, installed) }
        Log.i(TAG, "Newest release is $latest, installed is $installed")
        Prefs.of(context).edit().putString(Prefs.UPDATE_AVAILABLE, newer).apply()
        return newer
    }

    /**
     * Downloads [version] and hands it to the package installer. Blocks on the network.
     *
     * With [silentOnly] the update is dropped if Android wants the user to confirm it; that
     * is for background updates, where no confirmation screen can be shown.
     */
    @Throws(IOException::class)
    fun install(context: Context, version: String, silentOnly: Boolean) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(
            PackageInstaller.SessionParams.MODE_FULL_INSTALL,
        )
        params.setAppPackageName(context.packageName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }

        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                val url = URL("$REPO/releases/download/v$version/$APK_NAME")
                val connection = url.openConnection() as HttpURLConnection
                try {
                    connection.connectTimeout = TIMEOUT_MILLIS
                    connection.readTimeout = TIMEOUT_MILLIS
                    if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                        throw IOException("Download failed (HTTP ${connection.responseCode})")
                    }
                    connection.inputStream.use { input ->
                        session.openWrite(APK_NAME, 0, -1).use { output ->
                            input.copyTo(output)
                            session.fsync(output)
                        }
                    }
                } finally {
                    connection.disconnect()
                }

                val result = Intent(context, UpdateReceiver::class.java)
                    .putExtra(UpdateReceiver.EXTRA_SILENT_ONLY, silentOnly)
                // The installer fills in the result, so the intent has to be mutable.
                val callback = PendingIntent.getBroadcast(
                    context,
                    sessionId,
                    result,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                session.commit(callback.intentSender)
            }
        } catch (e: IOException) {
            installer.abandonSession(sessionId)
            throw e
        }
        Log.i(TAG, "Update to $version handed to the installer")
    }

    /** Turns the daily background check on or off to match the setting. */
    fun schedule(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        if (!Prefs.of(context).getBoolean(Prefs.AUTO_UPDATE, true)) {
            scheduler.cancel(JOB_ID)
            return
        }
        if (scheduler.getPendingJob(JOB_ID) != null) return
        val job = JobInfo.Builder(JOB_ID, ComponentName(context, UpdateJobService::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(DAY_MILLIS)
            .setPersisted(true)
            .build()
        scheduler.schedule(job)
    }
}
