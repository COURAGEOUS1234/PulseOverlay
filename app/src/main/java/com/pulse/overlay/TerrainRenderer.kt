package com.pulse.overlay

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/** Live values shown by the terrain HUD (all real measurements, nothing decorative). */
class TerrainReadouts {
    var inputDb = -120f
    var peakHz = 0f
    var bpm = 0f
    var level = 0f
    var beat = 0f
    var stereo = true
}

/**
 * "Spectral terrain": the last ~2 s of the spectrum as a point-cloud landscape in perspective.
 * Each new spectrum row enters at the front and recedes into the distance, so sustained notes
 * become ridges and drops become peaks. Points thicken down each slope (snow-dust look) and are
 * brighter where higher, fading into the distance. Optional monospace HUD: live level, peak
 * frequency, tempo, a level-history trace, a mini spectrum and axis ticks.
 */
class TerrainRenderer(private val density: Float) {

    var detail = 1f      // 0.5 … 2 → columns/rows of the grid
    var hud = true

    private var cols = 0
    private var rows = 0
    private var hist = Array(0) { FloatArray(0) }
    private var head = 0
    private var acc = 0f
    private var jitter = FloatArray(0)
    private val levelHist = FloatArray(120)
    private var levelHead = 0
    private var levelAcc = 0f

