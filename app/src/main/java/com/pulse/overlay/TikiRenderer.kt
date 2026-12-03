package com.pulse.overlay

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

class TikiSettings {
    var ownColours = false    // false = teak/jade roles taken from the app colours (album art); true = teak, jade, cream
    var totems = 4f           // 2 … 8 columns across the screen
    var heightFrac = 0.55f    // tallest a totem gets, share of screen height
    var stack = 5f            // motifs per totem, 3 … 7
    var rise = 1f             // how far a totem climbs with its band
    var peek = 0.35f          // how much shows as soon as there's any sound
    var panel = 0.85f         // cream wood panel behind each totem (0 = none)
    var grain = 1f            // wood grain on the panel
    var slabs = 1f            // jade slabs spilling out to the sides (amount)
    var slabReach = 1f        // how far slabs stretch with the bass
    var rods = 1f             // dot-on-stick rods (amount)
    var sing = 1f             // mask mouths open with their band
    var blink = 1f            // mask eyes blink on hi-hats
    var meters = 1f           // crescent columns light up with their band
    var sunPulse = 1f         // suns swell on kicks
    var spin = 1f             // suns turn, diamonds flip on kicks
    var swim = 1f             // fish swim and wag
    var checkers = 1f         // checker bands shuffle on hi-hats
    var bob = 1f              // birds bob, whole totems bump on kicks
    var tilt = 1f             // hand-cut wobble: motifs sit a little off-straight
    var arrows = true         // arrow finial on top
    var seed = 7
}

/**
 * Tiki modern: totems of flat cut-paper motifs in a mid-century tiki style (all original designs:
 * masks, fish, hexagon suns, comb hands, checker bands, crescent columns, curled birds, diamonds and
 * arrow finials) standing along the bottom on cream wood-grain panels. Each totem sits on a slice of
 * the spectrum and climbs with it; its motifs act out the music: mouths sing with the band, crescent
 * columns light up like a level meter, suns swell and turn on kicks, eyes blink and checkers shuffle on
 * hi-hats, fish swim, birds bob, jade slabs stretch with the bass. Colours: three flat inks + cream.
 */
class TikiRenderer(private val density: Float) {
    var set = TikiSettings()

    private enum class Kind(val h: Float) { MASK(1.5f), FISH(0.6f), SUN(1.0f), HAND(0.62f), CHECKER(0.45f), CRESCENT(1.2f), BIRD(1.0f), DIAMOND(0.62f) }

    private class Block(val kind: Kind, r: Random) {
        val ox = (r.nextFloat() - 0.5f) * 0.24f
        val sc = 0.95f + r.nextFloat() * 0.3f
        val rot = (r.nextFloat() - 0.5f) * 6f
        val flip = r.nextBoolean()
        val slab = r.nextFloat(); val slabSide = if (r.nextBoolean()) 1f else -1f; val slabY = r.nextFloat()
        val rod = r.nextFloat(); val rodY = r.nextFloat()
        val phase = r.nextFloat() * 6.28f
    }

    private class Totem(val blocks: List<Block>, val u: Float, val side: Float) {
        val units = blocks.sumOf { (it.kind.h * it.sc * 0.98f).toDouble() }.toFloat() + 0.75f
        var vis = 0f
        var blinkT = 0f
        var shift = 0
    }

    private var totems = emptyList<Totem>()
    private var key = ""
    private var time = 0f
    private var kick = 0f
    private var lastBeat = 0f; private var lastHat = 0f

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val p = Path()
    private val p2 = Path()
    private val r = RectF()

    // palette roles for this frame
    private var cP = TEAK; private var cS = JADE; private var cInk = INK; private var cCream = CREAM; private var cDim = DIM

    private fun layout() {
        val s = set
        val n = s.totems.roundToInt().coerceIn(2, 8)
        val per = s.stack.roundToInt().coerceIn(3, 7)
        val k = "$n:$per:${s.seed}"
        if (k == key) return
        key = k
        val rnd = Random(s.seed)
        val pool = listOf(Kind.FISH, Kind.SUN, Kind.HAND, Kind.CHECKER, Kind.CRESCENT, Kind.BIRD, Kind.DIAMOND)
        totems = List(n) { ti ->
            val kinds = ArrayList<Kind>()
            kinds += listOf(Kind.BIRD, Kind.CRESCENT, Kind.CHECKER)[rnd.nextInt(3)]
            while (kinds.size < per - 1) {
                val b = pool[rnd.nextInt(pool.size)]
                if (b != kinds.last()) kinds += b
            }
            kinds.add(1 + rnd.nextInt(kinds.size), Kind.MASK)
            Totem(kinds.map { Block(it, rnd) }, (ti + 0.5f) / n, if (ti % 2 == 0) 1f else -1f)
        }
    }

