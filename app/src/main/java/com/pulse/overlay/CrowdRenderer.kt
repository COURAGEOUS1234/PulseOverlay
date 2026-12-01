package com.pulse.overlay

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

class CrowdSettings {
    var sizeDp = 64f        // face size in the front row
    var area = 0.45f        // share of the screen height the crowd fills
    var depth = 0.93f       // how much smaller each row further back gets
    var packing = 1f        // how tightly faces overlap
    var inkDp = 3f          // outline thickness
    var dim = 0.3f          // brightness of faces where the music is quiet
    var spotlight = 1f      // how brightly the music lights the faces in its range
    var bob = 0.15f         // faces lift with their band
    var nod = 0.4f          // the whole crowd nods on kicks (front rows first)
    var sing = 1f           // mouths open with their band
    var eyes = 1f           // eyes turn toward the loudest part
    var blink = 1f          // blink on hi-hats
    var accessories = 1f    // hats, hair, shades
    var tint = 0f           // 0 = pure greyscale · 1 = fully tinted by the colour mode
    var bassBoost = 0.45f   // faces on the bass side are up to this much bigger
    var bassZone = 0.25f    // share of the width that counts as bass
    var mean = 1f           // bass-side faces scowl (0 = off)
    var seed = 11
}

/**
 * Ink crowd: a dim, greyscale, thick-outlined cartoon crowd (original procedural faces — five head
 * shapes, eight hair/hat styles, five eye styles, brows, noses and six mouths) packed in overlapping
 * rows that shrink toward the back. The music works as a spotlight: faces sitting over loud bands light
 * up, lift a little and open their mouths; everyone looks toward the loudest part, nods on kicks
 * (rippling back through the rows) and blinks on hi-hats. Silence fades the whole crowd away.
 */
class CrowdRenderer(private val density: Float) {
    var set = CrowdSettings()

    private class Face(r: Random, acc: Float, val mean: Boolean = false) {
        val head = if (mean) intArrayOf(2, 3, 0)[r.nextInt(3)] else r.nextInt(5)
        val skin = 0.45f + r.nextFloat() * 0.47f
        val hair = if (r.nextFloat() < acc) r.nextInt(8) else 0
        val hairTone = 0.08f + r.nextFloat() * 0.27f
        val eyes = if (mean) (if (r.nextFloat() < 0.6f) 1 else 3) else r.nextInt(5).let { if (it == 3 && r.nextFloat() > acc) 0 else it }
        val brow = if (mean) 1 else r.nextInt(4)
        val mouth = if (mean) intArrayOf(4, 2, 1)[r.nextInt(3)] else r.nextInt(6)
        val nose = r.nextInt(3)
        val shirt = 0.15f + r.nextFloat() * 0.45f
        val w = 0.85f + r.nextFloat() * 0.25f
        val collar = r.nextInt(3); val cheek = r.nextFloat() < 0.3f
        val headPath: Path = makeHead()
        var blinkT = 0f

        private fun makeHead(): Path {
            val xs: FloatArray; val ys: FloatArray
            when (head) {
                0, 1 -> {
                    val rx = if (head == 0) 0.42f else 0.34f; val ry = if (head == 0) 0.42f else 0.5f; val cy = if (head == 0) -0.55f else -0.6f
                    xs = FloatArray(12) { cos(it * PI.toFloat() / 6) * rx * w }; ys = FloatArray(12) { cy + sin(it * PI.toFloat() / 6) * ry }
                }
                2 -> { xs = floatArrayOf(-.4f, -.42f, -.38f, 0f, .38f, .42f, .4f, 0f).map { it * w }.toFloatArray(); ys = floatArrayOf(-.2f, -.6f, -.92f, -.98f, -.92f, -.6f, -.2f, -.14f) }
                3 -> { xs = floatArrayOf(-.46f, -.4f, -.28f, 0f, .28f, .4f, .46f, 0f).map { it * w }.toFloatArray(); ys = floatArrayOf(-.25f, -.62f, -.9f, -.96f, -.9f, -.62f, -.25f, -.12f) }
                else -> { xs = floatArrayOf(-.3f, -.42f, -.3f, .05f, .36f, .42f, .3f, 0f).map { it * w }.toFloatArray(); ys = floatArrayOf(-.2f, -.55f, -.92f, -.98f, -.85f, -.5f, -.2f, -.13f) }
            }
            return CartoonKit.smoothClosed(xs, ys)
        }
        val top get() = when (head) { 1 -> -1.1f; 0 -> -0.97f; else -> -0.98f }
    }

