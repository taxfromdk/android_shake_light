package io.github.taxfromdk.shakelight

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log

/**
 * Foreground service that listens to the accelerometer and toggles the torch on a shake.
 *
 * Being a foreground service keeps sensor delivery alive in the background. While the screen
 * is off a partial wake lock keeps the CPU awake, otherwise the accelerometer stops reporting
 * as soon as the phone goes to sleep.
 *
 * Keeping the CPU awake is what costs battery. So when the screen is off and the phone has
 * been lying still for a while, the service "dozes": it drops the wake lock and the
 * accelerometer and waits for a low-power wake-up sensor to report that the phone was picked
 * up or moved. This is only done on phones that have a pick-up sensor, since the generic
 * motion sensors take several seconds to react.
 *
 * All state below is touched on the sensor thread only, unless marked volatile.
 */
class ShakeService : Service(), SensorEventListener {

    private lateinit var prefs: SharedPreferences
    private lateinit var sensorManager: SensorManager
    private lateinit var cameraManager: CameraManager
    private lateinit var wakeLock: PowerManager.WakeLock
    private lateinit var sensorThread: HandlerThread
    private lateinit var sensorHandler: Handler

    private val detector = ShakeDetector()
    private var torchCameraId: String? = null

    @Volatile
    private var torchOn = false

    @Volatile
    private var vibrateOn = true

    @Volatile
    private var vibrateOff = true

    @Volatile
    private var vibrateRefused = true

    @Volatile
    private var sleepWhenStill = true

    private var screenOff = false
    private var dozing = false
    private var dozeStartedMillis = 0L
    private var motionClockRunning = false
    private var lastMotionNanos = 0L

    /** Fast wake-up sensor that reports the phone being picked up, if the phone has one. */
    private var pickupSensor: Sensor? = null

    /** Slower one-shot wake-up sensors, armed as well in case the pick-up sensor misses. */
    private var motionTriggers: List<Sensor> = emptyList()

