package com.pulse.overlay

import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.Shader
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

class StreakSettings {
    var count = 60            // strands
    var thicknessDp = 0.8f    // 0.3 … 12 dp
    var separation = 1.6f     // 0 = strands rise together … 4 = far apart
    var sepCurve = 1f         // 0.3 … 3: how separation spreads across the bundle (gradient)
    var peakFrac = 0.35f      // highest a strand can reach, as a share of screen height
    var amplitude = 1f        // height response to the sound
    var response = 0.35f      // how fast strands fall back after a peak (rises are always immediate)
    var flow = 1f             // weave + running-light speed
    var threshold = 0.45f     // share of the strand's height where it starts to glow
    var baseLines = 0.18f     // glow of quiet parts (0 = invisible when quiet)
    var highlights = 1f       // running light brightness
    var lift = 0.15f          // baseline height above the bottom (room for the reflection)
    var reflection = 0.5f     // mirrored glow on the "floor"
    var skew = 0.5f           // depth: back strands shift sideways, like a 3D ribbon
    // v3.2
    var endTaper = 0.12f      // share of the width at each end that eases down to zero
    var autoLevel = 0.7f      // 0 = raw loudness … 1 = every song's peaks reach full height
    var kick = 0.4f           // whole ribbon jumps on kicks
    var weave = 0.3f          // idle sideways wobble of strand heights (0 = strictly follows the music)
    var peakGlow = 0.8f       // soft halo where strands peak
    var lightLength = 0.12f   // running light length, share of the strand
    var lightShare = 0.35f    // share of strands carrying a running light
}

/**
 * Streaks: a ribbon of thin continuous strands on one shared baseline. In silence they lie on one
 * line; with sound each strand rises with its own height response (separation + curve). Both ends of
 * every strand are pinned to the baseline. Heights rise instantly with the music and fall back at the
 * Responsiveness rate; an auto-level keeps each song's peaks reaching the peak height. Brightness is
 * taken from each strand's own height, so the tallest point is the brightest, and a soft halo sits on
 * the peaks. Running lights are drawn on top additively: a bright head with a fading tail.
 */
