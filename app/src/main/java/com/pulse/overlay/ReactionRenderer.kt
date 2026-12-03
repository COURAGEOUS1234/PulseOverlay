package com.pulse.overlay

import android.annotation.TargetApi
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Settings shared by the two reaction-diffusion themes. Defaults differ per theme
 * (see [ReactionSettings.turing] / [ReactionSettings.labyrinth]).
 */
class ReactionSettings {
    var cellDp = 2.5f        // pattern scale: size of one simulation cell (bigger = fatter stripes)
    var character = 0.6f     // 0 = dots · 0.5 = dots + worms · 1 = labyrinth
    var lineWeight = 0.2f    // how thick the pattern lines are vs the ground
    var morph = 0.35f        // loud bands push the pattern toward worms / mazes
    var evolve = 1f          // how fast the pattern grows and rearranges while music plays
    var area = 0.45f         // share of the screen height the pattern can cover
    var reach = 1f           // how high the sound lifts the pattern
    var edge = 1f            // how much the top edge follows the pattern (0 = smooth hill line)
    var sharpness = 1f       // 1 = crisp printed edges · 0 = soft and blurry
    var gloss = 0.6f         // wet gel shine
    var lightDeg = 135f      // where the light comes from
    var rimShade = 0.6f      // ground darkens next to the lines
    var bubbles = 1f         // foam cells burst in on kicks
    var groundOpacity = 1f   // 0 = only the lines float over the screen
    var patternOpacity = 1f
    var ownColours = true    // use the theme's own palette instead of the app colour mode
    var invert = false       // swap pattern and ground colours
    var density = 1f         // features per area at the same scale (0.5 sparse … 3 packed)
    var align = 0f           // line direction: -1 vertical · 0 free · 1 horizontal
    var warp = 0f            // how far the lines bend and ripple (0 = still)
    var warpSize = 1f        // size of the ripples (small = tight wobble, large = broad sway)
    var warpSpeed = 1f       // how fast the ripples travel (only while music plays)

    companion object {
        fun turing() = ReactionSettings()
        fun labyrinth() = ReactionSettings().apply {
            cellDp = 3f; character = 1f; lineWeight = 0.55f; morph = 0.15f; evolve = 0.7f; area = 0.4f
            gloss = 0f; rimShade = 0f; bubbles = 0f; edge = 0.8f
        }
    }
}

/**
 * Gray–Scott reaction–diffusion grown along the bottom of the screen. Two chemicals are simulated
 * on a coarse grid; where "B" is high the pattern shows. Sound drives it three ways:
 *  - each column's band level sets how high the patterned material reaches (with an edge that
 *    follows the pattern itself, so the top is organic rather than bar-shaped);
 *  - loud bands nudge feed/kill toward worms/mazes ([ReactionSettings.morph]);
 *  - kicks seed rings of B that open into foam cells ([ReactionSettings.bubbles]).
 * The simulation only advances while there is sound, so it is frozen in silence.
 *
 * Rendering: B and the mask are written into a tiny bitmap (R = pattern, G = mask) and upscaled by an
 * AGSL shader (Android 13+) that thresholds against the local gradient for crisp anti-aliased edges
 * and adds bump-lit gloss. Older phones get a flat two-tone version through colour-matrix thresholds.
 */
class ReactionRenderer(private val density: Float, val turingLook: Boolean) {
    var set = if (turingLook) ReactionSettings.turing() else ReactionSettings.labyrinth()

    private var gw = 0; private var gh = 0
    private var a = FloatArray(0); private var b = FloatArray(0)
    private var a2 = FloatArray(0); private var b2 = FloatArray(0)
    private var fCol = FloatArray(0); private var kCol = FloatArray(0)
    private var env = FloatArray(0)
    private var px = IntArray(0)
    private var bmp: Bitmap? = null
    private var key = ""
    private var itAcc = 0f
    private var lastBeat = 0f
    private var warpT = 0f
    private var warpLevel = 0f
    private val rnd = Random(7)

    private val flatPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val shaderPaint = Paint()
    private val m = Matrix()
    private var shader: Any? = null
    private var shaderFailed = false

