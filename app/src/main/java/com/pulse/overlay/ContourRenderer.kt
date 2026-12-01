package com.pulse.overlay

import android.annotation.TargetApi
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.util.Half
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

class ContourSettings {
    var lines = 140f         // contour lines per unit of height (density)
    var lineWeight = 0.9f    // line thickness in px-ish units
    var scale = 1f           // size of the features (0.4 fine … 3 broad)
    var warp = 2.2f          // marbling: how much the terrain swirls
    var flow = 1f            // how fast the terrain drifts while music plays
    var depth = 1f           // how far loud bands sink into blue, then black
    var area = 0.5f          // share of the screen height
    var reach = 1f           // how high the music lifts the top edge
    var edge = 1f            // organic top edge (follows the contours)
    var terrace = 1f         // stepped, terraced shading between lines
    var glow = 0.35f         // glowing lines where grey meets blue and blue meets black
    var cellDp = 3f          // simulation resolution (smaller = finer, heavier)
    var ownColours = true    // grey / blue / black; off = the blue follows your colour mode
}

/**
 * Contour lines (Android 13+): a domain-warped, marbled height field drawn as dense topographic
 * contour lines — light grey highlands with dark hairlines, blue lowlands with darker blue lines and
 * a black deep, with glowing edges where the zones meet and terraced shading between lines.
 * Sound sinks the terrain: each column's band lowers the ground (grey → blue → black) and lifts the
 * top edge, while the terrain itself drifts and re-marbles only while music plays.
 *
 * The height field is computed on a coarse CPU grid (quintic value noise, 2-octave warp, 3-octave fbm)
 * and uploaded as a half-float texture; the AGSL shader draws exact 1-px-wide anti-aliased contours from
 * the local gradient, so lines stay crisp at any density.
 */
@TargetApi(33)
class ContourRenderer(private val density: Float) {
    var set = ContourSettings()

    private val shader = RuntimeShader(AGSL)
    private val paint = Paint()
    private val m = Matrix()
    private val perm = Random(3).let { r -> FloatArray(256 * 256) { r.nextFloat() } }
    private var gw = 0; private var gh = 0
    private var bmp: Bitmap? = null
    private var buf: ShortBuffer? = null
    private var bytes: ByteBuffer? = null
    private var key = ""
    private var t = 0f
    private var col = FloatArray(0)

    private fun vnoise(x: Float, y: Float): Float {
        val xi = floor(x).toInt(); val yi = floor(y).toInt()
        val xf = x - xi; val yf = y - yi
        val u = xf * xf * xf * (xf * (xf * 6 - 15) + 10); val v = yf * yf * yf * (yf * (yf * 6 - 15) + 10)
        val a = perm[(yi and 255) * 256 + (xi and 255)]; val b = perm[(yi and 255) * 256 + ((xi + 1) and 255)]
        val c = perm[((yi + 1) and 255) * 256 + (xi and 255)]; val d = perm[((yi + 1) and 255) * 256 + ((xi + 1) and 255)]
        return a + (b - a) * u + (c - a) * v + (a - b - c + d) * u * v
    }

    private fun fbm(x: Float, y: Float, oct: Int): Float {
        var s = 0f; var amp = 0.5f; var f = 1f; var norm = 0f
        for (i in 0 until oct) { s += amp * vnoise(x * f, y * f); norm += amp; f *= 2.03f; amp *= 0.5f }
        return s / norm
    }

