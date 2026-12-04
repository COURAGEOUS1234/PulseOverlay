package com.pulse.overlay

import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathDashPathEffect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.random.Random

/** Clock looks, one per family of visualiser themes. */
enum class ClockLook(val label: String) {
    NEON("Neon glow"), GLASS("Glass"), LIQUID("Liquid obsidian"), CHROME("Chrome"), GRAIN("Salt grains"),
    HUD("Terrain HUD"), TRAIL("Light trails"), LINE("Line drawing"), TURING("Turing"), MAZE("Labyrinth"),
    DOODLE("Doodle"), INK("Ink"), CRYSTAL("Crystal glass");

    companion object {
        fun forStyle(s: VizStyle) = when (s) {
            VizStyle.BARS, VizStyle.MIRROR, VizStyle.WAVE, VizStyle.RING -> NEON
            VizStyle.GLASS -> GLASS
            VizStyle.MATTER, VizStyle.OBSIDIAN -> LIQUID
            VizStyle.CHROME -> CHROME
            VizStyle.SALT -> GRAIN
            VizStyle.TERRAIN -> HUD
            VizStyle.STREAKS -> TRAIL
            VizStyle.SHAPES -> LINE
            VizStyle.TURING -> TURING
            VizStyle.LABYRINTH -> MAZE
            VizStyle.DOODLE -> DOODLE
            VizStyle.CROWD -> INK
            VizStyle.CONTOUR -> HUD
            VizStyle.TIKI -> DOODLE
            VizStyle.MELODY -> NEON
        }
    }
}

class ClockSettings {
    var look = ClockLook.CRYSTAL.ordinal   // -1 = match the visualiser theme, else ClockLook ordinal
    var h24 = true
    var seconds = false
    var date = true
    var sizeDp = 84f
    var pulse = 1f            // how much the clock breathes with the beat
}

/**
 * Draws the time (and date) in a style that rhymes with the selected visualiser theme: neon glow for
 * the bar themes, frosted glass, glossy black liquid, polished chrome with an oil-film edge, dotted
 * salt grains, a bracketed terrain HUD, light trails, single-line drawing, orange Turing with spots,
 * concentric labyrinth outlines, wobbly doodle letters and inked greyscale with a drop shadow.
 * Colours come from the visualiser's current palette; the whole clock breathes with the beat.
 */
class ClockRenderer(private val density: Float) {
    var set = ClockSettings()

    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path(); private val tmp = Path()
    private val m = Matrix(); private val r = RectF()
    private val spots = Random(4).let { rn -> FloatArray(120) { rn.nextFloat() } }
    private val timeFmt24 = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val timeFmt12 = SimpleDateFormat("h:mm", Locale.getDefault())
    private val secFmt = SimpleDateFormat(":ss", Locale.getDefault())
    private val dateFmt = SimpleDateFormat("EEE d MMMM", Locale.getDefault())

    private fun face(l: ClockLook): Typeface = when (l) {
        ClockLook.NEON, ClockLook.TRAIL -> Typeface.create("sans-serif-thin", Typeface.NORMAL)
        ClockLook.LINE, ClockLook.GLASS -> Typeface.create("sans-serif-light", Typeface.NORMAL)
        ClockLook.HUD -> Typeface.MONOSPACE
        else -> Typeface.create("sans-serif-black", Typeface.NORMAL)
    }

    private var crystal: CrystalGlyphs? = null
    private var crystalFailed = false

