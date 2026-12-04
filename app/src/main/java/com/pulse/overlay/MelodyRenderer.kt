package com.pulse.overlay

import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class MelodySettings {
    var trail = 4f            // seconds of melody kept on screen
    var glide = 0.5f          // 0 = jumps instantly between notes … 1 = slow glide
    var snap = false          // lock the line to exact semitones
    var autoRange = true      // fit the vertical range to the recent melody; off = fixed C3…C6
    var thicknessDp = 3f
    var glow = 1f
    var colourMode = 0        // 0 = each note its own colour · 1 = palette / album · 2 = white
    var showBass = true       // second, deeper ribbon for the bass line
    var showNames = true      // note names at the head and on new notes
    var showChroma = true     // 12-note strip (which notes are sounding)
    var guides = true         // faint lines at each C, like a stave
    var sensitivity = 0.5f    // 0 = only clear notes … 1 = shows uncertain ones too
    var range = 0             // 0 vocals & lead · 1 high lead / whistles / synths · 2 low (baritone, guitar)
    var area = 0.45f          // theme: share of the screen height
    // overlay layer (drawn over any theme)
    var layer = false
    var layerPos = 0          // 0 bottom · 1 middle · 2 top
    var layerHeight = 0.28f
    var layerOpacity = 0.85f
    var tint = 0f             // how much every theme's colours follow the current note
}

/**
 * Draws the melody as a glowing, scrolling line — a live stave: newest notes at the head on the right,
 * history trailing left over [MelodySettings.trail] seconds. Height follows pitch (auto-fitted to the
 * recent range, or fixed C3…C6), colour follows the note, thickness follows loudness and confidence;
 * gaps appear where no clear note sounds. A deeper ribbon carries the bass line, a 12-note strip shows
 * which notes are sounding (useful for dense music with no single lead), note names tag new notes.
 */
class MelodyRenderer(private val density: Float) {
    var set = MelodySettings()

