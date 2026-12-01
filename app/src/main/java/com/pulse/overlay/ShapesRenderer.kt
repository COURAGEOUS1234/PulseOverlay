package com.pulse.overlay

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

class ShapeSettings {
    var density = 1f          // 0.5 sparse … 2 packed
    var sizeDp = 40f          // typical shape size
    var strokeDp = 6f         // line thickness
    var area = 0.5f           // share of the screen height the pattern covers (from the bottom)
    var height = 1f           // how high the sound wave reaches into the pattern
    var fade = 1f             // how fast shapes undraw as the wave recedes (higher = snappier)
    var drawSpeed = 1f        // how fast shapes trace on as the wave reaches them
    var pulse = 0.4f          // throb on kicks
    var seed = 21             // pattern layout (change for a new arrangement)
}

/**
 * Shapes: a fixed doodle pattern (rings, targets, spirals, squiggles, zigzags, crowns, asterisks,
 * dashes, arcs, dot clusters) laid out across the bottom of the screen, invisible by default.
 * Where the sound wave at a shape's x position rises past it, the shape traces itself on stroke by
 * stroke; as the wave recedes it retracts ("undraws") along the same line. Dot clusters pop in dot
 * by dot. Colours follow the accent gradient by x.
 */
class ShapesRenderer(private val density: Float) {
    var set = ShapeSettings()

    private class Shape(val path: Path?, val dots: FloatArray?, val x: Float, val y: Float, val rot: Float, val r: Float) {
        var a = 0f                                   // drawn fraction 0 … 1
        val len: Float = path?.let { p ->
            val m = PathMeasure(p, false); var t = 0f
            do { t += m.length } while (m.nextContour()); t
        } ?: 1f
    }
    private val seg = Path()
    private val pm = PathMeasure()

    private var shapes = emptyList<Shape>()
    private var layoutKey = ""
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun draw(
        canvas: Canvas, w: Int, h: Int, dt: Float, shown: FloatArray, beat: Float,
        colorAt: (Float) -> Int, mono: Boolean,
    ) {
        if (w == 0 || h == 0 || shown.size < 2) return
        layout(w, h)
        val wf = w.toFloat(); val hf = h.toFloat()
        val region = hf * set.area
        val stroke = set.strokeDp * density
        val release = 1f - exp(-dt * 18f * set.fade)   // undraw as the band recedes
        val attack = 1f - exp(-dt * 22f * set.drawSpeed)
        paint.strokeWidth = stroke
        val scaleBeat = 1f + set.pulse * 0.12f * beat

        for (s in shapes) {
            // Band level under this shape → height of the sound wave there.
            val pos = (s.x / wf).coerceIn(0f, 1f) * (shown.size - 1)
            val i = pos.toInt().coerceAtMost(shown.size - 2)
            val e = shown[i] + (shown[i + 1] - shown[i]) * (pos - i)
            val waveTop = hf - e * region * set.height
            // Revealed once the wave passes the shape's centre; soft edge of about one shape size.
            val target = ((s.y - waveTop) / s.r + 0.5f).coerceIn(0f, 1f)
            s.a += (target - s.a) * (if (target > s.a) attack else release)
            if (s.a < 0.02f) continue
            val c = if (mono) Color.WHITE else colorAt(s.x / wf)
            canvas.save()
            canvas.translate(s.x, s.y)
            canvas.rotate(s.rot)
            canvas.scale(scaleBeat, scaleBeat)
            val drawn = s.a * s.a * (3f - 2f * s.a)          // eased draw / undraw progress
            if (s.dots != null) {
                dotPaint.color = c
                val nDots = s.dots.size / 3
                val shownDots = drawn * nDots
                for (d in 0 until nDots) {
                    val part = (shownDots - d).coerceIn(0f, 1f) // each dot grows in turn
                    if (part <= 0f) break
                    canvas.drawCircle(s.dots[3 * d], s.dots[3 * d + 1], s.dots[3 * d + 2] * stroke * part, dotPaint)
                }
            } else if (s.path != null) {
                paint.color = c
                seg.reset()
                pm.setPath(s.path, false)
                var remaining = s.len * drawn                  // trace along every contour in order
                do {
                    val l = pm.length
                    val take = kotlin.math.min(l, remaining)
                    if (take > 0f) pm.getSegment(0f, take, seg, true)
                    remaining -= take
                } while (remaining > 0f && pm.nextContour())
                canvas.drawPath(seg, paint)
            }
            canvas.restore()
        }
    }

