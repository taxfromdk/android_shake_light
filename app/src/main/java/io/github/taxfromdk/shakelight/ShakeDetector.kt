package io.github.taxfromdk.shakelight

import kotlin.math.abs

/**
 * Detects a "double chop": several fast, hard back-and-forth accelerations along one axis.
 *
 * Gravity is removed with a low-pass filter. On each axis we then count how many times the
 * remaining acceleration swings past the threshold in alternating directions. Enough
 * alternations in quick succession on a single axis is a shake. Walking, driving and putting
 * the phone down produce single bumps or much weaker swings, so they do not qualify.
 *
 * Pure Kotlin with no Android dependencies so it can be unit tested.
 */
class ShakeDetector(
    /** Acceleration (m/s², gravity removed) a swing must exceed to count. */
    @Volatile var threshold: Float = DEFAULT_THRESHOLD,
    /** Time after a recognised shake during which further shakes are ignored. */
    @Volatile var cooldownNanos: Long = DEFAULT_COOLDOWN_NANOS,
) {
    private val gravity = FloatArray(3)
    private var haveGravity = false
    private var lastSampleNanos = 0L

    private val lastSign = IntArray(3)
    private val swings = IntArray(3)
    private val lastSwingNanos = LongArray(3)
    private var quietUntilNanos = Long.MIN_VALUE

    /**
     * Shake strength of the latest sample: the largest acceleration on any single axis with
     * gravity removed, in m/s². This is the value that is compared with [threshold].
     */
    var lastMagnitude = 0f
        private set

    /** Feed one accelerometer sample. Returns true when a shake has just completed. */
    fun onSample(timestampNanos: Long, x: Float, y: Float, z: Float): Boolean {
        val raw = floatArrayOf(x, y, z)

        if (!haveGravity) {
            raw.copyInto(gravity)
            haveGravity = true
            lastMagnitude = 0f
            lastSampleNanos = timestampNanos
            return false
        }

        val dt = ((timestampNanos - lastSampleNanos) / 1e9f).coerceIn(0f, 0.1f)
        lastSampleNanos = timestampNanos
        val alpha = GRAVITY_TIME_CONSTANT_S / (GRAVITY_TIME_CONSTANT_S + dt)

        val linearAll = FloatArray(3)
        for (axis in 0..2) {
            gravity[axis] = alpha * gravity[axis] + (1 - alpha) * raw[axis]
            linearAll[axis] = raw[axis] - gravity[axis]
        }
        lastMagnitude = linearAll.maxOf { abs(it) }

        var triggered = false
        for (axis in 0..2) {
            val linear = linearAll[axis]
            if (abs(linear) < threshold) continue

            val sign = if (linear > 0) 1 else -1
            val sinceLast = timestampNanos - lastSwingNanos[axis]
            // Timed from the start of one swing to the start of the next, so that slow,
            // forceful movements (long swings close together) are not mistaken for a shake.
            if (swings[axis] == 0 || sinceLast > MAX_SWING_INTERVAL_NANOS) {
                swings[axis] = 1
            } else if (sign != lastSign[axis]) {
                swings[axis]++
            } else {
                continue
            }
            lastSign[axis] = sign
            lastSwingNanos[axis] = timestampNanos

            if (swings[axis] >= REQUIRED_SWINGS) triggered = true
        }

        if (triggered) {
            swings.fill(0)
            if (timestampNanos < quietUntilNanos) return false
            quietUntilNanos = timestampNanos + cooldownNanos
            return true
        }
        return false
    }

    fun reset() {
        haveGravity = false
        swings.fill(0)
        quietUntilNanos = Long.MIN_VALUE
    }

    companion object {
        const val DEFAULT_THRESHOLD = 20f
        const val MIN_THRESHOLD = 11f
        const val MAX_THRESHOLD = 38f

        /** Alternating swings needed on one axis. Two chops give four or more. */
        const val REQUIRED_SWINGS = 4
        /** Longest allowed time between the starts of consecutive swings (about 2 Hz). */
        const val MAX_SWING_INTERVAL_NANOS = 250_000_000L
        const val DEFAULT_COOLDOWN_NANOS = 200_000_000L
        private const val GRAVITY_TIME_CONSTANT_S = 0.5f
    }
}
