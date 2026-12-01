package com.pulse.overlay

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class DoodleSettings {
    var sizeDp = 64f          // creature size
    var crowding = 1f         // how tightly they pack (0.6 loose … 1.6 piled up)
    var rows = 2              // 1 … 3 rows (back rows are shaded darker)
    var rise = 1f             // how high a creature pops up when its band is loud
    var peek = 0.3f           // how much shows as soon as there's any sound
    var inkDp = 4.2f          // outline thickness
    var squash = 1f           // squash & stretch when they jump
    var jiggle = 0.5f         // wobble on kicks
    var boil = 1f             // hand-drawn line boil (outlines redraw a few times a second)
    var blink = 1f            // blink on hi-hats (0 = never)
    var eyes = 1f             // pupils follow the loudest part of the music
    var sing = 1f             // mouths open with their band
    var blueAmount = 0.36f    // share of accent-coloured creatures (the rest are greys)
    var detail = 1f           // drips, hatching, spots, squiggles, highlights
    var backShade = 0.62f     // brightness of the back rows
    var ownColours = true     // electric blue + greys; off = accent follows the app colour mode
    var bassBoost = 0.7f      // bass creatures (left side) are up to this much bigger
    var bassZone = 0.25f      // share of the width that counts as bass
    var mean = 1f             // how menacing the bass creatures look (0 = same as the rest)
    var seed = 5
}

/**
 * Doodle monsters: thick-outlined cartoon creatures (all original procedural designs: blobs, domes,
 * cones, eared blobs, mushrooms and fuzzballs) packed along the bottom in one to three rows. Each sits
 * on a slice of the spectrum and pops up from below the screen edge with its band — squash and stretch
 * on the way, mouths opening as they "sing", pupils turning toward the loudest part of the music,
 * blinking on hi-hats and jiggling on kicks. Outlines "boil" like hand-drawn animation while music plays.
 */
class DoodleRenderer(private val density: Float) {
    var set = DoodleSettings()

    private class Monster(r: Random, val mean: Boolean = false) {
        val kind = if (mean) intArrayOf(0, 2, 5, 1)[r.nextInt(4)] else r.nextInt(6)
        var blue = false
        var tone = 0
        val eyeStyle = if (mean) 0 else r.nextInt(5)
        val eyes = if (mean) 2 else if (eyeStyle == 4) 1 else if (r.nextFloat() < 0.75f) 2 else 3
        val mouth = if (mean) (if (r.nextFloat() < 0.55f) 6 else 1) else r.nextInt(6)
        val horns = mean && r.nextFloat() < 0.75f
        val dripR = if (mean) 1f else r.nextFloat(); val hatchR = r.nextFloat(); val spotsR = r.nextFloat(); val squigR = r.nextFloat(); val hlR = r.nextFloat()
        val blueR = r.nextFloat()
        val jit = Array(3) { FloatArray(24) { r.nextFloat() * 2 - 1 } }
        val w = 0.78f + r.nextFloat() * 0.22f
        val hgt = 0.9f + r.nextFloat() * 0.25f
        val tilt = (r.nextFloat() - 0.5f) * 9f
        val bodies = arrayOfNulls<Path>(3)
        var drips: Path? = null
        // live state
        var vis = 0f; var vel = 0f; var blinkT = 0f
    }

    private class Slot(val m: Monster, val u: Float, val row: Int, val size: Float)

