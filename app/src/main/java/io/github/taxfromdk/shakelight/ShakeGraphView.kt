package io.github.taxfromdk.shakelight

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View

/**
 * Scrolling graph of the last three seconds of shake strength, with the trigger threshold
 * drawn as a dashed line and detected shakes marked, so the sensitivity can be set by feel.
 * The cool-off period after each shake is shown as a shaded band.
 */
class ShakeGraphView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    /** Trigger threshold in m/s², drawn as the dashed line. */
    var threshold = ShakeDetector.DEFAULT_THRESHOLD
        set(value) {
            field = value
            invalidate()
        }

    /** Cool-off period, drawn as a shaded band after each recognised shake. */
    var cooldownNanos = ShakeDetector.DEFAULT_COOLDOWN_NANOS
        set(value) {
            field = value
            invalidate()
        }

    private val times = LongArray(CAPACITY)
    private val values = FloatArray(CAPACITY)
    private val shakes = BooleanArray(CAPACITY)
    private var next = 0
    private var count = 0

    private val density = resources.displayMetrics.density
    private val path = Path()

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2 * density
        strokeJoin = Paint.Join.ROUND
    }
    private val thresholdPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        pathEffect = DashPathEffect(floatArrayOf(6 * density, 4 * density), 0f)
    }
    private val shakePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3 * density
    }
    private val cooldownPaint = Paint().apply { style = Paint.Style.FILL }
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density
    }

    init {
        linePaint.color = themeColor(android.R.attr.textColorPrimary, 0xFF000000.toInt())
        framePaint.color = themeColor(android.R.attr.textColorSecondary, 0xFF808080.toInt())
        framePaint.alpha = 96
        val accent = themeColor(android.R.attr.colorAccent, 0xFF2196F3.toInt())
        thresholdPaint.color = accent
        shakePaint.color = accent
        cooldownPaint.color = accent
        cooldownPaint.alpha = 48
    }

    // Looked up one at a time: a multi-attribute lookup needs the ids sorted, which is fragile.
    @SuppressLint("ResourceType")
    private fun themeColor(attr: Int, fallback: Int): Int {
        val values = context.obtainStyledAttributes(intArrayOf(attr))
        try {
            return values.getColor(0, fallback)
        } finally {
            values.recycle()
        }
    }

    /** Adds one sample. [shake] marks the moment a shake was recognised. */
    fun add(timestampNanos: Long, magnitude: Float, shake: Boolean) {
        times[next] = timestampNanos
        values[next] = magnitude
        shakes[next] = shake
        next = (next + 1) % CAPACITY
        if (count < CAPACITY) count++
        postInvalidateOnAnimation()
    }

    fun clear() {
        count = 0
        next = 0
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val inset = framePaint.strokeWidth / 2
        canvas.drawRect(inset, inset, w - inset, h - inset, framePaint)

        val thresholdY = yFor(threshold, h)
        canvas.drawLine(0f, thresholdY, w, thresholdY, thresholdPaint)
        if (count == 0) return

        val newest = times[(next - 1 + CAPACITY) % CAPACITY]
        path.rewind()
        var started = false
        for (i in 0 until count) {
            val index = (next - count + i + CAPACITY) % CAPACITY
            val age = newest - times[index]
            val x = w * (1f - age.toFloat() / WINDOW_NANOS)
            if (shakes[index] && age < WINDOW_NANOS + cooldownNanos) {
                val end = x + w * cooldownNanos.toFloat() / WINDOW_NANOS
                canvas.drawRect(maxOf(x, 0f), 0f, minOf(end, w), h, cooldownPaint)
            }
            if (age > WINDOW_NANOS) continue
            val y = yFor(values[index], h)
            if (started) path.lineTo(x, y) else path.moveTo(x, y)
            started = true
            if (shakes[index]) canvas.drawLine(x, 0f, x, h, shakePaint)
        }
        canvas.drawPath(path, linePaint)
    }

    private fun yFor(magnitude: Float, height: Float): Float {
        val pad = 2 * density
        val fraction = (magnitude / MAX_MAGNITUDE).coerceIn(0f, 1f)
        return height - pad - (height - 2 * pad) * fraction
    }

    companion object {
        const val WINDOW_NANOS = 3_000_000_000L

        /** Top of the graph in m/s²: a little above the least sensitive threshold. */
        private const val MAX_MAGNITUDE = ShakeDetector.MAX_THRESHOLD * 1.25f

        /** Room for the window plus the longest cool-off, with margin for fast sensors. */
        private const val CAPACITY = 1024
    }
}