    private fun setup(w: Int, h: Int) {
        val cell = max(1.2f, set.cellDp) * density
        val nw = max(16, (w / cell).roundToInt())
        val nh = max(12, (h * set.area.coerceIn(0.1f, 1f) / cell).roundToInt())
        val k = "$nw:$nh"
        if (k == key) return
        key = k; gw = nw; gh = nh
        val n = gw * gh
        a = FloatArray(n) { 1f }; b = FloatArray(n); a2 = FloatArray(n); b2 = FloatArray(n)
        fCol = FloatArray(gw); kCol = FloatArray(gw); env = FloatArray(gw)
        px = IntArray(n)
        bmp?.recycle(); bmp = Bitmap.createBitmap(gw, gh, Bitmap.Config.ARGB_8888)
        // Seed patches everywhere and pre-grow so the pattern is already there the first time it shows.
        repeat(gw * gh / 260 + 8) { seedSquare(rnd.nextInt(gw), rnd.nextInt(gh), 2) }
        for (x in 0 until gw) { val (f, kk) = params(set.character); fCol[x] = f; kCol[x] = kk }
        repeat(700) { step() }
    }

    private fun seedSquare(cx: Int, cy: Int, r: Int) {
        for (y in cy - r..cy + r) for (x in cx - r..cx + r) {
            if (y < 0 || y >= gh) continue
            val i = y * gw + ((x % gw + gw) % gw); a[i] = 0.5f; b[i] = 0.9f
        }
    }

    private fun seedRing(cx: Float, cy: Float, r: Float) {
        val steps = (r * 8).toInt().coerceAtLeast(10)
        for (s in 0 until steps) {
            val t = s * 6.2832f / steps
            val x = (cx + cos(t) * r).roundToInt(); val y = (cy + sin(t) * r).roundToInt()
            if (y < 0 || y >= gh) continue
            val i = y * gw + ((x % gw + gw) % gw); a[i] = 0.4f; b[i] = 0.95f
        }
    }

    /** Feed/kill along spots (0) → dots+worms (0.5) → labyrinth (1). */
    private fun params(c: Float): Pair<Float, Float> {
        val t = c.coerceIn(0f, 1f)
        return if (t < 0.5f) {
            val u = t / 0.5f; Pair(0.0367f + (0.034f - 0.0367f) * u, 0.0649f + (0.0618f - 0.0649f) * u)
        } else {
            val u = (t - 0.5f) / 0.5f; Pair(0.034f + (0.029f - 0.034f) * u, 0.0618f + (0.057f - 0.0618f) * u)
        }
    }

    /** One explicit Gray–Scott step (Karl Sims' 3×3 Laplacian, dA = 1, dB = 0.5, dt = 1). */
    private fun step() {
        val w = gw; val h = gh
        val dScale = 1f / set.density.coerceIn(0.5f, 10f)       // smaller diffusion → tighter pattern
        val al = set.align.coerceIn(-1f, 1f) * 0.45f
        val wx = 0.2f * (1f + al); val wy = 0.2f * (1f - al); val wd = 0.05f
        val wc = 2f * wx + 2f * wy + 4f * wd
        val da = dScale; val db = 0.5f * dScale
        for (y in 0 until h) {
            val ym = if (y == 0) 0 else y - 1; val yp = if (y == h - 1) h - 1 else y + 1
            val r0 = ym * w; val r1 = y * w; val r2 = yp * w
            for (x in 0 until w) {
                val xm = if (x == 0) w - 1 else x - 1; val xp = if (x == w - 1) 0 else x + 1
                val i = r1 + x
                val av = a[i]; val bv = b[i]
                val la = -wc * av + wy * (a[r0 + x] + a[r2 + x]) + wx * (a[r1 + xm] + a[r1 + xp]) +
                    wd * (a[r0 + xm] + a[r0 + xp] + a[r2 + xm] + a[r2 + xp])
                val lb = -wc * bv + wy * (b[r0 + x] + b[r2 + x]) + wx * (b[r1 + xm] + b[r1 + xp]) +
                    wd * (b[r0 + xm] + b[r0 + xp] + b[r2 + xm] + b[r2 + xp])
                val abb = av * bv * bv
                val f = fCol[x]; val k = kCol[x]
                a2[i] = (av + da * la - abb + f * (1f - av)).coerceIn(0f, 1f)
                b2[i] = (bv + db * lb + abb - (k + f) * bv).coerceIn(0f, 1f)
            }
        }
        var t = a; a = a2; a2 = t
        t = b; b = b2; b2 = t
    }