    private var slots = emptyList<Slot>()
    private var key = ""
    private var boilT = 0f; private var boilV = 0
    private var lastBeat = 0f; private var lastHat = 0f
    private var jig = 0f
    private val rnd = Random(3)

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND; color = INK
    }
    private val rect = RectF()
    private val tmp = Path()

    private fun layout(w: Int, h: Int) {
        val s = set
        val k = "$w:$h:${s.sizeDp}:${s.crowding}:${s.rows}:${s.seed}:${s.blueAmount}:${s.bassBoost}:${s.bassZone}:${s.mean > 0f}"
        if (k == key) return
        key = k
        val r = Random(s.seed)
        val pool = List(24) { Monster(r) }
        val meanPool = List(8) { Monster(r, mean = true) }
        (pool + meanPool).forEach { m ->
            m.blue = m.blueR < s.blueAmount * (if (m.mean) 0.6f else 1f)
            m.tone = if (m.mean) (if (m.blueR > 0.5f) 0 else 1) else intArrayOf(1, 2, 3, 4, 1, 2)[(m.blueR * 997).toInt() % 6]
            for (v in 0 until 3) m.bodies[v] = body(m, v)
            m.drips = dripPath(m)
        }
        val size = s.sizeDp * density
        val out = ArrayList<Slot>()
        val rows = s.rows.coerceIn(1, 3)
        for (row in rows - 1 downTo 0) {
            val sz = size * (1f - 0.12f * row)
            val sp = sz * 0.66f / s.crowding.coerceIn(0.4f, 2f)
            var x = (if (row % 2 == 1) sp * 0.5f else 0f) - sp * 0.3f
            var i = 0
            while (x < w + sp) {
                // bass end: bigger, meaner creatures (spaced out to match their size)
                val bz = s.bassZone.coerceIn(0.01f, 1f)
                val inBass = (1f - x / w / bz).coerceIn(0f, 1f)
                val grow = 1f + s.bassBoost * inBass.pow(0.7f)
                val m = if (s.mean > 0f && inBass > 0.05f && (i + row) % 3 != 2 || inBass > 0.5f && s.mean > 0f) meanPool[(i * 5 + row * 3) % meanPool.size]
                    else pool[(i * 3 + row * 7 + i / 5) % pool.size]
                out += Slot(m, x / w, row, sz * grow)
                x += sp * (1f + (grow - 1f) * 0.8f); i++
            }
        }
        slots = out
    }

    // ------------------------------------------------------------------ shapes (unit space)
    // x ≈ -0.5 … 0.5, y from 0 (screen bottom) up to about -1.1; parts below 0 stay hidden.

    private fun body(m: Monster, v: Int): Path {
        val j = m.jit[v]; val w = m.w; val h = m.hgt; val b = 0.012f
        when (m.kind) {
            0, 3, 5 -> {
                val n = if (m.kind == 5) 22 else 16
                val xs = FloatArray(n); val ys = FloatArray(n)
                for (i in 0 until n) {
                    val a = 2 * PI.toFloat() * i / n
                    var rr = 1 + b * j[i % 24] * 1.5f
                    if (m.kind == 5) rr *= if (i % 2 == 1) 1.06f else 0.94f
                    xs[i] = cos(a) * 0.46f * w * rr
                    ys[i] = min(-0.5f * h + sin(a) * 0.55f * h * rr, 0.35f)
                }
                val p = CartoonKit.smoothClosed(xs, ys)
                if (m.kind == 3) for (sgn in intArrayOf(-1, 1)) {
                    val e = Path(); e.addOval(RectF(-0.08f, -0.34f, 0.08f, 0.05f), Path.Direction.CW)
                    val mx = Matrix(); mx.setRotate(sgn * 14f); mx.postTranslate(sgn * 0.17f * w, -1.0f * h); e.transform(mx)
                    p.op(e, Path.Op.UNION)
                }
                return p
            }
            4 -> {
                val angles = floatArrayOf(0f, 0.5f, 1f, 1.57f, 2.14f, 2.64f, 3.14f)
                val cx = FloatArray(9); val cy = FloatArray(9)
                for (i in angles.indices) { cx[i] = cos(angles[i]) * 0.58f * w; cy[i] = -0.72f * h - sin(angles[i]) * 0.36f * h }
                cx[7] = -0.3f * w; cy[7] = -0.66f * h; cx[8] = 0.3f * w; cy[8] = -0.66f * h
                for (i in 0 until 9) { cx[i] += b * j[i]; cy[i] += b * j[i + 9] }
                val cap = CartoonKit.smoothClosed(cx, cy)
                val stem = CartoonKit.smoothClosed(
                    floatArrayOf(-0.3f * w, -0.28f * w + b * j[3], 0.28f * w + b * j[4], 0.3f * w),
                    floatArrayOf(0.35f, -0.66f * h, -0.66f * h, 0.35f),
                )
                cap.op(stem, Path.Op.UNION); return cap
            }
            else -> {
                val pts = if (m.kind == 1) floatArrayOf(
                    -0.4f * w, 0.35f, -0.42f * w, -0.5f * h, -0.3f * w, -0.95f * h, 0f, -1.08f * h,
                    0.3f * w, -0.95f * h, 0.42f * w, -0.5f * h, 0.4f * w, 0.35f, 0f, 0.4f,
                ) else floatArrayOf(
                    -0.5f * w, 0.35f, -0.46f * w, -0.2f * h, -0.3f * w, -0.62f * h, -0.1f * w, -0.95f * h, 0f, -1.02f * h,
                    0.1f * w, -0.95f * h, 0.3f * w, -0.62f * h, 0.46f * w, -0.2f * h, 0.5f * w, 0.35f, 0f, 0.42f,
                )
                val n = pts.size / 2
                val xs = FloatArray(n) { pts[it * 2] + b * j[it] }; val ys = FloatArray(n) { pts[it * 2 + 1] + b * j[it + 8] }
                return CartoonKit.smoothClosed(xs, ys)
            }
        }
    }

    private fun dripPath(m: Monster): Path {
        val d = Path(); val top = -1.15f * m.hgt; val base = -0.78f * m.hgt
        d.moveTo(-0.7f, top); d.lineTo(0.7f, top); d.lineTo(0.7f, base)
        val xs = floatArrayOf(0.5f, 0.3f, 0.12f, -0.05f, -0.22f, -0.4f, -0.6f)
        for (i in xs.indices) {
            val xx = xs[i]; val dl = 0.08f + 0.14f * ((i * 37) % 5) / 4f
            d.quadTo(xx + 0.09f, base, xx + 0.06f, base + dl * 0.5f)
            d.quadTo(xx, base + dl + 0.05f, xx - 0.06f, base + dl * 0.5f)
            d.quadTo(xx - 0.09f, base, xx - 0.15f, base)
        }
        d.lineTo(-0.7f, base); d.close(); return d
    }

    // ------------------------------------------------------------------ frame

    fun draw(
        canvas: Canvas, w: Int, h: Int, dt: Float, shown: FloatArray, level: Float, beat: Float, hat: Float,
        colorAt: (Float) -> Int, mono: Boolean,
    ) {
        if (w == 0 || h == 0 || shown.size < 2) return
        layout(w, h)
        val s = set
        val peak = CartoonKit.peak(shown)
        val active = min(1f, level * 5f)

        // Line boil: only while music plays (~7 redraws a second).
        boilT += dt * active
        if (s.boil > 0f && boilT > 0.14f / s.boil) { boilT = 0f; boilV = (boilV + 1) % 3 }
        if (beat > 0.55f && lastBeat <= 0.55f) jig = 1f
        jig = max(0f, jig - dt * 4f)
        val hatHit = hat > 0.5f && lastHat <= 0.5f
        lastBeat = beat; lastHat = hat
        if (peak < 0.003f) { slots.forEach { it.m.vis = 0f; it.m.vel = 0f }; return }

        val loud = CartoonKit.loudestU(shown)
        val wf = w.toFloat(); val hf = h.toFloat()
        val ink = s.inkDp * density
        val accent = if (mono) CartoonKit.grey(0.6f) else null
        for (sl in slots) {
            val m = sl.m
            val e = CartoonKit.bandAt(shown, sl.u)
            val target = min(1.35f, s.rise * e * 1.25f + s.peek * min(1f, e * 6f)) * (1f - 0.15f * sl.row)
            val prev = m.vis
            m.vis += (target - m.vis) * min(1f, dt * 14f)
            m.vel = (m.vis - prev) / max(dt, 1e-3f)
            if (hatHit && s.blink > 0f && rnd.nextFloat() < 0.2f * s.blink) m.blinkT = 0.13f
            m.blinkT = max(0f, m.blinkT - dt)
            if (m.vis < 0.02f) continue
            val size = sl.size
            val x = sl.u * wf
            val y = hf + (1f - m.vis) * 1.05f * m.hgt * size - (if (sl.row > 0) size * 0.28f * sl.row else 0f)
            val stretch = (1f + (m.vel * 0.06f * s.squash).coerceIn(-0.18f, 0.25f))
            val wob = 1f + jig * s.jiggle * 0.07f * sin(sl.u * 40f + jig * 9f)
            val look = ((loud - sl.u) * 4f).coerceIn(-1f, 1f) * s.eyes
            val open = (e * s.sing).coerceIn(0f, 1f)
            val shadeK = if (sl.row == 0) 1f else s.backShade * (1f - 0.12f * (sl.row - 1))
            val main = colours(m, sl.u, colorAt, accent, s.ownColours)
            drawMonster(canvas, m, x, y, size, ink, wob / sqrt(stretch), stretch * wob, open, look, m.blinkT > 0f, shadeK, main)
        }
    }

    /** (body fill, light-accent) */
    private fun colours(m: Monster, u: Float, colorAt: (Float) -> Int, mono: Int?, own: Boolean): Pair<Int, Int> {
        if (!m.blue) return Pair(GREYS[m.tone], if (m.tone <= 2) LBLUE_OR(mono, own, colorAt, u) else GREYS[5])
        val acc = mono ?: if (own) BLUE else colorAt(u)
        return Pair(acc, CartoonKit.mix(acc, Color.WHITE, 0.45f))
    }

    @Suppress("FunctionName")
    private fun LBLUE_OR(mono: Int?, own: Boolean, colorAt: (Float) -> Int, u: Float): Int =
        mono ?: if (own) LBLUE else CartoonKit.mix(colorAt(u), Color.WHITE, 0.45f)

    private fun drawMonster(
        c: Canvas, m: Monster, x: Float, y: Float, size: Float, ink: Float, sx: Float, sy: Float,
        open: Float, look: Float, blink: Boolean, shadeK: Float, col: Pair<Int, Int>,
    ) {
        val s = set
        val body = m.bodies[if (s.boil > 0f) boilV else 0] ?: return
        c.save(); c.translate(x, y); c.scale(size * sx, size * sy); c.rotate(m.tilt)
        val u = 1f / size
        if (m.horns && s.mean > 0f) {
            val hs = 0.7f + 0.3f * s.mean
            for (sgn in intArrayOf(-1, 1)) {
                tmp.reset()
                tmp.moveTo(sgn * 0.14f * m.w, -0.9f * m.hgt)
                tmp.quadTo(sgn * 0.46f * m.w, -1.0f * m.hgt, sgn * 0.4f * m.w, -(1.0f + 0.34f * hs) * m.hgt)
                tmp.quadTo(sgn * 0.3f * m.w, -1.06f * m.hgt, sgn * 0.02f * m.w, -0.97f * m.hgt)
                tmp.close()
                fill.color = CartoonKit.shade(GREYS[5], max(shadeK, 0.75f)); c.drawPath(tmp, fill)
                stroke.strokeWidth = ink * u; c.drawPath(tmp, stroke)
            }
        }
        fill.color = CartoonKit.shade(col.first, shadeK); c.drawPath(body, fill)
        val lightCol = col.second

        // inside details, clipped to the body
        c.save(); c.clipPath(body)
        val det = s.detail
        if (m.dripR < 0.45f * det) {
            m.drips?.let { d ->
                fill.color = CartoonKit.shade(if (m.blue) GREYS[5] else lightCol, shadeK); c.drawPath(d, fill)
                stroke.strokeWidth = ink * 0.6f * u; c.drawPath(d, stroke)
            }
        }
        if (m.hatchR < 0.5f * det) {
            stroke.strokeWidth = ink * 0.35f * u; stroke.color = Color.argb(110, 0, 0, 0)
            for (i in 0 until 9) { val yy = -0.25f * m.hgt - i * 0.075f * m.hgt; c.drawLine(0.22f * m.w, yy, 0.5f * m.w, yy - 0.06f, stroke) }
            stroke.color = INK
        }
        if (m.spotsR < 0.35f * det) {
            fill.color = Color.argb(70, 0, 0, 0)
            c.drawCircle(-0.25f * m.w, -0.3f * m.hgt, 0.035f, fill); c.drawCircle(-0.18f * m.w, -0.22f * m.hgt, 0.02f, fill)
            c.drawCircle(0.2f * m.w, -0.85f * m.hgt, 0.03f, fill); c.drawCircle(-0.3f * m.w, -0.75f * m.hgt, 0.025f, fill)
        }
        if (m.hlR < 0.6f * det) {
            stroke.color = Color.argb(if (m.blue) 190 else 150, 255, 255, 255); stroke.strokeWidth = ink * 0.7f * u
            rect.set(-0.36f * m.w, -0.98f * m.hgt, 0.2f * m.w, -0.2f * m.hgt)
            tmp.reset(); tmp.addArc(rect, 200f, 55f); c.drawPath(tmp, stroke); stroke.color = INK
        }
        if (m.squigR < 0.35f * det) {
            stroke.strokeWidth = ink * 0.55f * u
            for (k in 0 until 3) {
                val x0 = -0.32f * m.w + k * 0.05f
                tmp.reset(); tmp.moveTo(x0, -0.28f * m.hgt)
                for (t in 0 until 4) tmp.quadTo(x0 + if (t % 2 == 0) 0.03f else -0.03f, -0.28f * m.hgt - (t + 0.5f) * 0.05f, x0, -0.28f * m.hgt - (t + 1) * 0.05f)
                c.drawPath(tmp, stroke)
            }
        }
        c.restore()

        // face
        val fy = if (m.kind == 4) -0.38f * m.hgt else -0.55f * m.hgt
        val n = m.eyes; val er = if (m.eyeStyle == 4) 0.16f else 0.1f
        val gap = if (n == 2) 0.2f else 0.17f
        stroke.strokeWidth = ink * 0.75f * u
        for (i in 0 until n) {
            val ex = (i - (n - 1) / 2f) * gap * m.w * (if (n == 2) 1.25f else 1f); val ey = fy - 0.1f
            if (blink || m.eyeStyle == 2) { rect.set(ex - er, ey - er * 0.7f, ex + er, ey + er * 0.7f); tmp.reset(); tmp.addArc(rect, 20f, 140f); c.drawPath(tmp, stroke); continue }
            when (m.eyeStyle) {
                3 -> { c.drawLine(ex - er * .7f, ey - er * .7f, ex + er * .7f, ey + er * .7f, stroke); c.drawLine(ex - er * .7f, ey + er * .7f, ex + er * .7f, ey - er * .7f, stroke) }
                1 -> {
                    fill.color = INK; rect.set(ex - er * .45f + look * er * .2f, ey - er * .75f, ex + er * .45f + look * er * .2f, ey + er * .75f); c.drawOval(rect, fill)
                    fill.color = Color.WHITE; c.drawCircle(ex - er * .12f + look * er * .3f, ey - er * .35f, er * .16f, fill)
                }
                else -> if (m.mean && s.mean > 0f) {
                    val eR = er * 1.15f
                    fill.color = CartoonKit.shade(Color.rgb(236, 232, 214), max(shadeK, 0.8f)); c.drawCircle(ex, ey, eR, fill)
                    fill.color = INK; c.drawCircle(ex + look * eR * .35f, ey + eR * .25f, eR * .3f, fill)
                    // eyelid slanting down toward the middle → a glare
                    val inner = if (ex < 0f) 1f else -1f
                    val slant = 0.55f * s.mean.coerceAtMost(1.5f)
                    c.save(); tmp.reset(); tmp.addCircle(ex, ey, eR, Path.Direction.CW); c.clipPath(tmp)
                    tmp.reset(); tmp.moveTo(ex - inner * eR * 1.2f, ey - eR * (0.75f - slant * 0.1f)); tmp.lineTo(ex + inner * eR * 1.2f, ey - eR * (0.1f - slant * 0.5f))
                    tmp.lineTo(ex + inner * eR * 1.2f, ey - eR * 1.3f); tmp.lineTo(ex - inner * eR * 1.2f, ey - eR * 1.3f); tmp.close()
                    fill.color = CartoonKit.shade(col.first, shadeK * 0.8f); c.drawPath(tmp, fill); c.restore()
                    c.drawCircle(ex, ey, eR, stroke)
                    stroke.strokeWidth = ink * 1.5f * u
                    c.drawLine(ex - inner * eR * 1.15f, ey - eR * (1.05f - slant * 0.1f), ex + inner * eR * 1.2f, ey - eR * (0.35f - slant * 0.5f), stroke)
                    stroke.strokeWidth = ink * 0.75f * u
                } else {
                    fill.color = CartoonKit.shade(if (m.blue && i % 2 == 0) lightCol else GREYS[5], max(shadeK, 0.8f)); c.drawCircle(ex, ey, er, fill)
                    c.drawCircle(ex, ey, er, stroke)
                    fill.color = INK; c.drawCircle(ex + look * er * .4f, ey + er * .1f, er * .5f, fill)
                    fill.color = Color.WHITE; c.drawCircle(ex + look * er * .4f - er * .18f, ey - er * .12f, er * .14f, fill)
                }
            }
        }
        val my = fy + 0.14f; val mw = 0.22f * m.w; val mo = 0.35f + 0.65f * open
        when (m.mouth) {
            0 -> {
                tmp.reset(); tmp.moveTo(-mw, my); tmp.lineTo(mw, my); tmp.quadTo(mw, my + .2f * mo, 0f, my + .2f * mo); tmp.quadTo(-mw, my + .2f * mo, -mw, my); tmp.close()
                fill.color = INK; c.drawPath(tmp, fill); fill.color = GREYS[5]
                for (k in 0 until 5) { val tx = -mw * .8f + k * mw * .4f; c.drawRect(tx - mw * .14f, my + .005f, tx + mw * .14f, my + .05f * mo, fill) }
            }
            1 -> {
                fill.color = INK; rect.set(-mw, my - .02f, mw, my + .16f * mo); c.drawOval(rect, fill)
                tmp.reset(); tmp.moveTo(-mw * .85f, my + .01f)
                for (k in 0 until 6) { tmp.lineTo(-mw * .85f + (k + .5f) * mw * .28f, my + .055f * mo); tmp.lineTo(-mw * .85f + (k + 1) * mw * .28f, my + .01f) }
                tmp.close(); fill.color = GREYS[5]; c.drawPath(tmp, fill)
            }
            2 -> { rect.set(-mw, my - .1f - .04f * mo, mw, my + .06f + .04f * mo); tmp.reset(); tmp.addArc(rect, 20f, 140f); c.drawPath(tmp, stroke) }
            3 -> { fill.color = INK; rect.set(-mw * .35f, my - .02f, mw * .35f, my + .04f + .12f * mo); c.drawOval(rect, fill) }
            4 -> {
                tmp.reset(); tmp.moveTo(-mw, my + .03f)
                for (t in 0 until 4) tmp.quadTo(-mw + (t + .5f) * mw * .5f, my + (if (t % 2 == 1) .06f else 0f) * (1 + mo), -mw + (t + 1) * mw * .5f, my + .03f)
                c.drawPath(tmp, stroke)
            }
            6 -> {
                val fw = mw * 1.35f; val dep = .2f * mo + .06f
                tmp.reset(); tmp.moveTo(-fw, my - .02f); tmp.quadTo(0f, my + .05f, fw, my - .02f)
                tmp.quadTo(fw * .8f, my + dep, 0f, my + dep); tmp.quadTo(-fw * .8f, my + dep, -fw, my - .02f); tmp.close()
                fill.color = Color.rgb(40, 6, 10); c.drawPath(tmp, fill); c.drawPath(tmp, stroke)
                fill.color = GREYS[5]
                for (sgn in intArrayOf(-1, 1)) {           // two long fangs
                    tmp.reset(); tmp.moveTo(sgn * fw * .55f, my + .005f); tmp.lineTo(sgn * fw * .25f, my + .015f); tmp.lineTo(sgn * fw * .42f, my + .02f + .11f * (.6f + mo * .6f)); tmp.close()
                    c.drawPath(tmp, fill); stroke.strokeWidth = ink * .45f * u; c.drawPath(tmp, stroke); stroke.strokeWidth = ink * .75f * u
                }
                tmp.reset(); tmp.moveTo(-fw * .2f, my + dep - .005f)      // small bottom teeth
                for (k in 0 until 4) { tmp.lineTo(-fw * .2f + (k + .5f) * fw * .1f, my + dep - .045f); tmp.lineTo(-fw * .2f + (k + 1) * fw * .1f, my + dep - .005f) }
                tmp.close(); c.drawPath(tmp, fill)
            }
            else -> {
                fill.color = if (m.blue) GREYS[4] else lightCol
                rect.set(-mw * .25f, my, mw * .25f, my + .06f + .09f * mo); c.drawOval(rect, fill); c.drawOval(rect, stroke)
                rect.set(-mw, my - .12f, mw, my + .04f); tmp.reset(); tmp.addArc(rect, 15f, 150f); c.drawPath(tmp, stroke)
            }
        }
        // outline last
        stroke.strokeWidth = ink * u; c.drawPath(body, stroke)
        c.restore()
    }

    companion object {
        val INK = Color.rgb(10, 10, 12)
        val GREYS = intArrayOf(
            Color.rgb(43, 43, 46), Color.rgb(78, 78, 84), Color.rgb(112, 112, 118),
            Color.rgb(150, 150, 156), Color.rgb(196, 196, 200), Color.rgb(232, 232, 234),
        )
        val BLUE = Color.rgb(30, 144, 255)
        val LBLUE = Color.rgb(110, 190, 255)
    }
}
