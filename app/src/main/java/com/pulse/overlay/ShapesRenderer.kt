package com.pulse.overlay

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

class ShapeSettings {
    var perHit = 2            // shapes spawned per trigger
    var sizeDp = 46f          // typical shape size
    var strokeDp = 7f         // line thickness
    var lifetime = 1.6f       // seconds on screen
    var drawSpeed = 1f        // how fast a shape draws itself on
    var area = 0.45f          // share of the screen height used (from the bottom)
    var pulse = 0.6f          // how much shapes throb on kicks
    var trigger = EdgeTrigger.ALL
    var maxShapes = 40
}

/**
 * Shapes: minimalist doodle forms (rings, spirals, squiggles, zigzags, crowns, asterisks, dashes,
 * arcs, dot clusters) that draw themselves on in sync with drum hits, hold, throb on kicks and
 * fade. Thick round strokes in the accent palette.
 */
class ShapesRenderer(private val density: Float) {
    var set = ShapeSettings()

    private class Shape(
        val path: Path, val len: Float, val x: Float, val y: Float, val rot: Float,
        val color: Int, val stroke: Float, val life: Float, val dots: FloatArray?,
    ) { var t = 0f }

    private val shapes = ArrayList<Shape>()
    private val rnd = Random(21)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val seg = Path()
    private val pm = PathMeasure()
    private var last = 0f

    fun draw(
        canvas: Canvas, w: Int, h: Int, dt: Float, beat: Float, snare: Float, hat: Float,
        colorAt: (Float) -> Int, mono: Boolean,
    ) {
        if (w == 0) return
        val hit = when (set.trigger) {
            EdgeTrigger.KICK -> beat
            EdgeTrigger.SNARE -> snare
            EdgeTrigger.HATS -> hat
            EdgeTrigger.ALL, EdgeTrigger.LEVEL -> max(beat, max(snare, hat))
        }
        if (hit > 0.9f && last <= 0.9f) repeat(set.perHit) { spawn(w, h, colorAt, mono) }
        last = hit

        val it = shapes.iterator()
        while (it.hasNext()) {
            val s = it.next()
            s.t += dt
            if (s.t >= s.life) { it.remove(); continue }
            val drawT = (s.t * 2.2f * set.drawSpeed).coerceAtMost(1f)          // draw-on
            val fadeT = ((s.t - s.life * 0.7f) / (s.life * 0.3f)).coerceIn(0f, 1f) // fade-out
            val ease = 1f - (1f - drawT) * (1f - drawT)
            val scale = 1f + set.pulse * 0.12f * beat
            canvas.save()
            canvas.translate(s.x, s.y)
            canvas.rotate(s.rot)
            canvas.scale(scale, scale)
            val alpha = (255 * (1f - fadeT)).toInt()
            if (s.dots != null) {
                dotPaint.color = s.color; dotPaint.alpha = alpha
                val shownDots = (s.dots.size / 3 * ease).toInt()
                for (d in 0 until shownDots) canvas.drawCircle(s.dots[3 * d], s.dots[3 * d + 1], s.dots[3 * d + 2], dotPaint)
            } else {
                paint.color = s.color; paint.alpha = alpha; paint.strokeWidth = s.stroke
                seg.reset()
                pm.setPath(s.path, false)
                // Draw-on across all contours of the path.
                var remaining = s.len * ease
                do {
                    val l = pm.length
                    val take = min(l, remaining)
                    if (take > 0f) pm.getSegment(0f, take, seg, true)
                    remaining -= take
                } while (remaining > 0f && pm.nextContour())
                canvas.drawPath(seg, paint)
            }
            canvas.restore()
        }
    }

    private fun spawn(w: Int, h: Int, colorAt: (Float) -> Int, mono: Boolean) {
        if (shapes.size >= set.maxShapes) shapes.removeAt(0)
        val size = set.sizeDp * density * (0.6f + 0.8f * rnd.nextFloat())
        val top = h * (1f - set.area)
        // Try a few spots and keep the one furthest from existing shapes.
        var bx = 0f; var by = 0f; var best = -1f
        repeat(6) {
            val x = size + rnd.nextFloat() * (w - 2 * size)
            val y = top + size + rnd.nextFloat() * max(1f, (h - top - 2 * size))
            val d = shapes.minOfOrNull { (it.x - x) * (it.x - x) + (it.y - y) * (it.y - y) } ?: Float.MAX_VALUE
            if (d > best) { best = d; bx = x; by = y }
        }
        val type = rnd.nextInt(10)
        val p = Path()
        var dots: FloatArray? = null
        val r = size / 2f
        when (type) {
            0 -> p.addCircle(0f, 0f, r, Path.Direction.CW)                                        // ring
            1 -> { p.addCircle(0f, 0f, r, Path.Direction.CW); p.addCircle(0f, 0f, r * 0.45f, Path.Direction.CW) } // target
            2 -> { for (i in 0..120) { val a = i / 120f * 4f * PI.toFloat(); val rr = r * i / 120f
                    val x = cos(a) * rr; val y = sin(a) * rr; if (i == 0) p.moveTo(x, y) else p.lineTo(x, y) } } // spiral
            3 -> { for (i in 0..60) { val x = -r * 1.4f + 2.8f * r * i / 60f; val y = sin(i / 60f * 3f * PI.toFloat()) * r * 0.45f
                    if (i == 0) p.moveTo(x, y) else p.lineTo(x, y) } }                               // squiggle
            4 -> { p.moveTo(-r * 1.3f, r * 0.3f); for (i in 1..6) p.lineTo(-r * 1.3f + i * r * 0.43f, if (i % 2 == 1) -r * 0.35f else r * 0.3f) } // zigzag
            5 -> { p.moveTo(-r, r * 0.5f); p.lineTo(-r, -r * 0.4f); p.lineTo(-r * 0.5f, r * 0.05f); p.lineTo(0f, -r * 0.6f)
                    p.lineTo(r * 0.5f, r * 0.05f); p.lineTo(r, -r * 0.4f); p.lineTo(r, r * 0.5f); p.close() } // crown
            6 -> { for (i in 0 until 3) { val a = i * PI.toFloat() / 3f; p.moveTo(-cos(a) * r, -sin(a) * r); p.lineTo(cos(a) * r, sin(a) * r) } } // asterisk
            7 -> { for (i in 0 until 3) { val y = (i - 1) * r * 0.55f; p.moveTo(-r * 0.7f, y); p.lineTo(r * 0.7f, y) } } // dashes
            8 -> p.addArc(-r, -r, r, r, 200f, 220f)                                                 // arc
            else -> dots = FloatArray(3 * 9).also { a -> for (i in 0 until 9) {                    // dot cluster
                a[3 * i] = (rnd.nextFloat() - 0.5f) * size; a[3 * i + 1] = (rnd.nextFloat() - 0.5f) * size
                a[3 * i + 2] = set.strokeDp * density * (0.4f + 0.6f * rnd.nextFloat()) } }
        }
        val len = if (dots != null) 1f else PathMeasure(p, false).let { m ->
            var total = 0f; do { total += m.length } while (m.nextContour()); total
        }
        val c = if (mono) Color.WHITE else colorAt(rnd.nextFloat())
        shapes += Shape(p, len, bx, by, rnd.nextFloat() * 360f, c, set.strokeDp * density, set.lifetime * (0.8f + 0.4f * rnd.nextFloat()), dots)
    }
}