    fun draw(
        canvas: Canvas, w: Int, h: Int, dt: Float, shown: FloatArray, level: Float, beat: Float,
        colorAt: (Float) -> Int, mono: Boolean,
    ) {
        if (w == 0 || h == 0 || shown.size < 2) return
        setup(w, h)
        val s = set
        val n = shown.size

        // Per-column band level, feed/kill and envelope height (in cells from the bottom).
        var peak = 0f
        for (x in 0 until gw) {
            val pos = x.toFloat() / (gw - 1) * (n - 1)
            val i0 = pos.toInt().coerceAtMost(n - 2); val fr = pos - i0
            val e = shown[i0] * (1 - fr) + shown[i0 + 1] * fr
            peak = max(peak, e)
            val (f, k) = params(s.character + s.morph * (e - 0.3f))
            fCol[x] = f; kCol[x] = k
            env[x] = (e * s.reach).coerceIn(0f, 1.15f) * gh
        }

        // Kicks: foam cells pop in where the music is.
        if (beat > 0.55f && lastBeat <= 0.55f && s.bubbles > 0f) {
            val count = (1 + s.bubbles * 2.5f * beat).toInt()
            repeat(count) {
                val cx = rnd.nextInt(gw).toFloat()
                val top = env[cx.toInt()].coerceAtLeast(3f)
                val cy = gh - 1 - rnd.nextFloat() * top * 0.9f
                val r = 1.5f + rnd.nextFloat() * 2.5f
                seedRing(cx, cy, r)
                if (rnd.nextFloat() < 0.6f) seedRing(cx + r * 2.1f, cy - rnd.nextFloat() * 2f, r * 0.7f)
            }
        }
        lastBeat = beat

        // Evolve only while there's sound (frozen in silence; no idle drift).
        val activity = min(1f, level * 4f)
        itAcc += s.evolve * 16f * activity * min(dt * 60f, 2f)
        warpT += dt * s.warpSpeed * activity * 1.4f
        warpLevel += (min(1f, level * 3f) - warpLevel) * min(1f, dt * 8f)
        var it = itAcc.toInt().coerceAtMost(22); itAcc -= it
        while (it-- > 0) step()

        if (peak < 0.004f) return

        // Encode: R = pattern strength (B normalised), G = mask (soft envelope following the pattern).
        val edgeAmp = 3.5f * s.edge
        for (y in 0 until gh) {
            val fromBottom = (gh - 1 - y).toFloat()
            val r1 = y * gw
            for (x in 0 until gw) {
                val i = r1 + x
                val v = (b[i] * 2.5f).coerceIn(0f, 1f)
                val d = env[x] - fromBottom + (v - 0.5f) * edgeAmp
                val mk = (0.5f + d * 0.25f).coerceIn(0f, 1f)
                px[i] = Color.argb(255, (v * 255).toInt(), (mk * 255).toInt(), 0)
            }
        }
        val bm = bmp ?: return
        bm.setPixels(px, 0, gw, 0, 0, gw, gh)

        val cellPx = w.toFloat() / gw
        val top = h - gh * cellPx
        val (groundA, groundB, pattern) = colours(colorAt, mono)
        if (Build.VERSION.SDK_INT >= 33 && canvas.isHardwareAccelerated && !shaderFailed) {
            try { drawShaded(canvas, bm, w, h, cellPx, top, groundA, groundB, pattern); return }
            catch (e: RuntimeException) { shaderFailed = true }
        }
        drawFlat(canvas, bm, w, cellPx, top, groundA, groundB, pattern)
    }