class StreaksRenderer(private val density: Float) {
    var set = StreakSettings()
    private var env = FloatArray(0)
    private var norm = 0.25f                 // running peak of the spectrum, for auto-level
    private var kickEnv = 0f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        blendMode = BlendMode.PLUS
    }
    private val lightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        blendMode = BlendMode.PLUS
    }
    private val path = Path()
    private val seg = Path()
    private val pm = PathMeasure()
    private val pt = FloatArray(2)
    private var time = 0f
    private var hn = FloatArray(0)           // per-segment height of the current strand, 0…1 of peak
    private val stops = IntArray(STOPS)
    private val glowStops = IntArray(STOPS)
    private val pos = FloatArray(STOPS) { it / (STOPS - 1f) }

    fun draw(
        canvas: Canvas, w: Int, h: Int, dt: Float, shown: FloatArray, level: Float, beat: Float,
        sizeFraction: Float, colorAt: (Float) -> Int, mono: Boolean,
    ) {
        if (w == 0 || shown.size < 2) return
        val wf = w.toFloat(); val hf = h.toFloat()
        val s = set
        val count = s.count.coerceIn(3, 120)
        val segs = SEGMENTS
        time += dt * s.flow * (0.4f + level * 1.2f)

        // Envelope per segment: instant attack (peaks land on the beat), release set by Responsiveness.
        if (env.size != segs + 1) { env = FloatArray(segs + 1); hn = FloatArray(segs + 1) }
        // 0 → ~0.6 s fall, 0.35 → ~0.25 s, 1 → ~50 ms.
        val rel = 1f - exp(-dt * (1.5f + 20f * s.response * s.response))
        var frameMax = 0f
        for (j in 0..segs) {
            val p = j * (shown.size - 1f) / segs
            val a = p.toInt().coerceAtMost(shown.size - 2)
            val e = shown[a] + (shown[a + 1] - shown[a]) * (p - a)
            env[j] = if (e > env[j]) e else env[j] + (e - env[j]) * rel
            if (env[j] > frameMax) frameMax = env[j]
        }
        // Auto-level: follow the loudest band up quickly, let go over ~4 s.
        norm = if (frameMax > norm) norm + (frameMax - norm) * min(1f, dt * 12f)
               else norm + (frameMax - norm) * min(1f, dt * 0.25f)
        norm = max(norm, 0.08f)
        val gain = 1f + s.autoLevel * (1f / norm - 1f)
        kickEnv = max(beat, kickEnv - dt * 4f)

        val baseline = hf - 6f * density - hf * s.lift
        val peak = hf * s.peakFrac
        val amp = peak * (0.6f + sizeFraction * 2f) * s.amplitude * (1f + s.kick * 0.5f * kickEnv)
        val sep = (s.separation / 4f).coerceIn(0f, 1f) * 0.92f
        val thick = max(0.3f * density, s.thicknessDp * density)
        paint.strokeWidth = thick
        val maxShift = s.skew * 0.06f * wf
        val span = wf - maxShift
        val taper = s.endTaper.coerceIn(0.01f, 0.5f)

        for (pass in 0 until (if (s.reflection > 0f) 2 else 1)) {
            val mirror = pass == 1
            if (mirror) {
                canvas.save()
                canvas.scale(1f, -0.45f, 0f, baseline)        // squashed reflection below the baseline
            }
            for (i in count - 1 downTo 0) {                    // back to front
                val depth = i / (count - 1f)                    // 0 = front strand … 1 = back
                val gainBase = 1f - sep * (1f - depth).pow(s.sepCurve)
                val shift = depth * maxShift
                val ph = i * 2.399f
                val fr = 6f + 9f * ((i * 0.61803f) % 1f)
                path.reset()
                var strandMax = 0f
                for (j in 0..segs) {
                    val u = j / segs.toFloat()
                    val x = shift + span * u
                    val win = smooth(u / taper) * smooth((1f - u) / taper)   // both ends pinned to zero
                    val wob = 1f + s.weave * 0.15f * sin(u * fr + time * 0.8f + ph)
                    val raw = env[j] * gain * gainBase * wob
                    val hgt = peak * softCap(raw * amp / peak) * win
                    hn[j] = hgt / peak
                    if (hn[j] > strandMax) strandMax = hn[j]
                    val y = baseline - hgt
                    if (j == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                // Brightness from this strand's own height: the tallest point is the brightest.
                val strandC = if (mono) Color.WHITE else colorAt(0.1f + 0.8f * depth)
                val cr = Color.red(strandC); val cg = Color.green(strandC); val cb = Color.blue(strandC)
                val front = 0.55f + 0.45f * (1f - depth)
                val refl = if (mirror) s.reflection * 0.35f else 1f
                var anyLoud = false
                for (k in 0 until STOPS) {
                    val v = hn[(pos[k] * segs).toInt().coerceIn(0, segs)]
                    val loud = ((v - s.threshold) / (1f - s.threshold).coerceAtLeast(0.05f)).coerceIn(0f, 1f)
                    if (loud > 0.05f) anyLoud = true
                    val lit = (s.baseLines + (1f - s.baseLines) * loud).coerceIn(0f, 1f) * front
                    stops[k] = Color.argb((lit * 255 * refl).toInt().coerceIn(0, 255), cr, cg, cb)
                    glowStops[k] = Color.argb((loud * loud * 255 * refl).toInt().coerceIn(0, 255), cr, cg, cb)
                }
                paint.shader = LinearGradient(shift, 0f, shift + span, 0f, stops, pos, Shader.TileMode.CLAMP)
                canvas.drawPath(path, paint)

                // Peak halo: wide soft stroke, only where the strand is loud. Front half of the bundle only.
                if (s.peakGlow > 0f && anyLoud && depth <= 0.6f) {
                    glowPaint.shader = LinearGradient(shift, 0f, shift + span, 0f, glowStops, pos, Shader.TileMode.CLAMP)
                    glowPaint.alpha = (s.peakGlow * 0.18f * 255).toInt().coerceIn(0, 255)
                    glowPaint.strokeWidth = thick * 4f + 5f * density
                    canvas.drawPath(path, glowPaint)
                    glowPaint.alpha = (s.peakGlow * 0.35f * 255).toInt().coerceIn(0, 255)
                    glowPaint.strokeWidth = thick * 2f + 1.5f * density
                    canvas.drawPath(path, glowPaint)
                }

                // Running light: a bright head with a fading tail, on a share of strands.
                val carries = ((i * 0.7548777f) % 1f) < s.lightShare
                if (!mirror && s.highlights > 0f && carries) {
                    pm.setPath(path, false)
                    val len = pm.length
                    if (len > 1f) {
                        val speed = 0.18f + 0.12f * ((i * 0.381966f) % 1f)
                        val headU = ((time * speed + i * 0.137f) % 1.25f) - 0.1f
                        val tail = s.lightLength.coerceIn(0.02f, 0.5f) * len
                        val dHead = headU * len
                        val d0 = max(0f, dHead - tail); val d1 = min(len, dHead)
                        if (d1 - d0 > 1f) {
                            pm.getPosTan(d0, pt, null); val x0 = pt[0]
                            pm.getPosTan(d1, pt, null); val x1 = pt[0]
                            seg.reset(); pm.getSegment(d0, d1, seg, true)
                            val bright = (s.highlights * (0.55f + 0.45f * min(1f, level * 2f + strandMax))).coerceIn(0f, 2f)
                            val hc = lighten(strandC, 0.5f)
                            val head = Color.argb((min(1f, bright) * 255).toInt(), Color.red(hc), Color.green(hc), Color.blue(hc))
                            val clear = Color.argb(0, Color.red(hc), Color.green(hc), Color.blue(hc))
                            lightPaint.shader = LinearGradient(x0, 0f, x1, 0f, clear, head, Shader.TileMode.CLAMP)
                            lightPaint.alpha = (min(1f, bright) * 0.45f * 255).toInt()
                            lightPaint.strokeWidth = thick * 3f + 3f * density
                            canvas.drawPath(seg, lightPaint)
                            lightPaint.alpha = 255
                            lightPaint.strokeWidth = thick * 1.6f + 0.8f * density
                            canvas.drawPath(seg, lightPaint)
                        }
                    }
                }
            }
            if (mirror) canvas.restore()
        }
        paint.shader = null; glowPaint.shader = null; lightPaint.shader = null
    }

    /** Linear up to 70 % of the peak, then eases into it: peaks keep their shape instead of flattening. */
    private fun softCap(x: Float): Float =
        if (x <= KNEE) x else KNEE + (1f - KNEE) * (1f - exp(-(x - KNEE) / (1f - KNEE)))

    private fun smooth(t: Float): Float { val c = t.coerceIn(0f, 1f); return c * c * (3f - 2f * c) }

    private fun lighten(c: Int, t: Float) = Color.rgb(
        (Color.red(c) + (255 - Color.red(c)) * t).toInt(),
        (Color.green(c) + (255 - Color.green(c)) * t).toInt(),
        (Color.blue(c) + (255 - Color.blue(c)) * t).toInt(),
    )

    companion object {
        private const val SEGMENTS = 160
        private const val STOPS = 32
        private const val KNEE = 0.7f
    }
}