    private class Slot(val f: Face, val u: Float, val y: Float, val size: Float, val row: Int, val rows: Int)

    private var slots = emptyList<Slot>()
    private var key = ""
    private var lastBeat = 0f; private var lastHat = 0f
    private var nodT = 9f
    private val rnd = Random(5)

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val out = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND; color = INK }
    private val thin = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND; color = INK }
    private val rect = RectF()
    private val p = Path()

    private fun layout(w: Int, h: Int) {
        val s = set
        val k = "$w:$h:${s.sizeDp}:${s.area}:${s.depth}:${s.packing}:${s.seed}:${s.accessories}:${s.bassBoost}:${s.bassZone}:${s.mean > 0f}"
        if (k == key) return
        key = k
        val r = Random(s.seed)
        val base = s.sizeDp * density
        val rowsL = ArrayList<Pair<Float, Float>>()
        var y = h + base * 0.12f; var size = base
        val limit = h - s.area.coerceIn(0.1f, 1f) * h
        while (y > limit && rowsL.size < 14) { rowsL += Pair(y, size); y -= size * 0.66f / s.packing.coerceIn(0.5f, 2f); size *= s.depth.coerceIn(0.7f, 1f) }
        val nr = rowsL.size
        val outL = ArrayList<Slot>()
        for (ri in nr - 1 downTo 0) {
            val (ry, rs) = rowsL[ri]
            val sp = rs * 0.72f / s.packing.coerceIn(0.5f, 2f)
            val n = (w / sp).toInt() + 2
            val off = r.nextFloat() * sp
            for (i in 0 until n) {
                val ux = (i * sp + off - sp * 0.5f) / w
                val inBass = (1f - ux / s.bassZone.coerceIn(0.01f, 1f)).coerceIn(0f, 1f)
                val f = Face(r, s.accessories, mean = s.mean > 0f && inBass > 0.15f)
                val sz = rs * (0.88f + r.nextFloat() * 0.24f) * (1f + s.bassBoost * inBass)
                val x = i * sp + off - sp * 0.5f + (r.nextFloat() - 0.5f) * 0.3f * sp
                val yy = ry + (r.nextFloat() - 0.5f) * 0.24f * rs
                outL += Slot(f, x / w, yy, sz, ri, nr)
            }
        }
        slots = outL
    }

    fun draw(
        canvas: Canvas, w: Int, h: Int, dt: Float, shown: FloatArray, level: Float, beat: Float, hat: Float,
        colorAt: (Float) -> Int, mono: Boolean,
    ) {
        if (w == 0 || h == 0 || shown.size < 2) return
        layout(w, h)
        val s = set
        val peak = CartoonKit.peak(shown)
        val fade = min(1f, peak * 6f)
        if (beat > 0.55f && lastBeat <= 0.55f) nodT = 0f
        nodT += dt
        val hatHit = hat > 0.5f && lastHat <= 0.5f
        lastBeat = beat; lastHat = hat
        if (fade < 0.01f) return
        val loud = CartoonKit.loudestU(shown)
        val wf = w.toFloat()
        val layer = if (fade < 0.99f) canvas.saveLayerAlpha(0f, 0f, wf, h.toFloat(), (fade * 255).toInt()) else -1
        for (sl in slots) {
            val f = sl.f
            if (hatHit && s.blink > 0f && rnd.nextFloat() < 0.08f * s.blink) f.blinkT = 0.12f
            f.blinkT = max(0f, f.blinkT - dt)
            val e = CartoonKit.bandAt(shown, sl.u)
            val front = 1f - sl.row.toFloat() / max(1, sl.rows - 1)
            val light = (s.dim + (1f - s.dim) * min(1f, e * 1.2f * s.spotlight) * (0.55f + 0.45f * front)).coerceIn(0f, 1.15f)
            // nod: a short dip that reaches back rows a little later
            val tt = nodT - sl.row * 0.035f
            val nod = if (tt in 0f..0.3f) sin(tt / 0.3f * PI.toFloat()) * 0.06f * s.nod * (0.4f + 0.6f * front) else 0f
            val lift = -e * s.bob
            val look = ((loud - sl.u) * 3f).coerceIn(-1f, 1f) * s.eyes
            val tint = if (mono || s.tint <= 0f) 0 else colorAt(sl.u)
            drawFace(canvas, f, sl.u * wf, sl.y + (lift + nod) * sl.size, sl.size,
                s.inkDp * density * (0.75f + 0.25f * front), light, (e * s.sing).coerceIn(0f, 1f), look, f.blinkT > 0f, tint)
        }
        if (layer >= 0) canvas.restoreToCount(layer)
    }

    private fun tone(v: Float, light: Float, tint: Int): Int {
        val g = CartoonKit.grey(v * light)
        if (tint == 0) return g
        val t = CartoonKit.shade(tint, (v * light * 1.25f).coerceAtMost(1.2f))
        return CartoonKit.mix(g, t, set.tint)
    }

    private fun drawFace(c: Canvas, f: Face, x: Float, y: Float, size: Float, ink: Float, light: Float, open: Float, look: Float, blink: Boolean, tint: Int) {
        c.save(); c.translate(x, y); c.scale(size, size)
        val sw = ink / size
        out.strokeWidth = sw; thin.strokeWidth = sw * 0.7f
        val w = f.w
        // shoulders
        p.reset(); p.moveTo(-.62f, .9f); p.cubicTo(-.62f, .15f, -.4f, -.02f, 0f, -.02f); p.cubicTo(.4f, -.02f, .62f, .15f, .62f, .9f); p.close()
        fill.color = tone(f.shirt, light, tint); c.drawPath(p, fill); c.drawPath(p, out)
        when (f.collar) {
            1 -> { p.reset(); p.moveTo(-.16f, 0f); p.lineTo(0f, .2f); p.lineTo(.16f, 0f); c.drawPath(p, thin) }
            2 -> { c.drawLine(-.4f, .3f, -.4f, .9f, thin); c.drawLine(.4f, .3f, .4f, .9f, thin) }
        }
        fill.color = tone(f.skin * 0.8f, light, tint); c.drawRect(-.1f, -.2f, .1f, .05f, fill)
        val hairCol = tone(f.hairTone, light, tint)
        if (f.hair == 7) { rect.set(-.5f * w, -1f, .5f * w, -.05f); fill.color = hairCol; c.drawRoundRect(rect, .3f, .3f, fill); c.drawRoundRect(rect, .3f, .3f, out) }
        // head + shade side
        fill.color = tone(f.skin, light, tint); c.drawPath(f.headPath, fill)
        c.save(); c.clipPath(f.headPath); fill.color = Color.argb(40, 0, 0, 0); rect.set(.1f, -1.1f, .9f, 0f); c.drawOval(rect, fill); c.restore()
        c.drawPath(f.headPath, out)
        // hair / hats
        val top = f.top
        fill.color = hairCol
        when (f.hair) {
            1 -> {
                p.reset(); p.moveTo(-.3f, top + .16f)
                for (i in 0 until 6) { p.lineTo(-.3f + (i + .5f) * .1f, top - .12f + (i % 2) * .04f); p.lineTo(-.3f + (i + 1) * .1f, top + .12f) }
                p.quadTo(0f, top + .25f, -.3f, top + .16f); p.close(); c.drawPath(p, fill); c.drawPath(p, out)
            }
            2 -> {
                rect.set(-.42f * w, top - .02f, .42f * w, top + .5f); p.reset(); p.addArc(rect, 180f, 180f); p.close(); c.drawPath(p, fill); c.drawPath(p, out)
                rect.set(-.05f, top + .17f, .62f, top + .27f); c.drawRoundRect(rect, .05f, .05f, fill); c.drawRoundRect(rect, .05f, .05f, out)
            }
            3 -> {
                rect.set(-.26f, top - .38f, .26f, top + .12f); c.drawRect(rect, fill); c.drawRect(rect, out)
                rect.set(-.46f, top + .06f, .46f, top + .16f); c.drawRoundRect(rect, .05f, .05f, fill); c.drawRoundRect(rect, .05f, .05f, out)
                fill.color = tone(.75f, light, tint); c.drawRect(-.26f, top - .02f, .26f, top + .06f, fill)
            }
            4 -> {
                rect.set(-.4f * w, top - .06f, .4f * w, top + .48f); p.reset(); p.addArc(rect, 180f, 180f); p.close(); c.drawPath(p, fill); c.drawPath(p, out)
                c.drawCircle(0f, top - .08f, .08f, fill); c.drawCircle(0f, top - .08f, .08f, out)
                for (i in -3..3) c.drawLine(i * .09f, top + .08f, i * .09f, top + .2f, thin)
            }
            5 -> {
                p.reset(); p.moveTo(-.44f * w, -.55f); p.cubicTo(-.46f * w, top - .12f, .46f * w, top - .12f, .44f * w, -.55f); p.lineTo(.3f, -.66f); p.lineTo(-.3f, -.66f); p.close()
                c.drawPath(p, fill); c.drawPath(p, out)
            }
            6 -> { c.drawLine(0f, top + .02f, .06f, top - .2f, out); fill.color = INK; c.drawCircle(.06f, top - .24f, .05f, fill) }
            7 -> {
                p.reset(); p.moveTo(-.44f * w, -.5f); p.cubicTo(-.48f * w, top - .15f, .48f * w, top - .15f, .44f * w, -.5f); p.quadTo(.1f, -.8f, -.44f * w, -.5f); p.close()
                c.drawPath(p, fill); c.drawPath(p, out)
            }
        }
        // eyes
        val ey = -.6f; val ex = .15f * w; val er = .1f
        val white = tone(0.94f, max(light, 0.5f), 0)
        for (sx in intArrayOf(-1, 1)) {
            val cx = sx * ex
            if (blink && f.eyes != 3) { rect.set(cx - er, ey - er * .5f, cx + er, ey + er * .6f); p.reset(); p.addArc(rect, 20f, 140f); c.drawPath(p, thin); continue }
            when (f.eyes) {
                0 -> {
                    fill.color = white; c.drawCircle(cx, ey, er, fill); c.drawCircle(cx, ey, er, thin)
                    fill.color = INK; c.drawCircle(cx + look * er * .45f, ey + .01f, er * .45f, fill)
                    fill.color = Color.WHITE; c.drawCircle(cx + look * er * .45f - er * .15f, ey - er * .15f, er * .12f, fill)
                }
                1 -> {
                    fill.color = white; c.drawCircle(cx, ey, er, fill); fill.color = INK; c.drawCircle(cx + look * er * .4f, ey + er * .25f, er * .42f, fill)
                    rect.set(cx - er, ey - er, cx + er, ey + er); p.reset(); p.addArc(rect, 180f, 180f); p.close()
                    fill.color = tone(f.skin * .8f, light, tint); c.drawPath(p, fill); c.drawPath(p, thin); c.drawCircle(cx, ey, er, thin)
                }
                2 -> { fill.color = INK; rect.set(cx - er * .35f + look * .02f, ey - er * .6f, cx + er * .35f + look * .02f, ey + er * .6f); c.drawOval(rect, fill) }
                3 -> {
                    fill.color = INK; rect.set(cx - er * 1.5f, ey - er * .8f, cx + er * 1.5f, ey + er * .9f); c.drawRoundRect(rect, .05f, .05f, fill)
                    if (sx == 1) c.drawLine(-ex + er * 1.4f, ey - er * .5f, ex - er * 1.4f, ey - er * .5f, thin)
                }
                else -> {
                    rect.set(cx - er * 1.05f, ey - er * 1.3f, cx + er * 1.05f, ey + er * 1.1f); fill.color = white; c.drawOval(rect, fill); c.drawOval(rect, thin)
                    fill.color = INK; c.drawCircle(cx + look * er * .5f, ey, er * .22f, fill)
                }
            }
        }
        // brows
        val by = ey - .17f
        if (f.brow != 0) for (sx in intArrayOf(-1, 1)) when (f.brow) {
            1 -> { if (f.mean) out.strokeWidth = sw * 1.6f; c.drawLine(sx * (ex - .1f), by + .07f, sx * (ex + .09f), by - .03f, out); out.strokeWidth = sw }
            2 -> c.drawLine(sx * (ex - .09f), by - .03f, sx * (ex + .09f), by + .04f, out)
            else -> { rect.set(sx * ex - .1f, by - .03f, sx * ex + .1f, by + .08f); p.reset(); p.addArc(rect, 200f, 140f); c.drawPath(p, out) }
        }
        // nose, cheeks
        if (f.nose == 1) { fill.color = INK; c.drawCircle(0f, -.47f, .03f, fill) }
        else if (f.nose == 2) { p.reset(); p.moveTo(.01f, -.55f); p.quadTo(.09f, -.44f, 0f, -.43f); c.drawPath(p, thin) }
        if (f.cheek) { fill.color = Color.argb(45, 0, 0, 0); c.drawCircle(-.27f * w, -.42f, .05f, fill); c.drawCircle(.27f * w, -.42f, .05f, fill) }
        // mouth (opens with the band)
        val my = -.34f; val mw = .15f; val o = .25f + .75f * open
        when (f.mouth) {
            0 -> {
                p.reset(); p.moveTo(-mw, my); p.quadTo(0f, my + .02f, mw, my); p.quadTo(mw * .9f, my + .16f * o, 0f, my + .17f * o); p.quadTo(-mw * .9f, my + .16f * o, -mw, my); p.close()
                fill.color = INK; c.drawPath(p, fill); fill.color = tone(.92f, max(light, .5f), 0); c.drawRect(-mw * .8f, my + .005f, mw * .8f, my + .04f * o, fill)
            }
            1 -> { rect.set(-mw, my - .02f, mw, my + .14f); p.reset(); p.addArc(rect, 200f, 140f); c.drawPath(p, thin) }
            2 -> {
                fill.color = INK; rect.set(-mw * .6f, my - .03f, mw * .6f, my + .05f + .14f * o); c.drawOval(rect, fill)
                fill.color = tone(.47f, light, tint); rect.set(-mw * .35f, my + .02f + .08f * o, mw * .35f, my + .05f + .13f * o); c.drawOval(rect, fill)
            }
            3 -> { p.reset(); p.moveTo(-mw * .8f, my + .03f); p.quadTo(mw * .2f, my + .07f, mw, my - .03f); c.drawPath(p, thin) }
            4 -> {
                rect.set(-mw, my - .02f, mw, my + .03f + .07f * o); fill.color = tone(.92f, max(light, .5f), 0)
                c.drawRoundRect(rect, .03f, .03f, fill); c.drawRoundRect(rect, .03f, .03f, thin)
                c.drawLine(-mw, my + .005f + .035f * o, mw, my + .005f + .035f * o, thin)
                for (i in 1..4) c.drawLine(-mw + i * mw * .4f, my - .02f, -mw + i * mw * .4f, my + .03f + .07f * o, thin)
            }
            else -> { rect.set(-mw * .7f, my - .08f - .02f * o, mw * .7f, my + .04f + .04f * o); p.reset(); p.addArc(rect, 20f, 140f); c.drawPath(p, thin) }
        }
        c.restore()
    }

    companion object { val INK = Color.rgb(8, 8, 10) }
}