    /** (ground colour at left, ground colour at right, pattern colour). */
    private fun colours(colorAt: (Float) -> Int, mono: Boolean): Triple<Int, Int, Int> {
        var g0: Int; var g1: Int; var p: Int
        if (set.ownColours || mono) {
            if (turingLook) { g0 = Color.rgb(236, 112, 22); g1 = Color.rgb(246, 140, 40); p = Color.rgb(16, 8, 4) }
            else { g0 = Color.rgb(8, 8, 8); g1 = Color.rgb(8, 8, 8); p = Color.rgb(242, 242, 238) }
        } else if (turingLook) {
            g0 = colorAt(0f); g1 = colorAt(1f); p = Color.rgb(14, 10, 12)
        } else {
            g0 = Color.rgb(8, 8, 10); g1 = g0; p = colorAt(0.5f)
        }
        if (set.invert) { val t = p; p = g0; g0 = t; g1 = t }
        return Triple(g0, g1, p)
    }

    @TargetApi(33)
    private fun drawShaded(canvas: Canvas, bm: Bitmap, w: Int, h: Int, cellPx: Float, top: Float, g0: Int, g1: Int, p: Int) {
        val rs = (shader as? RuntimeShader) ?: RuntimeShader(AGSL).also { shader = it }
        val bs = BitmapShader(bm, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        bs.filterMode = BitmapShader.FILTER_MODE_LINEAR
        m.reset(); m.setScale(cellPx, cellPx); m.postTranslate(0f, top); bs.setLocalMatrix(m)
        rs.setInputShader("field", bs)
        val s = set
        val th = 0.75f - 0.5f * s.lineWeight.coerceIn(0f, 1f)
        rs.setFloatUniform("thresh", th)
        rs.setFloatUniform("soft", 0.7f + (1f - s.sharpness.coerceIn(0f, 1f)) * 7f)
        rs.setFloatUniform("cell", cellPx)
        rs.setFloatUniform("gloss", s.gloss)
        rs.setFloatUniform("rim", s.rimShade)
        val rad = Math.toRadians(s.lightDeg.toDouble())
        rs.setFloatUniform("light", cos(rad).toFloat(), -sin(rad).toFloat())
        rs.setFloatUniform("width", w.toFloat())
        rs.setFloatUniform("alphas", s.groundOpacity, s.patternOpacity)
        // ripples get stronger with the music (and vanish with it)
        rs.setFloatUniform("warp", s.warp * cellPx * 4f * (0.35f + 0.9f * warpLevel))
        rs.setFloatUniform("warpFreq", 1f / (cellPx * 14f * s.warpSize.coerceIn(0.2f, 4f)))
        rs.setFloatUniform("time", warpT)
        rs.setColorUniform("g0", g0); rs.setColorUniform("g1", g1); rs.setColorUniform("pat", p)
        shaderPaint.shader = rs
        canvas.drawRect(0f, top, w.toFloat(), h.toFloat(), shaderPaint)
    }

    private fun drawFlat(canvas: Canvas, bm: Bitmap, w: Int, cellPx: Float, top: Float, g0: Int, g1: Int, p: Int) {
        val s = set
        val sharp = 4f + s.sharpness * 14f
        fun alphaFrom(channel: Int, colour: Int, th: Float, opacity: Float): ColorMatrixColorFilter {
            val row = FloatArray(5); row[channel] = sharp * opacity
            row[4] = 255f * opacity * (0.5f - sharp * th)
            return ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
                0f, 0f, 0f, 0f, Color.red(colour).toFloat(),
                0f, 0f, 0f, 0f, Color.green(colour).toFloat(),
                0f, 0f, 0f, 0f, Color.blue(colour).toFloat(),
                row[0], row[1], row[2], row[3], row[4],
            )))
        }
        m.reset(); m.setScale(cellPx, cellPx); m.postTranslate(0f, top)
        canvas.save(); canvas.concat(m)
        val ground = if (g0 == g1) g0 else lerp(g0, g1, 0.5f)
        if (s.groundOpacity > 0f) { flatPaint.colorFilter = alphaFrom(1, ground, 0.5f, s.groundOpacity); canvas.drawBitmap(bm, 0f, 0f, flatPaint) }
        // Pattern needs to stay inside the mask: draw it into a layer clipped by the mask alpha.
        val lc = canvas.saveLayer(0f, 0f, gw.toFloat(), gh.toFloat(), null)
        flatPaint.colorFilter = alphaFrom(0, p, 0.75f - 0.5f * s.lineWeight, s.patternOpacity)
        canvas.drawBitmap(bm, 0f, 0f, flatPaint)
        flatPaint.colorFilter = alphaFrom(1, Color.WHITE, 0.5f, 1f)
        flatPaint.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)
        canvas.drawBitmap(bm, 0f, 0f, flatPaint)
        flatPaint.xfermode = null
        canvas.restoreToCount(lc)
        canvas.restore()
    }

    private fun lerp(c0: Int, c1: Int, t: Float) = Color.rgb(
        (Color.red(c0) + (Color.red(c1) - Color.red(c0)) * t).toInt(),
        (Color.green(c0) + (Color.green(c1) - Color.green(c0)) * t).toInt(),
        (Color.blue(c0) + (Color.blue(c1) - Color.blue(c0)) * t).toInt(),
    )

    companion object {
        /** Threshold against the local gradient → crisp 1px anti-aliasing at any scale; bump-lit gloss. */
        const val AGSL = """
uniform shader field;
uniform float thresh;
uniform float soft;
uniform float cell;
uniform float gloss;
uniform float rim;
uniform float2 light;
uniform float width;
uniform float2 alphas;
uniform float warp;
uniform float warpFreq;
uniform float time;
layout(color) uniform half4 g0;
layout(color) uniform half4 g1;
layout(color) uniform half4 pat;

float2 ripple(float2 p) {
    float2 q = p * warpFreq;
    return float2(sin(q.y * 1.7 + time) + 0.5 * sin(q.x * 2.3 - time * 1.3 + q.y * 0.7),
                  cos(q.x * 1.5 - time * 0.8) + 0.5 * cos(q.y * 2.1 + time * 1.1 + q.x * 0.6));
}

half4 main(float2 pIn) {
    float2 p = pIn + warp * ripple(pIn);
    float e = max(1.0, cell * 0.6);
    half4 c = field.eval(p);
    float v = c.r;
    float mk = c.g;
    float vxp = field.eval(p + float2(e, 0)).r; float vxm = field.eval(p - float2(e, 0)).r;
    float vyp = field.eval(p + float2(0, e)).r; float vym = field.eval(p - float2(0, e)).r;
    float2 gv = float2(vxp - vxm, vyp - vym) / (2.0 * e);
    float mxp = field.eval(p + float2(e, 0)).g; float mxm = field.eval(p - float2(e, 0)).g;
    float myp = field.eval(p + float2(0, e)).g; float mym = field.eval(p - float2(0, e)).g;
    float2 gm = float2(mxp - mxm, myp - mym) / (2.0 * e);

    // signed distance (px) to the contours, then a soft-width ramp
    float dv = (v - thresh) / max(length(gv), 1e-4);
    float dm = (mk - 0.5) / max(length(gm), 1e-4);
    float pc = clamp(0.5 + dv / soft, 0.0, 1.0);
    float ma = clamp(0.5 + dm / soft, 0.0, 1.0);
    if (ma <= 0.0) return half4(0);

    // bump lighting: ground is raised, the pattern lies in grooves
    float3 n = normalize(float3(gv * cell * 2.2, 1.0));
    float3 L = normalize(float3(light, 0.9));
    float diff = dot(n, L);
    float3 H = normalize(L + float3(0, 0, 1));
    float spec = pow(max(dot(n, H), 0.0), 28.0) * gloss;
    float edgeLip = smoothstep(thresh - 0.32, thresh - 0.04, v);           // the lip next to a line

    half3 ground = mix(g0.rgb, g1.rgb, half(clamp(pIn.x / width, 0.0, 1.0)));
    ground *= half(1.0 - rim * 0.38 * edgeLip);
    ground *= half(mix(1.0, 0.82 + 0.3 * diff, min(gloss, 1.0)));
    half3 lineCol = pat.rgb * half(mix(1.0, 0.9 + 0.25 * diff, min(gloss, 1.0)));
    half3 col = mix(ground, lineCol, half(pc));
    col += half3(spec * (0.55 * (1.0 - pc) + 0.25 * pc));
    float a = ma * mix(alphas.x, alphas.y, pc);
    return half4(col * half(a), half(a));
}
"""
    }
}
