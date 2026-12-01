package com.pulse.overlay

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

class StreakSettings {
    var count = 28            // number of streak lines
    var thicknessDp = 2f      // 0.3 … 12 dp
    var spacing = 1f          // height variation between strands (0 = all rise together … 2.5 = very different)
    var amplitude = 1f        // how far lines bend with the music
    var response = 0.7f       // 0 smooth … 1 snappy (brightness follow speed)
    var flow = 1f             // drift / highlight run speed
    var threshold = 0.25f     // energy where a streak starts to light up
    var baseLines = 0.35f     // visibility of the dark, unlit lines (0 = hidden)
    var highlights = 1f       // running light pulses along the lines
}

/**
 * Streaks: strands superimposed on one shared baseline along the bottom. In silence they merge into
 * a single line; with sound each strand rises with its own height response (a fixed per-strand
 * gain that also varies gently along the screen), so loud bands fan the bundle apart. Strands stay
 * a dark grey where quiet and light up in the accent gradient where loud, brightest at the
 * loudest bands. Light pulses run along them at a speed that follows the music.
 */
class StreaksRenderer(private val density: Float) {
    var set = StreakSettings()
    private var glow = FloatArray(0)      // per-column eased brightness
    private var lines = Array(BUCKETS) { FloatArray(0) }
    private val n = IntArray(BUCKETS)
    private var base = FloatArray(0)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private var time = 0f

    fun draw(
        canvas: Canvas, w: Int, h: Int, dt: Float, shown: FloatArray, level: Float, beat: Float,
        sizeFraction: Float, colorAt: (Float) -> Int, mono: Boolean,
    ) {
        if (w == 0 || shown.size < 2) return
        val wf = w.toFloat()
        val hf = h.toFloat()
        val count = set.count.coerceIn(3, 80)
        val segs = SEGMENTS
        time += dt * set.flow * (0.3f + level * 1.5f)

        if (glow.size != segs + 1) glow = FloatArray(segs + 1)
        val k = 1f - exp(-dt * (2f + 28f * set.response))
        for (j in 0..segs) {
            val pos = j * (shown.size - 1f) / segs
            val a = pos.toInt().coerceAtMost(shown.size - 2)
            val e = shown[a] + (shown[a + 1] - shown[a]) * (pos - a)
            glow[j] += (e - glow[j]) * k
        }

        val region = hf * sizeFraction
        val amp = region * set.amplitude
        val y0 = hf - 6f * density                          // shared baseline: one line in silence
        val needed = count * segs * 4
        if (lines[0].size < needed) { lines = Array(BUCKETS) { FloatArray(needed) }; base = FloatArray(needed) }
        n.fill(0)
        var bn = 0
        for (i in 0 until count) {
            val depth = i / (count - 1f)
            // Each strand's own height response: spread from ~25 % to 100 % of the wave, scaled by
            // the variation setting (0 → all strands identical).
            val gainBase = 1f - set.spacing.coerceIn(0f, 2.5f) / 2.5f * 0.75f * (1f - depth)
            val freq = 0.004f + 0.006f * ((i * 0.61803f) % 1f)
            val phase = i * 2.399f
            val pulsePos = ((time * 0.25f + i * 0.137f) % 1.3f) - 0.15f
            var px = 0f; var py = 0f
            for (j in 0..segs) {
                val x = wf * j / segs
                val e = glow[j]
                // per-strand gain drifts gently along x and over time, so strands cross and weave
                val g = gainBase * (0.8f + 0.2f * sin(x * freq + time * 0.8f + phase))
                val y = y0 - e * amp * g                    // e = 0 → exactly on the baseline
                if (j > 0) {
                    base[bn] = px; base[bn + 1] = py; base[bn + 2] = x; base[bn + 3] = y; bn += 4
                    val u = j / segs.toFloat()
                    val pulse = set.highlights * exp(-((u - pulsePos) / 0.06f).pow(2)) * (0.3f + level)
                    // Brightness follows loudness: brightest on the loudest bands.
                    val loud = ((e - set.threshold) / (1f - set.threshold)).coerceIn(0f, 1f)
                    val lit = loud * loud * 0.85f + loud * 0.15f + pulse * loud.coerceAtLeast(0.2f) + beat * 0.12f * loud
                    if (lit > 0.04f) {
                        val b = (lit.coerceAtMost(0.999f) * BUCKETS).toInt().coerceIn(0, BUCKETS - 1)
                        val arr = lines[b]; val c = n[b]
                        arr[c] = px; arr[c + 1] = py; arr[c + 2] = x; arr[c + 3] = y
                        n[b] = c + 4
                    }
                }
                px = x; py = y
            }
        }

        val thick = max(0.3f * density, set.thicknessDp * density)
        paint.strokeWidth = thick
        if (set.baseLines > 0f) {
            paint.shader = null
            paint.color = Color.argb((255 * set.baseLines).toInt(), 70, 72, 80)
            canvas.drawLines(base, 0, bn, paint)
        }
        val stops = IntArray(7) { if (mono) Color.WHITE else colorAt(it / 6f) }
        paint.shader = LinearGradient(0f, 0f, wf, 0f, stops, null, Shader.TileMode.CLAMP)
        for (b in 0 until BUCKETS) {
            if (n[b] == 0) continue
            paint.alpha = (60 + 195 * ((b + 1f) / BUCKETS)).toInt()
            paint.strokeWidth = thick * (0.85f + 0.3f * b / BUCKETS)
            canvas.drawLines(lines[b], 0, n[b], paint)
        }
        paint.shader = null
    }

    companion object {
        private const val SEGMENTS = 140
        private const val BUCKETS = 6
    }
}