    private fun palette(colorAt: (Float) -> Int, mono: Boolean) {
        if (mono) {
            cP = CartoonKit.grey(0.42f); cS = CartoonKit.grey(0.72f); cInk = INK; cCream = Color.rgb(236, 233, 226)
            cDim = CartoonKit.grey(0.3f); return
        }
        if (set.ownColours) { cP = TEAK; cS = JADE; cInk = INK; cCream = CREAM; cDim = DIM; return }
        // Teak role: the darkest well-coloured sample; jade role: the sample furthest from it in hue.
        val hsv = FloatArray(3); val best = FloatArray(3)
        var pBest = Color.GRAY; var pScore = -1f; var pHue = 0f
        val samples = IntArray(9) { colorAt(it / 8f) }
        for (c in samples) {
            Color.colorToHSV(c, hsv)
            val score = hsv[1] * 0.7f + (1f - hsv[2]) * 0.5f
            if (score > pScore) { pScore = score; pBest = c; pHue = hsv[0] }
        }
        var sBest = samples[8]; var sScore = -1f
        for (c in samples) {
            Color.colorToHSV(c, hsv)
            var d = abs(hsv[0] - pHue); if (d > 180f) d = 360f - d
            val score = d / 180f + hsv[1] * 0.4f
            if (score > sScore) { sScore = score; sBest = c }
        }
        Color.colorToHSV(pBest, best); best[1] = best[1].coerceIn(0.45f, 0.85f); best[2] = 0.52f; cP = Color.HSVToColor(best)
        Color.colorToHSV(sBest, best)
        if (sScore < 0.25f) best[0] = (best[0] + 150f) % 360f                  // too close: use the complement
        best[1] = best[1].coerceIn(0.5f, 0.85f); best[2] = 0.8f; cS = Color.HSVToColor(best)
        cInk = CartoonKit.mix(INK, cP, 0.12f)
        cCream = CartoonKit.mix(CREAM, cS, 0.06f)
        cDim = CartoonKit.shade(cP, 0.7f)
    }

    fun draw(
        canvas: Canvas, w: Int, h: Int, dt: Float, shown: FloatArray, level: Float, beat: Float, hat: Float,
        colorAt: (Float) -> Int, mono: Boolean,
    ) {
        if (w == 0 || h == 0 || shown.size < 2) return
        layout()
        val s = set
        val peak = CartoonKit.peak(shown)
        val active = min(1f, level * 5f)
        time += dt * (0.3f + active)
        if (beat > 0.55f && lastBeat <= 0.55f) kick = 1f
        kick = max(0f, kick - dt * 3.5f)
        val hatHit = hat > 0.5f && lastHat <= 0.5f
        lastBeat = beat; lastHat = hat
        if (peak < 0.003f) { totems.forEach { it.vis = 0f }; return }
        palette(colorAt, mono)

        val wf = w.toFloat(); val hf = h.toFloat()
        val n = totems.size
        val cw = wf / n
        val bass = CartoonKit.bandAt(shown, 0.06f)
        for ((ti, t) in totems.withIndex()) {
            val e = CartoonKit.bandAt(shown, t.u)
            val target = min(1f, s.peek * min(1f, e * 6f) + s.rise * e * 1.1f)
            t.vis += (target - t.vis) * min(1f, dt * 10f)
            if (hatHit) {
                if (s.blink > 0f && (ti * 7 + (time * 13).toInt()) % 3 == 0) t.blinkT = 0.12f
                if (s.checkers > 0f) t.shift++
            }
            t.blinkT = max(0f, t.blinkT - dt)
            if (t.vis < 0.02f) continue
            val size = min(cw * 0.95f, hf * s.heightFrac / t.units)
            val bump = kick * s.bob * 0.08f * size
            val x = t.u * wf
            val y = hf + (1f - t.vis) * t.units * size - bump
            canvas.save(); canvas.translate(x, y); canvas.scale(size, size)
            drawTotem(canvas, t, e, bass, level, beat, ti)
            canvas.restore()
        }
    }

