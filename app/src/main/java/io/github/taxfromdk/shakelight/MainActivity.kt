package io.github.taxfromdk.shakelight

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import java.io.IOException

class MainActivity : Activity(), SensorEventListener {

    /** Runs the same detection as the service, only to feed the live graph. */
    private val preview = ShakeDetector()
    private lateinit var graph: ShakeGraphView
    private lateinit var sensorManager: SensorManager

    private lateinit var cooldownLabel: TextView
    private lateinit var enable: Switch
    private lateinit var versionStatus: TextView
    private lateinit var updateButton: Button
    private lateinit var batteryStatus: TextView
    private lateinit var batteryButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        val prefs = Prefs.of(this)

        enable = findViewById(R.id.enable)
        batteryStatus = findViewById(R.id.battery_status)
        batteryButton = findViewById(R.id.battery_button)

        sensorManager = getSystemService(SensorManager::class.java)
        graph = findViewById(R.id.graph)
        cooldownLabel = findViewById(R.id.cooldown_label)
        cooldownLabel.labelFor = R.id.cooldown // Its text is set in code, so is the link.
        showThreshold(Prefs.threshold(prefs))
        showCooldown(Prefs.cooldownMillis(prefs))

        val hasFlash =
            ShakeService.findTorchCamera(getSystemService(CameraManager::class.java)) != null
        if (!hasFlash) {
            enable.isEnabled = false
            batteryStatus.setText(R.string.no_flash)
            batteryButton.visibility = View.GONE
        }

        enable.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(Prefs.ENABLED, checked).apply()
            ShakeService.sync(this)
        }

        findViewById<SeekBar>(R.id.sensitivity).apply {
            progress = prefs.getInt(Prefs.SENSITIVITY, Prefs.SENSITIVITY_DEFAULT)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                    prefs.edit().putInt(Prefs.SENSITIVITY, value).apply()
                    showThreshold(Prefs.threshold(prefs))
                }

                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
            })
        }

        findViewById<SeekBar>(R.id.cooldown).apply {
            max = Prefs.COOLDOWN_MAX
            progress = prefs.getInt(Prefs.COOLDOWN, Prefs.COOLDOWN_DEFAULT)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                    prefs.edit().putInt(Prefs.COOLDOWN, value).apply()
                    showCooldown(Prefs.cooldownMillis(prefs))
                }

                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
            })
        }

        for ((id, key) in listOf(
            R.id.vibrate_on to Prefs.VIBRATE_ON,
            R.id.vibrate_off to Prefs.VIBRATE_OFF,
            R.id.vibrate_refused to Prefs.VIBRATE_REFUSED,
            R.id.sleep_when_still to Prefs.SLEEP_WHEN_STILL,
        )) {
            findViewById<Switch>(id).apply {
                isChecked = prefs.getBoolean(key, true)
                setOnCheckedChangeListener { _, checked ->
                    prefs.edit().putBoolean(key, checked).apply()
                }
            }
        }

        // Only offered on phones with a pick-up sensor; without one the app never dozes.
        if (ShakeService.findPickupSensor(sensorManager) == null) {
            findViewById<View>(R.id.sleep_when_still).visibility = View.GONE
            findViewById<View>(R.id.sleep_when_still_hint).visibility = View.GONE
        }

        batteryButton.setOnClickListener { askForBatteryExemption() }

        versionStatus = findViewById(R.id.version_status)
        updateButton = findViewById(R.id.update_button)
        findViewById<Switch>(R.id.auto_update).apply {
            isChecked = prefs.getBoolean(Prefs.AUTO_UPDATE, true)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean(Prefs.AUTO_UPDATE, checked).apply()
                Updater.schedule(this@MainActivity)
            }
        }
        Updater.schedule(this)
    }

    /** Shows the installed version and, if the last check found one, the newer version. */
    private fun showVersion() {
        val installed = Updater.installedVersion(this)
        val available = Prefs.of(this).getString(Prefs.UPDATE_AVAILABLE, null)
            ?.takeIf { Updater.isNewer(it, installed) }
        updateButton.isEnabled = true
        if (available == null) {
            versionStatus.text = getString(R.string.version_current, installed)
            updateButton.setText(R.string.update_check)
            updateButton.setOnClickListener { checkForUpdate() }
        } else {
            versionStatus.text = getString(R.string.version_available, installed, available)
            updateButton.text = getString(R.string.update_install, available)
            updateButton.setOnClickListener { installUpdate(available) }
        }
    }

    private fun checkForUpdate() {
        val installed = Updater.installedVersion(this)
        updateButton.isEnabled = false
        versionStatus.setText(R.string.version_checking)
        Updater.worker.execute {
            val result = try {
                Result.success(Updater.check(this))
            } catch (e: IOException) {
                Result.failure(e)
            }
            runOnUiThread {
                showVersion()
                if (result.isFailure) {
                    versionStatus.text = getString(R.string.version_failed, installed)
                } else if (result.getOrNull() == null) {
                    versionStatus.text = getString(R.string.version_up_to_date, installed)
                }
            }
        }
    }

    private fun installUpdate(version: String) {
        val installed = Updater.installedVersion(this)
        updateButton.isEnabled = false
        versionStatus.text = getString(R.string.version_downloading, version)
        Updater.worker.execute {
            val failed = try {
                // Android shows its confirmation screen next, or installs straight away.
                Updater.install(this, version, silentOnly = false)
                false
            } catch (e: IOException) {
                true
            }
            runOnUiThread {
                showVersion()
                if (failed) versionStatus.text = getString(R.string.version_failed, installed)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // The notification's "Turn off" action can change this while we are in the background.
        enable.isChecked = Prefs.of(this).getBoolean(Prefs.ENABLED, false)
        if (enable.isEnabled) {
            ShakeService.sync(this)
            showBatteryState()
        }

        showVersion()
        preview.reset()
        graph.clear()
        sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    override fun onPause() {
        sensorManager.unregisterListener(this)
        super.onPause()
    }

    override fun onSensorChanged(event: SensorEvent) {
        val v = event.values
        val shake = preview.onSample(event.timestamp, v[0], v[1], v[2])
        graph.add(event.timestamp, preview.lastMagnitude, shake)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun showThreshold(threshold: Float) {
        preview.threshold = threshold
        graph.threshold = threshold
    }

    private fun showCooldown(millis: Long) {
        preview.cooldownNanos = millis * 1_000_000
        graph.cooldownNanos = millis * 1_000_000
        cooldownLabel.text = getString(R.string.cooldown, millis / 1000f)
    }

    private fun showBatteryState() {
        val exempt = getSystemService(PowerManager::class.java)
            .isIgnoringBatteryOptimizations(packageName)
        batteryStatus.setText(if (exempt) R.string.battery_ok else R.string.battery_needed)
        batteryButton.visibility = if (exempt) View.GONE else View.VISIBLE
    }

    // Sideloaded personal utility: the direct exemption prompt is the point, not a Play concern.
    @SuppressLint("BatteryLife")
    private fun askForBatteryExemption() {
        startActivity(
            Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:$packageName"),
            ),
        )
    }
}
