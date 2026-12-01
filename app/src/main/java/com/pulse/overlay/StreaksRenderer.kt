package com.pulse.overlay

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

class StreakSettings {
    var count = 60            // strands
    var thicknessDp = 0.8f    // 0.3 … 12 dp
    var separation = 1.6f     // 0 = strands rise together … 4 = far apart
    var sepCurve = 1f         // 0.3 … 3: how separation spreads across the bundle (gradient)
    var peakFrac = 0.35f      // highest a strand can reach, as a share of screen height
    var amplitude = 1f        // height response to the sound
    var response = 0.7f       // brightness/height follow speed
    var flow = 1f             // weave + running-light speed
    var threshold = 0.2f      // loudness where strands start to glow
    var baseLines = 0.18f     // glow of quiet parts (0 = invisible when quiet)
    var highlights = 1f       // running light pulses
    var lift = 0.15f          // baseline height above the bottom (room for the reflection)
    var reflection = 0.5f     // mirrored glow on the "floor"
    var skew = 0.5f           // depth: back strands shift sideways, like a 3D ribbon
}

/**
 * Streaks: a ribbon of thin continuous strands on one shared baseline. In silence they lie on
 * one line; with sound each strand rises with its own height response (separation + curve), soft-
 * capped at the peak height, back strands shifted sideways for depth. Each strand is a single path
 * whose brightness varies smoothly along it (brightest at the loudest bands), coloured across the
 * bundle from the accent palette, with a soft mirrored reflection on the floor below.
 */
class StreaksRenderer(private val density: Float) {
    var set = StreakSettings()
    private var glow = FloatArray(0)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private var time = 0f
    private val stops = IntArray(STOPS)
    private val pos = FloatArray(STOPS) { it / (STOPS - 1f) }

    fun draw(
        canvas: Canvas, w: Int, h: Int, dt: Float, shown: FloatArray, level: Float, beat: Float,
        sizeFraction: Float, colorAt: (Float) -> Int, mono: Boolean,
    ) {
        if (w == 0 || shown.size < 2) return
        val wf = w.toFloat(); val hf = h.toFloat()
        val count = set.count.coerceIn(3, 120)
        val segs = SEGMENTS
        time += dt * set.flow * (0.3f + level * 1.5f)

        if (glow.size != segs + 1) glow = FloatArray(segs + 1)
        val k = 1f - exp(-dt * (2f + 28f * set.response))
        for (j in 0..segs) {
            val p = j * (shown.size - 1f) / segs
            val a = p.toInt().coerceAtMost(shown.size - 2)
            val e = shown[a] + (shown[a + 1] - shown[a]) * (p - a)
            glow[j] += (e - glow[j]) * k
        }

        val baseline = hf - 6f * density - hf * set.lift
        val peak = hf * set.peakFrac
        val amp = hf * sizeFraction * 1.4f * set.amplitude
        val sep = (set.separation / 4f).coerceIn(0f, 1f) * 0.92f
        paint.strokeWidth = max(0.3f * density, set.thicknessDp * density)

        for (pass in 0 until (if (set.reflection > 0f) 2 else 1)) {
            val mirror = pass == 1
            if (mirror) {
                canvas.save()
                canvas.scale(1f, -0.45f, 0f, baseline)       // squashed reflection below the baseline
            }
            for (i in count - 1 downTo 0) {                   // back to front
                val depth = i / (count - 1f)                   // 0 = front strand … 1 = back
                // Separation gradient: front strands rise least, back strands most; curve shapes the spread.
                val gainBase = 1f - sep * (1f - depth).pow(set.sepCurve)
                val shift = depth * set.skew * 0.06f * wf
                val ph = i * 2.399f
                val fr = 0.004f + 0.005f * ((i * 0.61803f) % 1f)
                val pulsePos = ((time * 0.25f + i * 0.137f) % 1.3f) - 0.15f
                path.reset()
                for (j in 0..segs) {
                    val x = wf * j / segs + shift
                    val e = glow[j]
                    val g = gainBase * (0.85f + 0.15f * sin(x * fr + time * 0.8f + ph))
                    val raw = e * amp * g
                    val hgt = peak * (1f - exp(-raw / max(1f, peak)))   // soft cap at the peak height
                    val y = baseline - hgt
                    if (j == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                // Brightness along the strand: loudest bands brightest, quiet parts at the base glow.
                val strandC = if (mono) Color.WHITE else colorAt(0.1f + 0.8f * depth)
                for (s in 0 until STOPS) {
                    val u = s / (STOPS - 1f)
                    val e = glow[(u * segs).toInt().coerceIn(0, segs)]
                    val loud = ((e - set.threshold) / (1f - set.threshold)).coerceIn(0f, 1f)
                    val pulse = set.highlights * exp(-((u - pulsePos) / 0.06f).pow(2)) * (0.3f + level) * max(loud, 0.15f)
                    val lit = (set.baseLines + (1f - set.baseLines) * (loud * loud * 0.85f + loud * 0.15f) + pulse + beat * 0.1f * loud)
                        .coerceIn(0f, 1f) * (0.55f + 0.45f * (1f - depth))     // front strands a little brighter
                    val a = (lit * 255 * (if (mirror) set.reflection * 0.35f else 1f)).toInt().coerceIn(0, 255)
                    stops[s] = Color.argb(a, Color.red(strandC), Color.green(strandC), Color.blue(strandC))
                }
                paint.shader = LinearGradient(shift, 0f, wf + shift, 0f, stops, pos, Shader.TileMode.CLAMP)
                canvas.drawPath(path, paint)
            }
            if (mirror) canvas.restore()
        }
        paint.shader = null
    }

    companion object {
        private const val SEGMENTS = 160
        private const val STOPS = 32
    }
}