    private fun drawTotem(c: Canvas, t: Totem, e: Float, bass: Float, level: Float, beat: Float, ti: Int) {
        val s = set
        val units = t.units
        if (s.panel > 0f) {
            fill.color = cCream; fill.alpha = (s.panel.coerceIn(0f, 1f) * 255).toInt()
            r.set(-0.6f, -units - 0.1f, 0.6f, 0.3f); c.drawRoundRect(r, 0.06f, 0.06f, fill)
            if (s.grain > 0f) {
                line.color = CartoonKit.mix(cCream, cP, 0.35f); line.alpha = (s.grain * s.panel * 70).toInt().coerceIn(0, 255)
                line.strokeWidth = 0.008f
                for (g in 0 until 18) {
                    val gx = -0.58f + g * 0.065f + 0.02f * sin(g * 3.1f)
                    p.reset(); p.moveTo(gx, 0.3f)
                    for (yy in 1..11) p.lineTo(gx + 0.015f * sin(yy * 1.7f + g + ti), 0.3f - yy * (units + 0.4f) / 11f)
                    c.drawPath(p, line)
                }
            }
        }
        // pole: teak bar on one half, behind the motifs
        fill.color = cP
        if (t.side > 0) c.drawRect(0f, -units, 0.22f, 0.3f, fill) else c.drawRect(-0.22f, -units, 0f, 0.3f, fill)

        c.save()
        for (b in t.blocks) {
            val bh = b.kind.h
            // jade slab spilling out to one side, stretching with the bass
            if (b.kind == Kind.MASK || b.slab < 0.3f * s.slabs) {
                val L = 0.35f + 0.4f * bass * s.slabReach
                val y0 = -bh * (0.35f + b.slabY * 0.3f)
                fill.color = cS
                if (b.slabSide > 0) c.drawRect(-0.25f, y0 - 0.24f, L, y0, fill) else c.drawRect(-L, y0 - 0.24f, 0.25f, y0, fill)
            }
            // dot-on-stick rod across the block, reaching out with the band
            if (b.rod < 0.35f * s.rods) {
                val yy = -bh * (0.3f + b.rodY * 0.4f); val L = 0.45f + 0.25f * e
                line.color = cInk; line.alpha = 255; line.strokeWidth = 0.02f
                c.drawLine(-L, yy, L, yy, line)
                fill.color = cInk; c.drawCircle(-L, yy, 0.045f, fill); c.drawCircle(L, yy, 0.045f, fill)
            }
            c.save()
            c.translate(b.ox, 0f)
            c.rotate(b.rot * s.tilt + (if (s.tilt > 0f) beat * 2f * sin(b.phase) else 0f), 0f, -bh * 0.5f)
            c.scale(b.sc, b.sc * 0.98f)
            when (b.kind) {
                Kind.MASK -> mask(c, bh, e, level, t.blinkT > 0f, b.flip)
                Kind.FISH -> fish(c, bh, b, beat)
                Kind.SUN -> sun(c, bh, b)
                Kind.HAND -> hand(c, bh, e)
                Kind.CHECKER -> checker(c, bh, t.shift)
                Kind.CRESCENT -> crescents(c, bh, e)
                Kind.BIRD -> bird(c, bh, beat)
                Kind.DIAMOND -> diamond(c, bh)
            }
            c.restore()
            c.translate(0f, -bh * b.sc * 0.98f)
        }
        if (s.arrows) arrow(c, 0.7f)
        c.restore()
    }

    // ------------------------------------------------------------------ motifs
    // Unit space: x -0.5 … 0.5, block from y = 0 (its bottom) up to y = -h.

    private fun almond(cx: Float, cy: Float, w: Float, h: Float, into: Path) {
        into.reset(); into.moveTo(cx - w / 2, cy); into.quadTo(cx, cy - h, cx + w / 2, cy); into.quadTo(cx, cy + h, cx - w / 2, cy); into.close()
    }