    /** Draws centred on (cx, cy = time baseline centre). */
    fun draw(canvas: Canvas, cx: Float, cy: Float, style: VizStyle, level: Float, beat: Float, colorAt: (Float) -> Int, mono: Boolean,
             bands: FloatArray = FloatArray(0), dt: Float = 0.016f) {
        val s = set
        var look = if (s.look in ClockLook.entries.indices) ClockLook.entries[s.look] else ClockLook.forStyle(style)
        val now = Date()
        val t = (if (s.h24) timeFmt24 else timeFmt12).format(now) + if (s.seconds) secFmt.format(now) else ""
        if (look == ClockLook.CRYSTAL) {
            if (android.os.Build.VERSION.SDK_INT >= 33 && canvas.isHardwareAccelerated && !crystalFailed) {
                try {
                    val cr = crystal ?: CrystalGlyphs(density).also { crystal = it }
                    canvas.save(); val sc = 1f + beat * 0.04f * s.pulse; canvas.scale(sc, sc, cx, cy)
                    cr.draw(canvas, t, cx, cy, s.sizeDp * density, level, beat, bands, colorAt, mono, dt)
                    if (s.date) drawDate(canvas, cx, cy + s.sizeDp * density * 0.78f, s.sizeDp * density, now, Color.rgb(190, 215, 255))
                    canvas.restore(); return
                } catch (e: RuntimeException) { crystalFailed = true; canvas.restore() }
            }
            look = ClockLook.GLASS
        }
        val size = s.sizeDp * density
        val col = { u: Float -> if (mono) Color.WHITE else colorAt(u) }
        text.typeface = face(look); text.textSize = size; text.textAlign = Paint.Align.LEFT
        text.letterSpacing = if (look == ClockLook.HUD) 0.05f else 0.02f
        val tw = text.measureText(t)
        val x0 = cx - tw / 2f
        val y0 = cy + size * 0.36f

        canvas.save()
        val sc = 1f + beat * 0.05f * s.pulse
        canvas.scale(sc, sc, cx, cy)
        // build glyph path (per character for the doodle look, so letters can wobble)
        path.reset()
        if (look == ClockLook.DOODLE) {
            var x = x0
            for ((i, ch) in t.withIndex()) {
                val str = ch.toString()
                tmp.reset(); text.getTextPath(str, 0, 1, x, y0, tmp)
                val adv = text.measureText(str)
                m.setRotate(if (i % 2 == 0) -5f else 4f, x + adv / 2, y0 - size * 0.35f); tmp.transform(m)
                path.addPath(tmp); x += adv
            }
        } else text.getTextPath(t, 0, t.length, x0, y0, path)

        val grad = LinearGradient(x0, 0f, x0 + tw, 0f, intArrayOf(col(0f), col(0.33f), col(0.66f), col(1f)), null, Shader.TileMode.CLAMP)
        p.reset(); p.isAntiAlias = true
        val d = density
        when (look) {
            ClockLook.NEON -> {
                p.shader = grad; p.maskFilter = BlurMaskFilter((10f + 14f * level) * d, BlurMaskFilter.Blur.NORMAL)
                p.alpha = 200; canvas.drawPath(path, p)
                p.maskFilter = null; p.alpha = 255; canvas.drawPath(path, p)
            }
            ClockLook.GLASS -> {
                p.color = Color.argb(46, 255, 255, 255); canvas.drawPath(path, p)
                canvas.save(); canvas.clipPath(path)
                p.shader = LinearGradient(0f, y0 - size, 0f, y0 - size * 0.35f, Color.argb(120, 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP)
                canvas.drawRect(x0 - 10, y0 - size * 1.1f, x0 + tw + 10, y0, p); canvas.restore()
                p.shader = grad; p.style = Paint.Style.STROKE; p.strokeWidth = 1.6f * d; canvas.drawPath(path, p)
            }
            ClockLook.LIQUID -> {
                p.color = Color.rgb(8, 8, 12); canvas.drawPath(path, p)
                canvas.save(); canvas.clipPath(path)
                p.shader = LinearGradient(0f, y0 - size * 0.8f, 0f, y0 - size * 0.45f, Color.argb(150, 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP)
                canvas.drawRect(x0, y0 - size, x0 + tw, y0, p); canvas.restore()
                p.shader = grad; p.style = Paint.Style.STROKE; p.strokeWidth = 2.4f * d
                p.maskFilter = BlurMaskFilter(3f * d, BlurMaskFilter.Blur.SOLID); canvas.drawPath(path, p)
            }
            ClockLook.CHROME -> {
                p.style = Paint.Style.STROKE; p.strokeWidth = 5f * d; p.strokeJoin = Paint.Join.ROUND
                p.shader = LinearGradient(x0, 0f, x0 + tw, 0f, if (mono) intArrayOf(Color.LTGRAY, Color.GRAY) else intArrayOf(Color.rgb(220, 40, 230), Color.rgb(255, 80, 140), Color.rgb(255, 150, 60), Color.rgb(150, 80, 255)), null, Shader.TileMode.CLAMP)
                p.alpha = 150; canvas.drawPath(path, p)
                p.alpha = 255; p.strokeWidth = 2.6f * d; p.shader = null; p.color = Color.rgb(20, 20, 24); canvas.drawPath(path, p)
                p.style = Paint.Style.FILL
                p.shader = LinearGradient(0f, y0 - size * 0.75f, 0f, y0, intArrayOf(Color.rgb(250, 250, 252), Color.rgb(150, 150, 156), Color.rgb(40, 40, 46), Color.rgb(215, 215, 220), Color.rgb(110, 110, 118)), floatArrayOf(0f, 0.38f, 0.5f, 0.66f, 1f), Shader.TileMode.CLAMP)
                canvas.drawPath(path, p)
            }
            ClockLook.GRAIN -> {
                val dot = Path().apply { addCircle(0f, 0f, 1.7f * d, Path.Direction.CW) }
                p.shader = grad; p.alpha = 40; canvas.drawPath(path, p); p.alpha = 255
                p.style = Paint.Style.STROKE; p.pathEffect = PathDashPathEffect(dot, 4.6f * d, 0f, PathDashPathEffect.Style.TRANSLATE)
                canvas.drawPath(path, p)
            }
            ClockLook.HUD -> {
                val c = col(0.5f)
                p.color = c; canvas.drawPath(path, p)
                p.color = Color.BLACK; p.alpha = 150                               // scan lines
                canvas.save(); canvas.clipPath(path)
                var yy = y0 - size; while (yy < y0 + 4) { canvas.drawRect(x0, yy, x0 + tw, yy + 1.2f * d, p); yy += 3.6f * d }
                canvas.restore()
                p.color = c; p.alpha = 200; p.style = Paint.Style.STROKE; p.strokeWidth = 1.5f * d
                val pad = 10f * d; r.set(x0 - pad, y0 - size * 0.85f, x0 + tw + pad, y0 + pad * 0.6f); val k = 14f * d
                canvas.drawLine(r.left, r.top, r.left + k, r.top, p); canvas.drawLine(r.left, r.top, r.left, r.top + k, p)
                canvas.drawLine(r.right, r.bottom, r.right - k, r.bottom, p); canvas.drawLine(r.right, r.bottom, r.right, r.bottom - k, p)
                p.style = Paint.Style.FILL; p.textSize = 10f * d; p.typeface = Typeface.MONOSPACE
                canvas.drawText("SYS.TIME  LVL ${(level * 100).toInt().toString().padStart(3, '0')}", r.left, r.top - 5f * d, p)
            }
            ClockLook.CRYSTAL -> {}   // drawn by CrystalGlyphs (falls back to GLASS before reaching here)
            ClockLook.TRAIL -> {
                p.shader = grad
                for (k in 4 downTo 1) {
                    p.alpha = 30 + (4 - k) * 18
                    canvas.save(); canvas.translate(-k * (5f + 18f * beat) * d, 0f); canvas.drawPath(path, p); canvas.restore()
                }
                p.alpha = 255; p.maskFilter = BlurMaskFilter(6f * d, BlurMaskFilter.Blur.SOLID); canvas.drawPath(path, p)
            }
            ClockLook.LINE -> {
                p.shader = grad; p.style = Paint.Style.STROKE; p.strokeWidth = 2.6f * d
                p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
                p.pathEffect = DashPathEffect(floatArrayOf(size * 4f * (0.55f + 0.45f * (1f - beat)), size * 0.3f), 0f)
                canvas.drawPath(path, p)
            }
            ClockLook.TURING -> {
                val orange = if (mono) Color.LTGRAY else Color.rgb(236, 112, 22)
                p.style = Paint.Style.STROKE; p.strokeWidth = 4f * d; p.color = Color.rgb(16, 8, 4); p.strokeJoin = Paint.Join.ROUND
                canvas.drawPath(path, p)
                p.style = Paint.Style.FILL; p.color = orange; canvas.drawPath(path, p)
                canvas.save(); canvas.clipPath(path); p.color = Color.rgb(16, 8, 4)
                for (i in 0 until 60) canvas.drawCircle(x0 + spots[i] * tw, y0 - spots[i + 60] * size * 0.8f, (1.4f + spots[(i + 7) % 120] * 2.6f) * d, p)
                canvas.restore()
            }
            ClockLook.MAZE -> {
                p.style = Paint.Style.STROKE; p.strokeJoin = Paint.Join.ROUND
                p.color = Color.WHITE; p.strokeWidth = 13f * d; canvas.drawPath(path, p)
                p.color = Color.BLACK; p.strokeWidth = 7.5f * d; canvas.drawPath(path, p)
                p.style = Paint.Style.FILL; p.color = if (mono) Color.WHITE else Color.rgb(242, 242, 238); canvas.drawPath(path, p)
            }
            ClockLook.DOODLE -> {
                p.color = if (mono) Color.rgb(150, 150, 156) else Color.rgb(30, 144, 255); canvas.drawPath(path, p)
                canvas.save(); canvas.clipPath(path)
                p.color = Color.argb(120, 255, 255, 255); p.style = Paint.Style.STROKE; p.strokeWidth = 3f * d; p.strokeCap = Paint.Cap.ROUND
                canvas.translate(-3f * d, -4f * d); canvas.drawPath(path, p); canvas.restore()
                p.color = Color.rgb(10, 10, 12); p.strokeWidth = 4.5f * d; p.strokeJoin = Paint.Join.ROUND; canvas.drawPath(path, p)
            }
            ClockLook.INK -> {
                p.color = Color.argb(170, 0, 0, 0)
                canvas.save(); canvas.translate(3.5f * d, 4f * d); canvas.drawPath(path, p); canvas.restore()
                p.color = CartoonKit.grey(0.55f + 0.3f * level); canvas.drawPath(path, p)
                p.style = Paint.Style.STROKE; p.strokeWidth = 3.5f * d; p.strokeJoin = Paint.Join.ROUND; p.color = Color.rgb(8, 8, 10)
                canvas.drawPath(path, p)
            }
        }
        // date line in a quieter version of the same look (handled by drawDate for crystal)
        if (s.date) {
            text.textSize = size * 0.2f; text.letterSpacing = 0.12f
            text.typeface = if (look == ClockLook.HUD) Typeface.MONOSPACE else Typeface.create("sans-serif-medium", Typeface.NORMAL)
            text.textAlign = Paint.Align.CENTER
            text.color = when (look) {
                ClockLook.TURING -> if (mono) Color.LTGRAY else Color.rgb(236, 112, 22)
                ClockLook.CHROME, ClockLook.INK, ClockLook.MAZE -> Color.rgb(200, 200, 204)
                ClockLook.DOODLE -> if (mono) Color.LTGRAY else Color.rgb(110, 190, 255)
                else -> col(0.5f)
            }
            text.alpha = 220
            val label = dateFmt.format(now).let { if (look == ClockLook.HUD) it.uppercase(Locale.getDefault()) else it }
            canvas.drawText(label, cx, y0 + size * 0.42f, text)
            text.alpha = 255
        }
        canvas.restore()
    }

    private fun drawDate(canvas: Canvas, cx: Float, y: Float, size: Float, now: Date, colour: Int) {
        text.textSize = size * 0.2f; text.letterSpacing = 0.14f; text.textAlign = Paint.Align.CENTER
        text.typeface = Typeface.create("sans-serif-light", Typeface.NORMAL); text.color = colour; text.alpha = 210
        text.setShadowLayer(8f * density, 0f, 0f, Color.argb(160, 90, 150, 255))
        canvas.drawText(dateFmt.format(now), cx, y, text)
        text.clearShadowLayer(); text.alpha = 255
    }
}