    private val pickupListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            // Sensors that report on change send their current state when registered.
            if (SystemClock.elapsedRealtime() - dozeStartedMillis < PICKUP_SETTLE_MILLIS) return
            leaveDoze("picked up")
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private val motionTriggerListener = object : TriggerEventListener() {
        override fun onTrigger(event: TriggerEvent) {
            val name = event.sensor.name
            sensorHandler.post { leaveDoze(name) }
        }
    }

    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId == torchCameraId) torchOn = enabled
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    // Taken here, not on the sensor thread, so the phone cannot fall asleep
                    // in between.
                    holdWakeLock(true)
                    sensorHandler.post { onScreenChanged(off = true) }
                }
                Intent.ACTION_SCREEN_ON -> sensorHandler.post { onScreenChanged(off = false) }
            }
        }
    }

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        applyPrefs()
    }

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs.of(this)
        sensorManager = getSystemService(SensorManager::class.java)
        cameraManager = getSystemService(CameraManager::class.java)
        val power = getSystemService(PowerManager::class.java)
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ShakeLight:sensor")
        wakeLock.setReferenceCounted(false)

        sensorThread = HandlerThread("shake-sensor").apply { start() }
        sensorHandler = Handler(sensorThread.looper)

        torchCameraId = findTorchCamera(cameraManager)
        cameraManager.registerTorchCallback(torchCallback, sensorHandler)

        applyPrefs()
        prefs.registerOnSharedPreferenceChangeListener(prefsListener)

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        // Screen on/off are protected system broadcasts, so no export flag is needed.
        registerReceiver(screenReceiver, filter)

        pickupSensor = findPickupSensor(sensorManager)
        motionTriggers = listOfNotNull(
            sensorManager.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION),
            sensorManager.getDefaultSensor(Sensor.TYPE_MOTION_DETECT),
        ).filter { it.isWakeUpSensor && it.reportingMode == Sensor.REPORTING_MODE_ONE_SHOT }
        Log.i(TAG, "Pick-up sensor: ${pickupSensor?.name ?: "none, will not doze"}")

        val off = !power.isInteractive
        holdWakeLock(off)
        sensorHandler.post {
            screenOff = off
            startListening()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Must always be called promptly after startForegroundService().
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                buildNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, buildNotification())
        }

        if (intent?.action == ACTION_STOP) {
            prefs.edit().putBoolean(Prefs.ENABLED, false).apply()
        }
        if (!prefs.getBoolean(Prefs.ENABLED, false)) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        unregisterReceiver(screenReceiver)
        prefs.unregisterOnSharedPreferenceChangeListener(prefsListener)
        stopListening()
        disarmWakeSensors()
        cameraManager.unregisterTorchCallback(torchCallback)
        sensorThread.quitSafely()
        holdWakeLock(false)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onSensorChanged(event: SensorEvent) {
        val v = event.values
        if (detector.onSample(event.timestamp, v[0], v[1], v[2])) toggleTorch()
        dozeIfStill(event.timestamp)
    }

    private fun onScreenChanged(off: Boolean) {
        screenOff = off
        if (off) {
            motionClockRunning = false
            if (!dozing) {
                // Some phones drop sensor listeners when the screen turns off.
                stopListening()
                startListening()
            }
        } else {
            leaveDoze("screen on")
            holdWakeLock(false)
        }
    }

    /** Starts dozing once the screen is off and the phone has not moved for a while. */
    private fun dozeIfStill(timestampNanos: Long) {
        if (!screenOff || !sleepWhenStill || pickupSensor == null) {
            motionClockRunning = false
            return
        }
        if (!motionClockRunning || detector.lastMagnitude > STILL_LIMIT) {
            motionClockRunning = true
            lastMotionNanos = timestampNanos
        } else if (timestampNanos - lastMotionNanos > STILL_NANOS) {
            enterDoze()
        }
    }

    private fun enterDoze() {
        val pickup = pickupSensor ?: return
        dozing = true
        dozeStartedMillis = SystemClock.elapsedRealtime()
        if (pickup.reportingMode == Sensor.REPORTING_MODE_ONE_SHOT) {
            sensorManager.requestTriggerSensor(motionTriggerListener, pickup)
        } else {
            sensorManager.registerListener(
                pickupListener,
                pickup,
                SensorManager.SENSOR_DELAY_NORMAL,
                sensorHandler,
            )
        }
        for (sensor in motionTriggers) {
            sensorManager.requestTriggerSensor(motionTriggerListener, sensor)
        }
        stopListening()
        holdWakeLock(false)
        Log.i(TAG, "Dozing: phone is still")
    }

    private fun leaveDoze(reason: String) {
        if (!dozing) return
        // Wake-up sensors keep the phone awake just long enough to get here.
        holdWakeLock(screenOff)
        disarmWakeSensors()
        dozing = false
        motionClockRunning = false
        startListening()
        Log.i(TAG, "Awake: $reason")
    }

    private fun disarmWakeSensors() {
        sensorManager.unregisterListener(pickupListener)
        pickupSensor?.let { sensorManager.cancelTriggerSensor(motionTriggerListener, it) }
        for (sensor in motionTriggers) {
            sensorManager.cancelTriggerSensor(motionTriggerListener, sensor)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun applyPrefs() {
        detector.threshold = Prefs.threshold(prefs)
        detector.cooldownNanos = Prefs.cooldownMillis(prefs) * 1_000_000
        vibrateOn = prefs.getBoolean(Prefs.VIBRATE_ON, true)
        vibrateOff = prefs.getBoolean(Prefs.VIBRATE_OFF, true)
        vibrateRefused = prefs.getBoolean(Prefs.VIBRATE_REFUSED, true)
        sleepWhenStill = prefs.getBoolean(Prefs.SLEEP_WHEN_STILL, true)
        if (!sleepWhenStill && ::sensorHandler.isInitialized) {
            sensorHandler.post { leaveDoze("setting turned off") }
        }
    }

    private fun startListening() {
        val sensor = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (sensor == null) {
            Log.w(TAG, "No accelerometer")
            return
        }
        detector.reset()
        sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME, sensorHandler)
    }

    private fun stopListening() {
        sensorManager.unregisterListener(this)
    }

    // Held for as long as the screen is off and released on screen-on or destroy, by design.
    @SuppressLint("Wakelock", "WakelockTimeout")
    private fun holdWakeLock(hold: Boolean) {
        if (hold) {
            wakeLock.acquire()
        } else if (wakeLock.isHeld) {
            wakeLock.release()
        }
    }

    private fun toggleTorch() {
        val id = torchCameraId ?: return
        val target = !torchOn
        try {
            cameraManager.setTorchMode(id, target)
            torchOn = target
            if (if (target) vibrateOn else vibrateOff) buzz(if (target) BUZZ_ON else BUZZ_OFF)
        } catch (e: CameraAccessException) {
            // Typically the camera app is open and owns the flash.
            Log.w(TAG, "Could not switch torch", e)
            if (vibrateRefused) buzz(BUZZ_REFUSED)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Could not switch torch", e)
            if (vibrateRefused) buzz(BUZZ_REFUSED)
        }
    }

    private fun buzz(effect: VibrationEffect) {
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getSystemService(VibratorManager::class.java).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Vibrator::class.java)
        }
        vibrator.vibrate(effect)
    }

    private fun buildNotification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        // A channel's lock screen setting cannot be changed once created, hence the new id.
        manager.deleteNotificationChannel(OLD_CHANNEL_ID)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.channel_name),
                NotificationManager.IMPORTANCE_MIN,
            ).apply {
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_SECRET
            },
        )

        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, ShakeService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )

        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_torch)
            .setContentTitle(getString(R.string.notification_title))
            .setContentIntent(open)
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .addAction(
                Notification.Action.Builder(null, getString(R.string.notification_stop), stop)
                    .build(),
            )
            .build()
    }

    companion object {
        private const val TAG = "ShakeLight"
        private const val OLD_CHANNEL_ID = "shake"
        private const val CHANNEL_ID = "shake_hidden"
        private const val NOTIFICATION_ID = 1

        // Distinct patterns so the outcome is clear without looking.
        /** One pulse: the light turned on. */
        private val BUZZ_ON: VibrationEffect =
            VibrationEffect.createOneShot(60, VibrationEffect.DEFAULT_AMPLITUDE)

        /** Two short pulses: the light turned off. */
        private val BUZZ_OFF: VibrationEffect =
            VibrationEffect.createWaveform(longArrayOf(0, 40, 80, 40), -1)

        /** Three 200 ms pulses, 200 ms apart: the shake was refused, e.g. the camera is open. */
        private val BUZZ_REFUSED: VibrationEffect =
            VibrationEffect.createWaveform(longArrayOf(0, 200, 200, 200, 200, 200), -1)

        /** Movement below this (m/s², gravity removed) counts as lying still. */
        private const val STILL_LIMIT = 0.8f

        /** How long the phone must lie still with the screen off before dozing. */
        private const val STILL_NANOS = 20_000_000_000L
        private const val PICKUP_SETTLE_MILLIS = 500L

        /** Sensor.TYPE_PICK_UP_GESTURE, which is not in the public SDK. */
        private const val TYPE_PICK_UP_GESTURE = 25

        /**
         * A wake-up sensor that fires when the phone is picked up. Android has a standard type
         * for it, but several makers (OnePlus among them) expose their own instead, so the
         * name is checked as well.
         */
        fun findPickupSensor(manager: SensorManager): Sensor? =
            manager.getSensorList(Sensor.TYPE_ALL).firstOrNull { sensor ->
                val label = "${sensor.stringType} ${sensor.name}".lowercase()
                sensor.isWakeUpSensor && (
                    sensor.type == TYPE_PICK_UP_GESTURE ||
                        "pickup" in label || "pick_up" in label || "pick up" in label
                    )
            }

        const val ACTION_STOP = "io.github.taxfromdk.shakelight.STOP"

        /** Starts or stops the service to match the saved setting. */
        fun sync(context: Context) {
            val intent = Intent(context, ShakeService::class.java)
            if (Prefs.of(context).getBoolean(Prefs.ENABLED, false)) {
                context.startForegroundService(intent)
            } else {
                context.stopService(intent)
            }
        }

        /** The back camera's flash if there is one, otherwise any flash. */
        fun findTorchCamera(manager: CameraManager): String? {
            var fallback: String? = null
            try {
                for (id in manager.cameraIdList) {
                    val info = manager.getCameraCharacteristics(id)
                    if (info.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) != true) continue
                    if (info.get(CameraCharacteristics.LENS_FACING) ==
                        CameraCharacteristics.LENS_FACING_BACK
                    ) {
                        return id
                    }
                    if (fallback == null) fallback = id
                }
            } catch (e: CameraAccessException) {
                Log.w(TAG, "Could not list cameras", e)
            }
            return fallback
        }
    }
}
