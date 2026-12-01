package com.pulse.overlay

import android.graphics.Color
import android.graphics.Path
import kotlin.math.max
import kotlin.math.min

/** Small shared helpers for the hand-drawn themes (Doodle monsters, Ink crowd). */
internal object CartoonKit {
    /** Closed Catmull-Rom spline through the points (as cubic Béziers) — smooth hand-drawn outlines. */
    fun smoothClosed(xs: FloatArray, ys: FloatArray, into: Path = Path()): Path {
        val n = xs.size
        into.reset(); into.moveTo(xs[0], ys[0])
        for (i in 0 until n) {
            val i0 = (i - 1 + n) % n; val i2 = (i + 1) % n; val i3 = (i + 2) % n
            into.cubicTo(
                xs[i] + (xs[i2] - xs[i0]) / 6f, ys[i] + (ys[i2] - ys[i0]) / 6f,
                xs[i2] - (xs[i3] - xs[i]) / 6f, ys[i2] - (ys[i3] - ys[i]) / 6f,
                xs[i2], ys[i2],
            )
        }
        into.close(); return into
    }

    /** Band level at horizontal position u ∈ 0..1 (linear interpolation over the spectrum). */
    fun bandAt(shown: FloatArray, u: Float): Float {
        val n = shown.size
        if (n == 0) return 0f
        if (n == 1) return shown[0]
        val pos = u.coerceIn(0f, 1f) * (n - 1)
        val i = pos.toInt().coerceAtMost(n - 2); val f = pos - i
        return shown[i] * (1 - f) + shown[i + 1] * f
    }

    /** x position (0..1) of the loudest region, lightly smoothed over neighbours. */
    fun loudestU(shown: FloatArray): Float {
        var best = 0f; var bi = 0
        for (i in shown.indices) {
            val v = shown[i] + 0.5f * (shown.getOrElse(i - 1) { 0f } + shown.getOrElse(i + 1) { 0f })
            if (v > best) { best = v; bi = i }
        }
        return if (shown.size < 2) 0.5f else bi.toFloat() / (shown.size - 1)
    }

    fun peak(shown: FloatArray): Float { var p = 0f; for (v in shown) p = max(p, v); return p }

    fun grey(v: Float): Int { val c = (v.coerceIn(0f, 1f) * 255).toInt(); return Color.rgb(c, c, c) }

    fun shade(c: Int, k: Float): Int = Color.argb(
        Color.alpha(c),
        min(255, (Color.red(c) * k).toInt()), min(255, (Color.green(c) * k).toInt()), min(255, (Color.blue(c) * k).toInt()),
    )

    fun mix(a: Int, b: Int, t: Float): Int {
        val u = t.coerceIn(0f, 1f)
        return Color.argb(
            (Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * u).toInt(),
            (Color.red(a) + (Color.red(b) - Color.red(a)) * u).toInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * u).toInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * u).toInt(),
        )
    }

    fun luminance(c: Int) = (0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)) / 255f
}