    private class Sample(val t: Long, val pitch: Float, val conf: Float, val level: Float, val note: Int, val bass: Float, val bassConf: Float)
    private val hist = ArrayDeque<Sample>()
    private var lastSnapT = 0L
    private var smooth = Float.NaN
    private var smoothBass = Float.NaN
    private var lo = 55f; private var hi = 79f        // displayed MIDI range
    private var lastNote = -1
    private val tags = ArrayList<FloatArray>()        // x-time(ns as float offset), y-pitch, note, born

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val glowP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); textAlign = Paint.Align.CENTER }
    private val path = Path()
    private val hsv = floatArrayOf(0f, 0.75f, 1f)

    fun noteColour(note: Int, colorAt: (Float) -> Int, mono: Boolean): Int {
        if (note < 0) return Color.WHITE
        return when {
            mono || set.colourMode == 2 -> Color.rgb(240, 240, 236)
            set.colourMode == 1 -> colorAt(note / 11f)
            else -> { hsv[0] = note * 30f; Color.HSVToColor(hsv) }   // C red → … → B magenta
        }
    }

    /** Draws into the rectangle (left, top, right, bottom). */
    fun draw(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float, dt: Float,
             tracker: MelodyTracker, level: Float, colorAt: (Float) -> Int, mono: Boolean) {
        val s = set
        val snap = tracker.snapshot
        val now = System.nanoTime()
        // record one sample per analysis frame
        if (snap.tNanos != lastSnapT) {
            lastSnapT = snap.tNanos
            val k = 1f - exp(-dt / (0.01f + 0.25f * s.glide))
            smooth = when {
                snap.pitch.isNaN() -> Float.NaN
                smooth.isNaN() || abs(snap.pitch - smooth) > 7f -> snap.pitch   // a leap: jump, don't smear
                else -> smooth + (snap.pitch - smooth) * k
            }
            smoothBass = when {
                snap.bass.isNaN() -> Float.NaN
                smoothBass.isNaN() || abs(snap.bass - smoothBass) > 7f -> snap.bass
                else -> smoothBass + (snap.bass - smoothBass) * k
            }
            val p = if (s.snap && !smooth.isNaN()) smooth.roundToInt().toFloat() else smooth
            hist.addLast(Sample(now, p, snap.conf, level, snap.noteClass, smoothBass, snap.bassConf))
            if (!p.isNaN() && snap.conf > 0.25f) {
                val nn = ((p.roundToInt() % 12) + 12) % 12
                if (nn != lastNote) { lastNote = nn; tags += floatArrayOf((now / 1e6).toFloat(), p, nn.toFloat()) }
            } else if (p.isNaN()) lastNote = -1
        }
        val span = (s.trail.coerceIn(0.5f, 20f) * 1e9).toLong()
        while (hist.isNotEmpty() && now - hist.first().t > span) hist.removeFirst()
        tags.removeAll { (now / 1e6).toFloat() - it[0] > s.trail * 1000f }

        // vertical range
        if (s.autoRange) {
            var mn = Float.MAX_VALUE; var mx = -Float.MAX_VALUE
            for (h in hist) if (!h.pitch.isNaN()) { mn = min(mn, h.pitch); mx = max(mx, h.pitch) }
            if (mn <= mx) {
                val pad = max(3f, 12f - (mx - mn)) / 2f
                val tl = mn - pad; val th = mx + pad
                val a = min(1f, dt * 1.5f)
                lo += (tl - lo) * a; hi += (th - hi) * a
            }
        } else { lo = 48f; hi = 84f }
        val w = right - left; val h = bottom - top
        val padY = h * 0.12f
        fun yOf(p: Float) = bottom - padY - (p - lo) / max(1f, hi - lo) * (h - 2 * padY)
        val headX = right - w * 0.1f
        fun xOf(t: Long) = headX - (now - t).toFloat() / span * (headX - left)
        val d = density

        // stave guides at every C
        if (s.guides) {
            line.shader = null; line.strokeWidth = 1f * d; line.color = Color.argb(46, 255, 255, 255)
            text.textSize = 9f * d; text.color = Color.argb(110, 255, 255, 255); text.textAlign = Paint.Align.LEFT
            var c = (floor(lo / 12f) * 12f)
            while (c <= hi) {
                if (c >= lo) { val y = yOf(c); canvas.drawLine(left, y, right, y, line); canvas.drawText("C${(c / 12).toInt() - 1}", left + 4 * d, y - 3 * d, text) }
                c += 12f
            }
            text.textAlign = Paint.Align.CENTER
        }

        // bass ribbon (deeper, wider, quieter) mapped to the lower third
        if (s.showBass) drawRibbon(canvas, { it.bass }, { it.bassConf }, { p -> bottom - padY * 0.5f - ((p - 28f) / 36f).coerceIn(0f, 1f) * h * 0.3f },
            ::xOf, s.thicknessDp * 2.2f * d, 0.5f, colorAt, mono, bass = true)
        // the melody
        drawRibbon(canvas, { it.pitch }, { it.conf }, ::yOf, ::xOf, s.thicknessDp * d, 1f, colorAt, mono, bass = false)

        // note tags at each new note
        if (s.showNames) {
            text.textSize = 11f * d
            for (tg in tags) {
                val age = (now / 1e6).toFloat() - tg[0]
                val x = headX - age / (s.trail * 1000f) * (headX - left)
                if (x < left) continue
                val a = (1f - age / (s.trail * 1000f)).coerceIn(0f, 1f)
                text.color = CartoonKit.mix(Color.TRANSPARENT, noteColour(tg[2].toInt(), colorAt, mono), a)
                canvas.drawText(MelodyTracker.NAMES[tg[2].toInt()], x, yOf(tg[1]) - 10 * d, text)
            }
        }

        // the head: a glowing orb at the current note
        val last = hist.lastOrNull()
        if (last != null && !last.pitch.isNaN()) {
            val c = noteColour(((last.pitch.roundToInt() % 12) + 12) % 12, colorAt, mono)
            val y = yOf(last.pitch)
            val r = (6f + 10f * last.level + 6f * last.conf) * d
            fill.shader = RadialGradient(headX, y, r * 2.2f, intArrayOf(Color.WHITE, c, Color.TRANSPARENT), floatArrayOf(0f, 0.3f, 1f), Shader.TileMode.CLAMP)
            canvas.drawCircle(headX, y, r * 2.2f, fill); fill.shader = null
            if (s.showNames) {
                text.textSize = 15f * d; text.color = Color.WHITE
                val n = ((last.pitch.roundToInt() % 12) + 12) % 12
                canvas.drawText(MelodyTracker.NAMES[n] + ((last.pitch.roundToInt() / 12) - 1), headX, y - r * 2.4f, text)
            }
        }

        // 12-note strip: which notes are sounding (works even when no single line is clear)
        if (s.showChroma) {
            val ch = tracker.snapshot.chroma
            val cw = min(w * 0.5f, 240f * d); val cx0 = left + (w - cw) / 2f; val cy = bottom - 6f * d
            val step = cw / 12f
            for (i in 0 until 12) {
                val v = ch[i]
                val c = noteColour(i, colorAt, mono)
                fill.color = CartoonKit.mix(Color.argb(40, 255, 255, 255), c, v)
                val bh = (3f + 14f * v) * d
                canvas.drawRoundRect(cx0 + i * step + step * 0.2f, cy - bh, cx0 + (i + 1) * step - step * 0.2f, cy, 2f * d, 2f * d, fill)
            }
        }
    }

    private inline fun drawRibbon(
        canvas: Canvas, pitchOf: (Sample) -> Float, confOf: (Sample) -> Float, yOf: (Float) -> Float, xOf: (Long) -> Float,
        width: Float, alpha: Float, noinline colorAt: (Float) -> Int, mono: Boolean, bass: Boolean,
    ) {
        if (hist.size < 2) return
        // one path per voiced run; colour stops sampled along it
        var i = 0
        val arr = hist.toList()
        while (i < arr.size) {
            while (i < arr.size && (pitchOf(arr[i]).isNaN() || confOf(arr[i]) <= 0f)) i++
            if (i >= arr.size) break
            val start = i
            path.reset()
            var lv = 0f; var cf = 0f
            while (i < arr.size && !pitchOf(arr[i]).isNaN() && confOf(arr[i]) > 0f) {
                val x = xOf(arr[i].t); val y = yOf(pitchOf(arr[i]))
                if (i == start) path.moveTo(x, y) else path.lineTo(x, y)
                lv = max(lv, arr[i].level); cf = max(cf, confOf(arr[i])); i++
            }
            val end = i - 1
            if (end <= start) continue
            val stops = min(16, end - start + 1)
            val cols = IntArray(stops) {
                val sm = arr[start + (it * (end - start)) / max(1, stops - 1)]
                val p = pitchOf(sm)
                val n = ((p.roundToInt() % 12) + 12) % 12
                val base = noteColour(n, colorAt, mono)
                if (bass) CartoonKit.shade(base, 0.6f) else base
            }
            val x0 = xOf(arr[start].t); val x1 = xOf(arr[end].t)
            val grad = if (stops > 1 && x1 > x0 + 1f) LinearGradient(x0, 0f, x1, 0f, cols, null, Shader.TileMode.CLAMP) else null
            val wdt = width * (0.55f + 0.9f * lv) * (0.6f + 0.4f * cf)
            if (set.glow > 0f) {
                glowP.shader = grad; glowP.color = cols[0]; glowP.alpha = (110 * alpha * min(1f, set.glow)).toInt()
                glowP.strokeWidth = wdt * (2.5f + 2f * set.glow)
                glowP.maskFilter = BlurMaskFilter(wdt * (1.5f + set.glow * 2f), BlurMaskFilter.Blur.NORMAL)
                canvas.drawPath(path, glowP)
            }
            line.maskFilter = null; line.shader = grad; line.color = cols[0]; line.alpha = (255 * alpha).toInt(); line.strokeWidth = wdt
            canvas.drawPath(path, line)
            if (!bass) {
                line.shader = null; line.color = Color.WHITE; line.alpha = (170 * alpha).toInt(); line.strokeWidth = max(1f, wdt * 0.28f)
                canvas.drawPath(path, line)
            }
        }
    }
}