    private val buckets = 5
    private var pts = Array(buckets) { FloatArray(0) }
    private val ptN = IntArray(buckets)
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE }
    private var dust = FloatArray(0)

    private fun ensureGrid() {
        val c = (170 * detail).toInt().coerceIn(60, 320)
        val r = (56 * detail).toInt().coerceIn(20, 110)
        if (c == cols && r == rows) return
        cols = c; rows = r
        hist = Array(rows) { FloatArray(cols) }
        head = 0
        val rnd = Random(5)
        jitter = FloatArray(rows * cols * 2) { rnd.nextFloat() - 0.5f }
        val cap = rows * cols * 11 / buckets + 2000
        pts = Array(buckets) { FloatArray(cap * 2) }
        dust = FloatArray(700 * 2) { rnd.nextFloat() }
    }

    fun draw(
        canvas: Canvas, w: Int, h: Int, dt: Float, shown: FloatArray, sizeFraction: Float,
        colorAt: (Float) -> Int, mono: Boolean, ro: TerrainReadouts,
    ) {
        if (w == 0 || h == 0 || shown.isEmpty()) return
        ensureGrid()
        val wf = w.toFloat()
        val hf = h.toFloat()

        // Push a new front row ~24×/s (resampled from the bands).
        acc += dt
        while (acc >= ROW_SEC) {
            acc -= ROW_SEC
            head = (head + 1) % rows
            val row = hist[head]
            val m = shown.size
            for (c in 0 until cols) {
                val pos = c * (m - 1f) / (cols - 1f)
                val i = pos.toInt().coerceAtMost(m - 2)
                row[c] = (shown[i] + (shown[i + 1] - shown[i]) * (pos - i)).coerceIn(0f, 1.1f)
            }
        }
        levelAcc += dt
        if (levelAcc >= 0.033f) { levelAcc = 0f; levelHead = (levelHead + 1) % levelHist.size; levelHist[levelHead] = ro.level }

        val regionH = min(hf * 0.95f, hf * sizeFraction * 1.7f + 40f * density)
        val y0 = hf - regionH * 0.10f        // front baseline
        val yb = hf - regionH * 0.60f        // back baseline
        val amp = regionH * 0.55f

        // ---- point cloud, back to front
        ptN.fill(0)
        val dotPx = max(1f, 0.95f * density)
        for (k in rows - 1 downTo 0) {
            val row = hist[(head - k + rows) % rows]
            val z = k / (rows - 1f)                          // 0 front … 1 back
            val s = 1f / (1f + 1.3f * z)                     // perspective scale
            val pn = (1f - s) / (1f - 1f / 2.3f)             // 0 … 1 depth for placement
            val base = y0 + (yb - y0) * pn
            val fadeDepth = 1f - pn * 0.6f
            val halfW = wf * 0.52f * s
            for (c in 0 until cols) {
                val v = row[c]
                val u = c / (cols - 1f) - 0.5f
                val ji = (k * cols + c) * 2
                val x = wf * 0.5f + u * 2f * halfW + jitter[ji] * (2f * halfW / cols)
                val top = base - v * amp * s
                val bright = ((v * 1.3f + 0.12f) * fadeDepth).coerceIn(0f, 1f)
                add(x, top + jitter[ji + 1] * 2f, bright)
                // dust down the slope: more points on taller ground
                val extra = (v * 9f).toInt()
                for (e in 1..extra) {
                    val q = e / (extra + 1f)
                    val f = q * q * kotlin.math.sqrt(q) + jitter[(ji + e * 7) % jitter.size] * 0.1f // denser near the crest
                    val ex = x + jitter[(ji + e * 13) % jitter.size] * (2f * halfW / cols) * 2f
                    add(ex, top + (base - top) * f, bright * (1f - f * 0.7f))
                }
            }
        }
        // Speckled floor in front of the terrain.
        for (i in 0 until dust.size / 2) {
            val x = dust[2 * i] * wf
            val y = y0 + dust[2 * i + 1] * (hf - y0)
            add(x, y, 0.18f * (1f - dust[2 * i + 1]))
        }
        dot.strokeWidth = dotPx
        for (b in 0 until buckets) {
            if (ptN[b] == 0) continue
            val br = (b + 1f) / buckets
            val c = if (mono) Color.WHITE else lightened(colorAt(br), 0.35f)
            dot.color = c
            dot.alpha = (30 + 225 * br * br).toInt()
            canvas.drawPoints(pts[b], 0, ptN[b], dot)
        }

        if (hud) drawHud(canvas, wf, hf, regionH, y0, ro, shown, mono, colorAt)
    }

    private fun add(x: Float, y: Float, bright: Float) {
        val b = (bright * buckets).toInt().coerceIn(0, buckets - 1)
        val arr = pts[b]
        val n = ptN[b]
        if (n + 2 > arr.size) return
        arr[n] = x; arr[n + 1] = y
        ptN[b] = n + 2
    }

    private fun drawHud(
        canvas: Canvas, w: Float, h: Float, regionH: Float, y0: Float, ro: TerrainReadouts,
        shown: FloatArray, mono: Boolean, colorAt: (Float) -> Int,
    ) {
        val top = h - regionH
        val pad = 12f * density
        val ink = if (mono) Color.WHITE else lightened(colorAt(0.5f), 0.7f)
        text.color = ink
        text.alpha = 190
        text.textSize = 10f * density
        val lh = text.textSize * 1.35f

        // Top-left: live readouts.
        val left = listOf(
            "PULSE//SPECTRAL",
            "IN  %6.1f dBFS".format(ro.inputDb),
            "PK  %6.0f Hz".format(ro.peakHz),
            "BPM %6s".format(if (ro.bpm > 0f) "%.0f".format(ro.bpm) else "--"),
            "LVL %6.2f".format(ro.level),
        )
        left.forEachIndexed { i, s -> canvas.drawText(s, pad, top + pad + lh * (i + 1), text) }

        // Top-right: eight real band values.
        text.textAlign = Paint.Align.RIGHT
        for (i in 0 until 8) {
            val idx = (i * (shown.size - 1)) / 7
            canvas.drawText("B%03d %4.2f".format(idx, shown[idx]), w - pad, top + pad + lh * (i + 1), text)
        }
        text.textAlign = Paint.Align.LEFT

        // Beat marker.
        if (ro.beat > 0.05f) {
            line.color = ink; line.alpha = (220 * ro.beat).toInt(); line.strokeWidth = 2f * density
            canvas.drawLine(pad, top + pad + lh * 6.2f, pad + 60f * density * ro.beat, top + pad + lh * 6.2f, line)
        }

        // Axis ticks under the terrain (L / R when stereo).
        line.color = ink; line.alpha = 110; line.strokeWidth = max(1f, 0.8f * density)
        val axisY = y0 + 6f * density
        val x0 = w * 0.5f - w * 0.52f
        val x1 = w * 0.5f + w * 0.52f
        canvas.drawLine(max(pad, x0), axisY, min(w - pad, x1), axisY, line)
        for (t in 0..20) {
            val x = x0 + (x1 - x0) * t / 20f
            if (x < pad || x > w - pad) continue
            canvas.drawLine(x, axisY, x, axisY + (if (t % 5 == 0) 6f else 3f) * density, line)
        }
        if (ro.stereo) {
            canvas.drawText("L", pad, axisY + 16f * density, text)
            text.textAlign = Paint.Align.RIGHT
            canvas.drawText("R", w - pad, axisY + 16f * density, text)
            text.textAlign = Paint.Align.LEFT
        }

        // Bottom-left: level history trace (dotted).
        val chartW = w * 0.34f
        val cy = h - pad
        val chartH = min(regionH * 0.12f, cy - (axisY + 22f * density)).coerceAtLeast(8f * density)
        dot.color = ink
        dot.alpha = 150
        dot.strokeWidth = max(1f, density)
        val n = levelHist.size
        for (i in 0 until n) {
            val v = levelHist[(levelHead + 1 + i) % n]
            canvas.drawPoint(pad + chartW * i / (n - 1f), cy - v * chartH, dot)
        }
        // Bottom-right: mini spectrum as stippled columns.
        val bx = w - pad - chartW
        val bars = 40
        for (i in 0 until bars) {
            val v = shown[(i * (shown.size - 1)) / (bars - 1)]
            val x = bx + chartW * i / (bars - 1f)
            var y = cy
            while (y > cy - v * chartH) { canvas.drawPoint(x, y, dot); y -= 2.5f * density }
        }
    }

    private fun lightened(c: Int, f: Float) = Color.rgb(
        (Color.red(c) + (255 - Color.red(c)) * f).toInt(),
        (Color.green(c) + (255 - Color.green(c)) * f).toInt(),
        (Color.blue(c) + (255 - Color.blue(c)) * f).toInt(),
    )

    companion object {
        private const val ROW_SEC = 1f / 24f
    }
}