    private fun mask(c: Canvas, h: Float, e: Float, level: Float, blinking: Boolean, flip: Boolean) {
        val s = set
        c.save(); if (flip) c.scale(-1f, 1f)
        p.reset()
        p.moveTo(0.02f, -h)
        p.cubicTo(0.30f, -h * 0.92f, 0.48f, -h * 0.70f, 0.44f, -h * 0.45f)
        p.cubicTo(0.42f, -h * 0.25f, 0.30f, -h * 0.08f, 0.10f, -0.02f)
        p.lineTo(-0.30f, -0.02f)
        p.cubicTo(-0.20f, -h * 0.10f, -0.10f, -h * 0.20f, -0.30f, -h * 0.30f)
        p.cubicTo(-0.50f, -h * 0.45f, -0.40f, -h * 0.80f, 0.02f, -h)
        p.close()
        fill.color = cP; c.drawPath(p, fill)
        fill.color = cInk
        for (i in 0 until 5) {
            val x0 = -0.22f + i * 0.1f
            p.reset(); p.moveTo(x0, -h * 0.80f); p.lineTo(x0 + 0.05f, -h * 0.90f + 0.02f * (i % 2)); p.lineTo(x0 + 0.1f, -h * 0.80f); p.close()
            c.drawPath(p, fill)
        }
        val shut = blinking && s.blink > 0f
        for (ex in floatArrayOf(-0.18f, 0.18f)) {
            almond(ex, -h * 0.62f, 0.30f, 0.13f, p); fill.color = cInk; c.drawPath(p, fill)
            val lid = 0.01f + if (shut) 0f else 0.06f * (0.4f + 0.6f * min(1f, level * 2f))
            almond(ex, -h * 0.64f, 0.22f, lid, p); fill.color = cCream; c.drawPath(p, fill)
        }
        p.reset(); p.moveTo(-0.02f, -h * 0.60f); p.lineTo(0.06f, -h * 0.34f); p.lineTo(-0.10f, -h * 0.34f); p.close()
        fill.color = cInk; c.drawPath(p, fill)
        val mh = 0.05f + 0.22f * min(1f, e * s.sing)
        val my = -h * 0.26f
        r.set(-0.24f, my - mh / 2, 0.20f, my + mh / 2); c.drawRoundRect(r, 0.08f, 0.08f, fill)
        line.color = cCream; line.alpha = 255; line.strokeWidth = 0.025f
        for (i in 0 until 4) {
            val x = -0.17f + i * 0.11f
            r.set(x - 0.04f, my - mh * 0.35f, x + 0.04f, my + mh * 0.15f); c.drawArc(r, 20f, 140f, false, line)
        }
        c.restore()
    }

    private fun fish(c: Canvas, h: Float, b: Block, beat: Float) {
        val s = set
        val dx = 0.12f * s.swim * sin(time * 2f + b.phase)
        c.save(); c.translate(dx, 0f); if (b.flip) c.scale(-1f, 1f)
        almond(-0.05f, -h * 0.5f, 0.62f, h * 0.55f, p2)
        fill.color = cCream; c.drawPath(p2, fill)
        c.save(); c.clipPath(p2)
        fill.color = cS; c.drawRect(-0.05f, -h, 0.4f, 0f, fill)
        fill.color = cInk; for (i in 0 until 3) c.drawRect(i * 0.08f, -h, 0.025f + i * 0.08f, 0f, fill)
        c.restore()
        line.color = cInk; line.alpha = 255; line.strokeWidth = 0.03f; c.drawPath(p2, line)
        val wag = 0.1f * s.swim * (beat - 0.3f) * sin(b.phase + time * 6f)
        p.reset(); p.moveTo(0.24f, -h * 0.5f); p.lineTo(0.44f, -h * 0.85f + wag); p.lineTo(0.44f, -h * 0.15f + wag); p.close()
        fill.color = cInk; c.drawPath(p, fill)
        c.drawCircle(-0.24f, -h * 0.52f, 0.035f, fill)
        c.restore()
    }

    private fun sun(c: Canvas, h: Float, b: Block) {
        val s = set
        val cy = -h * 0.5f; val rr = h * 0.46f
        c.save(); c.translate(0f, cy); c.rotate(time * 8f * s.spin + b.phase * 20f + kick * 20f * s.spin)
        p.reset()
        for (i in 0 until 6) {
            val a = (PI / 3 * i + 0.2).toFloat()
            if (i == 0) p.moveTo(rr * cos(a), rr * sin(a)) else p.lineTo(rr * cos(a), rr * sin(a))
        }
        p.close()
        fill.color = cCream; c.drawPath(p, fill)
        line.color = cInk; line.alpha = 255; line.strokeWidth = 0.07f; c.drawPath(p, line)
        c.restore()
        fill.color = cP; c.drawCircle(0f, cy, rr * (0.5f + 0.16f * kick * s.sunPulse), fill)
    }