    fun draw(canvas: Canvas, w: Int, h: Int, dt: Float, shown: FloatArray, level: Float, colorAt: (Float) -> Int, mono: Boolean) {
        if (w == 0 || h == 0 || shown.size < 2) return
        val s = set
        val peak = CartoonKit.peak(shown)
        val fade = min(1f, peak * 6f)
        if (fade < 0.01f) return
        val cell = max(1.5f, s.cellDp) * density
        val nw = max(16, (w / cell).roundToInt()); val nh = max(12, (h * s.area.coerceIn(0.1f, 1f) / cell).roundToInt())
        val k = "$nw:$nh"
        if (k != key) {
            key = k; gw = nw; gh = nh
            bmp?.recycle(); bmp = Bitmap.createBitmap(gw, gh, Bitmap.Config.RGBA_F16)
            bytes = ByteBuffer.allocateDirect(gw * gh * 8).order(ByteOrder.nativeOrder()); buf = bytes!!.asShortBuffer()
            col = FloatArray(gw)
        }
        t += dt * s.flow * min(1f, level * 4f) * 0.5f      // drifts only while music plays
        for (x in 0 until gw) col[x] = CartoonKit.bandAt(shown, x / (gw - 1f))

        val sc = (cell / (3f * density)) / (34f * s.scale.coerceIn(0.2f, 5f))   // feature size independent of grid resolution
        val one = Half.toHalf(1f); val zero = Half.toHalf(0f)
        val b = buf!!; b.rewind()
        for (y in 0 until gh) {
            val fromB = (gh - 1 - y).toFloat() / gh
            val yy = y * sc
            for (x in 0 until gw) {
                val xx = x * sc
                val wx = fbm(xx + 3.1f + t * 0.2f, yy + 1.7f, 2)
                val wy = fbm(xx + 7.4f, yy + 4.2f - t * 0.15f, 2)
                var hv = fbm(xx + s.warp * wx, yy + s.warp * wy, 3)
                val e = col[x]
                hv = (hv - 0.5f) * 1.5f + 0.62f - 0.5f * s.depth * e * kotlin.math.exp(-fromB * 1.4f) + 0.12f * fromB
                val env = (0.35f + 0.75f * e * s.reach) * gh * fade
                val mk = (0.5f + (env - (gh - 1 - y) + (hv - 0.5f) * 6f * s.edge) * 0.25f).coerceIn(0f, 1f)
                b.put(Half.toHalf(hv)); b.put(Half.toHalf(mk)); b.put(zero); b.put(one)
            }
        }
        b.rewind()
        val bm = bmp!!
        bm.copyPixelsFromBuffer(bytes!!.also { it.rewind() })

        val cp = w.toFloat() / gw
        val top = h - gh * cp
        val bs = BitmapShader(bm, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        bs.filterMode = BitmapShader.FILTER_MODE_LINEAR
        m.reset(); m.setScale(cp, cp); m.postTranslate(0f, top); bs.setLocalMatrix(m)
        shader.setInputShader("field", bs)
        shader.setFloatUniform("cell", cp)
        shader.setFloatUniform("lines", s.lines)
        shader.setFloatUniform("lineW", s.lineWeight * density / 2.625f)
        shader.setFloatUniform("terrace", s.terrace)
        shader.setFloatUniform("glow", s.glow)
        shader.setFloatUniform("width", w.toFloat())
        shader.setFloatUniform("alphaAll", 1f)
        val blue = if (mono) Color.rgb(150, 150, 156) else if (s.ownColours) Color.rgb(40, 120, 205) else colorAt(0.5f)
        shader.setColorUniform("hi", Color.rgb(184, 188, 196))
        shader.setColorUniform("mid", blue)
        shader.setColorUniform("low", Color.rgb(4, 6, 12))
        shader.setColorUniform("glowC", CartoonKit.mix(blue, Color.WHITE, 0.6f))
        paint.shader = shader
        canvas.drawRect(0f, top, w.toFloat(), h.toFloat(), paint)
    }

    companion object {
        val AGSL = """
uniform shader field;      // R = height, G = mask
uniform float cell;
uniform float lines;       // contour lines per unit height
uniform float lineW;       // line width (px)
uniform float terrace;
uniform float glow;
uniform float width;
uniform float alphaAll;
layout(color) uniform half4 hi;    // high ground (grey)
layout(color) uniform half4 mid;   // mid (blue)
layout(color) uniform half4 low;   // deep (black)
layout(color) uniform half4 glowC;

float3 ramp(float h) {
    float3 c = mix(float3(low.rgb), float3(mid.rgb) * 0.7, smoothstep(0.12, 0.34, h));
    c = mix(c, float3(mid.rgb), smoothstep(0.34, 0.5, h));
    c = mix(c, float3(mid.rgb) * 1.25 + 0.08, smoothstep(0.5, 0.6, h));
    return mix(c, float3(hi.rgb), smoothstep(0.6, 0.72, h));
}

half4 main(float2 p) {
    float e = max(1.0, cell * 0.5);
    half4 c = field.eval(p);
    float h = c.r; float mk = c.g;
    float hx = field.eval(p + float2(e, 0)).r - field.eval(p - float2(e, 0)).r;
    float hy = field.eval(p + float2(0, e)).r - field.eval(p - float2(0, e)).r;
    float g = length(float2(hx, hy)) / (2.0 * e);                     // height change per px
    float mx = field.eval(p + float2(e, 0)).g - field.eval(p - float2(e, 0)).g;
    float my = field.eval(p + float2(0, e)).g - field.eval(p - float2(0, e)).g;
    float gm = max(length(float2(mx, my)) / (2.0 * e), 1e-4);
    float ma = clamp(0.5 + (mk - 0.5) / gm, 0.0, 1.0);
    if (ma <= 0.0) return half4(0);

    float t = h * lines;
    float fr = fract(t);
    float dpx = min(fr, 1.0 - fr) / max(g * lines, 1e-4);            // px to nearest contour
    float ln = 1.0 - smoothstep(lineW * 0.5, lineW * 0.5 + 1.0, dpx);
    // lines fade where they'd crowd into mush
    ln *= clamp(1.5 - g * lines * 1.3, 0.0, 1.0);

    float3 base = ramp(h);
    base *= 1.0 - terrace * 0.16 * (1.0 - fr);                        // stepped, terraced feel
    float lum = dot(base, float3(0.3, 0.55, 0.15));
    float3 lineC = mix(base * 0.35, base * 0.55 + 0.04, smoothstep(0.1, 0.4, lum));
    float3 col = mix(base, lineC, ln);
    // glowing edge where blue meets grey and where deep meets blue
    float g1 = (h - 0.585) / max(g * 2.2, 0.004); float g2 = (h - 0.3) / max(g * 2.2, 0.004);
    float gl = exp(-g1 * g1 * 3.0) + 0.5 * exp(-g2 * g2 * 3.0);
    col += float3(glowC.rgb) * gl * glow * 0.9;
    float a = ma * alphaAll;
    return half4(half3(col * a), half(a));
}
"""
    }
}