    /** Lays the pattern out once per screen size / density / size / area / seed (jittered grid). */
    private fun layout(w: Int, h: Int) {
        val key = "$w×$h ${set.density} ${set.sizeDp} ${set.area} ${set.seed}"
        if (key == layoutKey) return
        layoutKey = key
        val rnd = Random(set.seed)
        val size = set.sizeDp * density
        val cell = size * 1.05f / set.density.coerceIn(0.4f, 3f) // tightly packed, like a doodle wallpaper
        val top = h * (1f - set.area)
        val list = ArrayList<Shape>()
        var y = h - cell * 0.5f
        while (y > top) {
            var x = cell * 0.5f
            while (x < w) {
                val jx = x + (rnd.nextFloat() - 0.5f) * cell * 0.5f
                val jy = y + (rnd.nextFloat() - 0.5f) * cell * 0.5f
                val r = size * (0.55f + 0.5f * rnd.nextFloat()) / 2f
                list += make(rnd, jx, jy, r)
                x += cell
            }
            y -= cell
        }
        shapes = list
    }

    private fun make(rnd: Random, x: Float, y: Float, r: Float): Shape {
        val p = Path()
        var dots: FloatArray? = null
        when (rnd.nextInt(10)) {
            0 -> p.addCircle(0f, 0f, r, Path.Direction.CW)
            1 -> { p.addCircle(0f, 0f, r, Path.Direction.CW); p.addCircle(0f, 0f, r * 0.4f, Path.Direction.CW) }
            2 -> for (i in 0..100) { val a = i / 100f * 4f * PI.toFloat(); val rr = r * i / 100f
                    val px = cos(a) * rr; val py = sin(a) * rr; if (i == 0) p.moveTo(px, py) else p.lineTo(px, py) }
            3 -> for (i in 0..50) { val px = -r * 1.3f + 2.6f * r * i / 50f; val py = sin(i / 50f * 3f * PI.toFloat()) * r * 0.45f
                    if (i == 0) p.moveTo(px, py) else p.lineTo(px, py) }
            4 -> { p.moveTo(-r * 1.2f, r * 0.3f); for (i in 1..6) p.lineTo(-r * 1.2f + i * r * 0.4f, if (i % 2 == 1) -r * 0.35f else r * 0.3f) }
            5 -> { p.moveTo(-r, r * 0.5f); p.lineTo(-r, -r * 0.4f); p.lineTo(-r * 0.5f, r * 0.05f); p.lineTo(0f, -r * 0.6f)
                    p.lineTo(r * 0.5f, r * 0.05f); p.lineTo(r, -r * 0.4f); p.lineTo(r, r * 0.5f); p.close() }
            6 -> for (i in 0 until 3) { val a = i * PI.toFloat() / 3f; p.moveTo(-cos(a) * r, -sin(a) * r); p.lineTo(cos(a) * r, sin(a) * r) }
            7 -> for (i in 0 until 3) { val py = (i - 1) * r * 0.55f; p.moveTo(-r * 0.7f, py); p.lineTo(r * 0.7f, py) }
            8 -> p.addArc(-r, -r, r, r, 200f, 220f)
            else -> dots = FloatArray(3 * 7).also { a -> for (i in 0 until 7) {
                a[3 * i] = (rnd.nextFloat() - 0.5f) * 2f * r; a[3 * i + 1] = (rnd.nextFloat() - 0.5f) * 2f * r
                a[3 * i + 2] = 0.35f + 0.4f * rnd.nextFloat() } }   // radius as a share of the stroke width
        }
        return Shape(if (dots == null) p else null, dots, x, y, rnd.nextFloat() * 360f, max(r, 1f))
    }
}