    private fun hand(c: Canvas, h: Float, e: Float) {
        val ext = 0.16f * min(1f, e * 1.5f)
        fill.color = cInk
        r.set(-0.42f, -h * 0.95f, -0.12f, -h * 0.05f); c.drawRoundRect(r, 0.1f, 0.1f, fill)
        for (i in 0 until 3) {
            val y = -h * 0.82f + i * h * 0.27f
            val len = 0.30f + ext * (1f - i * 0.25f)
            fill.color = cInk; r.set(-0.2f, y, -0.1f + len, y + h * 0.15f); c.drawRoundRect(r, 0.06f, 0.06f, fill)
            fill.color = cCream; c.drawRect(-0.2f, y + h * 0.05f, -0.2f + len, y + h * 0.10f, fill)
        }
    }

    private fun checker(c: Canvas, h: Float, shift: Int) {
        val cols = 5; val cwid = 1f / cols
        val off = if (set.checkers > 0f) shift % 2 else 0
        for (row in 0 until 2) for (i in 0 until cols) {
            fill.color = if ((i + row + off) % 2 == 0) cS else cCream
            c.drawRect(-0.5f + i * cwid, -h + row * h / 2, -0.5f + (i + 1) * cwid, -h + (row + 1) * h / 2, fill)
        }
    }

    private fun crescents(c: Canvas, h: Float, e: Float) {
        fill.color = cInk
        r.set(-0.26f, -h, 0.26f, 0f); c.drawRoundRect(r, 0.26f, 0.26f, fill)
        val n = 6
        val lit = if (set.meters > 0f) (min(1f, e * 1.3f * set.meters) * n).roundToInt() else n
        for (i in 0 until n) {
            val y = -0.12f - i * (h - 0.2f) / n
            fill.color = if (i < lit) cCream else cDim
            p.reset(); p.moveTo(-0.15f, y - 0.07f); p.quadTo(0f, y + 0.07f, 0.15f, y - 0.07f); p.quadTo(0f, y, -0.15f, y - 0.07f); p.close()
            c.drawPath(p, fill)
        }
    }

    private fun bird(c: Canvas, h: Float, beat: Float) {
        c.save(); c.translate(0f, -0.07f * beat * set.bob)
        p.reset()
        p.moveTo(-0.40f, 0f); p.cubicTo(-0.50f, -h * 0.60f, -0.10f, -h * 1.0f, 0.20f, -h * 0.92f)
        p.cubicTo(0.50f, -h * 0.85f, 0.50f, -h * 0.45f, 0.30f, -h * 0.40f)
        p.cubicTo(0.10f, -h * 0.36f, 0.10f, -h * 0.15f, 0.30f, 0f)
        p.close()
        fill.color = cInk; c.drawPath(p, fill)
        almond(0.17f, -h * 0.70f, 0.30f, 0.16f, p); fill.color = cCream; c.drawPath(p, fill)
        fill.color = cS; c.drawCircle(0.22f, -h * 0.70f, 0.065f, fill)
        line.color = cP; line.alpha = 255; line.strokeWidth = 0.07f
        r.set(-0.30f, -h * 0.55f, 0.02f, -h * 0.08f); c.drawArc(r, 100f, 200f, false, line)
        c.restore()
    }

    private fun diamond(c: Canvas, h: Float) {
        val cy = -h * 0.5f; val rr = h * 0.36f
        c.save(); c.translate(0f, cy); c.rotate(45f + 90f * kick * set.spin)
        fill.color = cInk; c.drawRect(-rr, -rr, rr, rr, fill)
        val r2 = rr * 0.62f; fill.color = cP; c.drawRect(-r2, -r2, r2, r2, fill)
        c.restore()
        fill.color = cCream; c.drawCircle(0f, cy, h * 0.09f, fill)
    }

    private fun arrow(c: Canvas, h: Float) {
        fill.color = cInk
        c.drawRect(-0.02f, -h * 0.7f, 0.02f, 0f, fill)
        for (i in 0 until 3) c.drawRect(-0.08f, -h * 0.25f - i * 0.06f, 0.08f, -h * 0.25f - i * 0.06f + 0.02f, fill)
        p.reset(); p.moveTo(0f, -h); p.lineTo(0.12f, -h * 0.62f); p.lineTo(-0.12f, -h * 0.62f); p.close()
        c.drawPath(p, fill)
    }

    companion object {
        private val INK = Color.rgb(30, 24, 19)
        private val TEAK = Color.rgb(139, 69, 39)
        private val JADE = Color.rgb(44, 197, 150)
        private val CREAM = Color.rgb(239, 221, 176)
        private val DIM = Color.rgb(106, 58, 34)
    }
}
