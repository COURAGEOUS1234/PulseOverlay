package com.pulse.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.View
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Drag-to-draw equaliser: 8–64 bands, −12…+12 dB. Sweep a finger across to sculpt the curve;
 * bands between touch points are filled in so fast swipes don't skip any.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class EqCurveView(context: Context, private val accent: Int, private val onChange: (FloatArray) -> Unit) : View(context) {
    var bands = 16
        set(v) { field = v; invalidate() }
    val gains = FloatArray(64)
    var selected = 0
        set(v) { field = v; invalidate() }
    private val d = resources.displayMetrics.density
    private val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33FFFFFF; strokeWidth = d }
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val curve = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * d; color = accent }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF9A9BA6.toInt(); textSize = 10f * d; textAlign = Paint.Align.CENTER }
    private val path = Path()
    private var lastBand = -1

    private fun pad() = 14f * d
    private fun mid() = (height - 16f * d) / 2f
    private fun yFor(g: Float) = mid() - g / 12f * (mid() - pad())

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        for (g in floatArrayOf(-12f, -6f, 0f, 6f, 12f)) {
            grid.alpha = if (g == 0f) 120 else 50
            canvas.drawLine(0f, yFor(g), w, yFor(g), grid)
        }
        val slot = w / bands
        bar.strokeWidth = max(2f * d, slot * 0.45f)
        path.reset()
        for (i in 0 until bands) {
            val x = (i + 0.5f) * slot
            val y = yFor(gains[i])
            bar.color = if (i == selected) Color.WHITE else accent
            bar.alpha = if (i == selected) 230 else 90
            canvas.drawLine(x, mid(), x, y, bar)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        canvas.drawPath(path, curve)
        // Frequency labels at a few band centres.
        val marks = 5
        for (m in 0 until marks) {
            val i = (m * (bands - 1)) / (marks - 1)
            val hz = 32f * (16000f / 32f).pow((i + 0.5f) / bands)
            val txt = if (hz >= 1000f) "%.1fk".format(hz / 1000f) else "%.0f".format(hz)
            canvas.drawText(txt, (i + 0.5f) * slot, height - 3f * d, label)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                val i = ((e.x / width) * bands).toInt().coerceIn(0, bands - 1)
                val g = ((mid() - e.y) / (mid() - pad()) * 12f).coerceIn(-12f, 12f)
                if (lastBand >= 0 && lastBand != i) {               // fill skipped bands
                    val a = min(lastBand, i); val b = max(lastBand, i)
                    val ga = gains[lastBand]
                    for (k in a..b) gains[k] = ga + (g - ga) * (k - lastBand).toFloat() / (i - lastBand)
                }
                gains[i] = g
                lastBand = i
                selected = i
                invalidate()
                onChange(gains)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> lastBand = -1
        }
        return true
    }
}
