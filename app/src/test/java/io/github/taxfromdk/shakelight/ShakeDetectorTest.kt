package io.github.taxfromdk.shakelight

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Test

class ShakeDetectorTest {

    private val stepNanos = 20_000_000L // 50 Hz, like SENSOR_DELAY_GAME
    private var now = 0L

    /** Feeds [seconds] of samples and returns how many shakes were reported. */
    private fun ShakeDetector.feed(seconds: Double, x: (Double) -> Double): Int {
        var hits = 0
        val samples = (seconds * 1e9 / stepNanos).toInt()
        for (i in 0 until samples) {
            val t = i * stepNanos / 1e9
            if (onSample(now, x(t).toFloat(), 0f, 9.81f)) hits++
            now += stepNanos
        }
        return hits
    }

    private fun wave(amplitude: Double, hz: Double) = { t: Double ->
        amplitude * sin(2 * PI * hz * t)
    }

    @Test
    fun restingPhoneDoesNotTrigger() {
        assertEquals(0, ShakeDetector().feed(5.0) { 0.0 })
    }

    @Test
    fun doubleChopTriggersOnce() {
        val d = ShakeDetector()
        d.feed(1.0) { 0.0 }
        assertEquals(1, d.feed(0.6, wave(35.0, 5.0)))
    }

    @Test
    fun walkingDoesNotTrigger() {
        val d = ShakeDetector()
        d.feed(1.0) { 0.0 }
        assertEquals(0, d.feed(10.0, wave(8.0, 2.0)))
    }

    @Test
    fun singleBumpDoesNotTrigger() {
        val d = ShakeDetector()
        d.feed(1.0) { 0.0 }
        // One full cycle: a hard knock and its rebound.
        assertEquals(0, d.feed(0.2, wave(60.0, 5.0)))
        assertEquals(0, d.feed(2.0) { 0.0 })
    }

    @Test
    fun slowHardSwingsDoNotTrigger() {
        val d = ShakeDetector()
        d.feed(1.0) { 0.0 }
        // Strong but slow: swings are further apart than the allowed gap.
        assertEquals(0, d.feed(6.0, wave(30.0, 0.8)))
    }

    @Test
    fun continuousShakingIsRateLimited() {
        val d = ShakeDetector(cooldownNanos = 1_000_000_000L)
        d.feed(1.0) { 0.0 }
        // 3 s of shaking with a 1 s cool-off: at most three toggles.
        val hits = d.feed(3.0, wave(35.0, 5.0))
        assertEquals(true, hits in 2..3)
    }

    @Test
    fun coolOffPeriodIsAdjustable() {
        val none = ShakeDetector(cooldownNanos = 0L)
        none.feed(1.0) { 0.0 }
        val withoutCoolOff = none.feed(3.0, wave(35.0, 5.0))

        val full = ShakeDetector(cooldownNanos = 1_000_000_000L)
        full.feed(1.0) { 0.0 }
        val withCoolOff = full.feed(3.0, wave(35.0, 5.0))

        // Without a cool-off a sustained shake keeps re-triggering every few swings.
        assertEquals(true, withoutCoolOff >= 7)
        assertEquals(true, withCoolOff in 2..3)
    }

    @Test
    fun longShakeTogglesTwiceWithDefaultCoolOff() {
        // Known consequence of the short 200 ms default: eight swings are two shakes.
        val d = ShakeDetector()
        d.feed(1.0) { 0.0 }
        assertEquals(2, d.feed(0.8, wave(35.0, 5.0)))
    }

    @Test
    fun magnitudeTracksShakeStrength() {
        val d = ShakeDetector()
        d.feed(1.0) { 0.0 }
        assertEquals(0f, d.lastMagnitude, 0.01f)

        var peak = 0f
        val shake = wave(30.0, 5.0)
        for (i in 0 until 50) {
            d.onSample(now, shake(i * stepNanos / 1e9).toFloat(), 0f, 9.81f)
            now += stepNanos
            peak = maxOf(peak, d.lastMagnitude)
        }
        assertEquals(30f, peak, 4f)
    }

    @Test
    fun gentleShakeNeedsHigherSensitivity() {
        val gentle = wave(16.0, 5.0)
        val strict = ShakeDetector(ShakeDetector.MAX_THRESHOLD)
        strict.feed(1.0) { 0.0 }
        assertEquals(0, strict.feed(0.8, gentle))

        // A long cool-off so the 0.8 s shake counts once; this test is about the threshold.
        val lenient = ShakeDetector(ShakeDetector.MIN_THRESHOLD, 1_000_000_000L)
        lenient.feed(1.0) { 0.0 }
        assertEquals(1, lenient.feed(0.8, gentle))
    }
}
