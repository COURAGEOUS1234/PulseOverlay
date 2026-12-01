package com.pulse.overlay

import android.annotation.TargetApi
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.Typeface
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/**
 * Clock digits made of clear glass rods, like a crystal chain on black: thin glyph centre-lines are
 * stroked into round tubes, blurred into a smooth height field and shaded by AGSL — hairline rim
 * light, dark refraction band, a bright refracted streak along the lit side, a faint far-wall
 * reflection, rainbow dispersion fringes in patches, over-exposed highlights blooming to white and a
 * soft blue halo. The music is caught in the edges: a 64-px strip of (palette colour × band level)
 * tints the rims along the clock's width, so the EQ ripples across the glass. Four-point star glints
 * twinkle on the rims with the beat.
 */
@TargetApi(33)
class CrystalGlyphs(private val density: Float) {
    private val shader = RuntimeShader(AGSL)
    private val node = RenderNode("crystal")
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL); letterSpacing = 0.13f }
    private val tube = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val star = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; blendMode = BlendMode.PLUS }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { blendMode = BlendMode.PLUS }
    private val path = Path()
    private val bounds = RectF()
    private val eqBmp = Bitmap.createBitmap(64, 1, Bitmap.Config.ARGB_8888)
    private val eqPx = IntArray(64)
    private var lastText = ""; private var lastSize = 0f
    private var stars = FloatArray(0)   // x, y, size, phase per star
    private var time = 0f

    fun draw(canvas: Canvas, t: String, cx: Float, cy: Float, size: Float, level: Float, beat: Float,
             bands: FloatArray, colorAt: (Float) -> Int, mono: Boolean, dt: Float) {
        time += dt * (0.3f + level)
        val strokeW = size * 0.12f
        if (t != lastText || size != lastSize) {
            lastText = t; lastSize = size
            text.textSize = size
            val tw = text.measureText(t)
            path.reset(); text.getTextPath(t, 0, t.length, -tw / 2f, size * 0.36f, path)
            path.computeBounds(bounds, true)
            pickStars()
        }
        val m = strokeW * 2.2f
        val left = cx + bounds.left - m; val top = cy + bounds.top - m
        val w = (bounds.width() + 2 * m).toInt(); val h = (bounds.height() + 2 * m).toInt()
        node.setPosition(left.toInt(), top.toInt(), left.toInt() + w, top.toInt() + h)
        val rc = node.beginRecording()
        rc.translate(cx - left.toInt(), cy - top.toInt())
        tube.strokeWidth = strokeW
        rc.drawPath(path, tube)
        node.endRecording()

        // the music along the clock's width
        val n = bands.size
        for (i in 0 until 64) {
            val u = i / 63f
            val lv = if (n > 1) CartoonKit.bandAt(bands, u) else level
            val c = if (mono) Color.WHITE else colorAt(u)
            val k = lv.coerceIn(0f, 1f)
            eqPx[i] = Color.rgb((Color.red(c) * k).toInt(), (Color.green(c) * k).toInt(), (Color.blue(c) * k).toInt())
        }
        eqBmp.setPixels(eqPx, 0, 64, 0, 0, 64, 1)
        val bs = BitmapShader(eqBmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        bs.filterMode = BitmapShader.FILTER_MODE_LINEAR
        shader.setInputShader("eq", bs)
        val x0 = (cx + bounds.left) - left.toInt()
        shader.setFloatUniform("tap", max(2f, 1.6f * density))
        shader.setFloatUniform("domeH", strokeW * 0.55f)
        shader.setFloatUniform("x0", x0)
        shader.setFloatUniform("tw", bounds.width())
        shader.setFloatUniform("time", time)
        shader.setFloatUniform("level", level)
        shader.setFloatUniform("eqAmt", 1.1f)
        shader.setFloatUniform("disp", 1f)
        shader.setFloatUniform("bright", 1f)
        val blur = strokeW * 0.22f
        node.setRenderEffect(RenderEffect.createChainEffect(
            RenderEffect.createRuntimeShaderEffect(shader, "content"),
            RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.DECAL)))
        canvas.drawRenderNode(node)

        // star glints on the rims, twinkling with the beat
        for (k in stars.indices step 4) {
            val tw = 0.5f + 0.5f * sin(time * 2.3f + stars[k + 3])
            val a = (0.25f + 0.55f * tw + 0.5f * beat).coerceIn(0f, 1f)
            if (a < 0.08f) continue
            val sx = cx + stars[k]; val sy = cy + stars[k + 1]
            val sz = stars[k + 2] * (0.6f + 0.5f * level + 0.4f * beat)
            star.strokeWidth = 1.6f * density
            for ((ang, ln) in STAR_ARMS) {
                val r = sz * ln
                star.shader = RadialGradient(sx, sy, max(r, 1f), Color.argb((230 * a).toInt(), 255, 255, 255), Color.argb(0, 160, 200, 255), Shader.TileMode.CLAMP)
                val dx = cos(ang) * r; val dy = sin(ang) * r
                canvas.drawLine(sx - dx, sy - dy, sx + dx, sy + dy, star)
            }
            dot.shader = RadialGradient(sx, sy, 4f * density, Color.argb((255 * a).toInt(), 255, 255, 255), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            canvas.drawCircle(sx, sy, 4f * density, dot)
        }
    }

    /** Five glint spots on upward-facing parts of the outlines (re-picked when the time changes). */
    private fun pickStars() {
        val r = Random(lastText.hashCode())
        val pts = ArrayList<Float>()
        val pm = PathMeasure(path, false)
        val pos = FloatArray(2); val tan = FloatArray(2)
        do {
            val len = pm.length
            repeat(3) {
                if (pm.getPosTan(r.nextFloat() * len, pos, tan) && tan[1] < -0.3f) { pts += pos[0]; pts += pos[1] }
            }
        } while (pm.nextContour())
        val out = ArrayList<Float>()
        val idx = pts.indices.step(2).shuffled(r).take(5)
        for (i in idx) { out += pts[i]; out += pts[i + 1]; out += (8f + r.nextFloat() * 9f) * density; out += r.nextFloat() * 6.28f }
        stars = out.toFloatArray()
    }

    companion object {
        private val STAR_ARMS = listOf(0f to 1f, (Math.PI / 2).toFloat() to 1f, (Math.PI / 4).toFloat() to 0.45f, (3 * Math.PI / 4).toFloat() to 0.45f)
        val AGSL = """
uniform shader content;    // blurred glyph tubes (alpha)
uniform shader eq;         // 1 px tall strip: colour × level of the music along x
uniform float tap;
uniform float domeH;
uniform float x0;
uniform float tw;
uniform float time;
uniform float level;
uniform float eqAmt;
uniform float disp;
uniform float bright;

float F(float2 p) { return float(content.eval(p).a); }
float Hh(float2 p) { return sqrt(clamp((F(p) - 0.5) / 0.5, 0.0, 1.0)); }
float gs(float x, float c, float w) { float t = (x - c) / w; return exp(-t * t); }

half4 main(float2 xy) {
    float f = F(xy);
    if (f < 0.5) {
        // soft halo of light around the glass
        float halo = smoothstep(0.04, 0.5, f) * (0.18 + 0.3 * level) * bright;
        float3 hc = float3(0.45, 0.65, 1.0) * halo;
        return half4(half3(hc), half(halo));
    }
    float e1 = F(xy + float2(1.0, 0.0)) - F(xy - float2(1.0, 0.0));
    float e2 = F(xy + float2(0.0, 1.0)) - F(xy - float2(0.0, 1.0));
    float cover = clamp(0.5 + (f - 0.5) / max(length(float2(e1, e2)) * 0.5, 1e-4), 0.0, 1.0);
    if (cover <= 0.0) return half4(0.0);

    float s = tap;
    float tl = Hh(xy + float2(-s, -s)); float tc = Hh(xy + float2(0.0, -s)); float tr = Hh(xy + float2(s, -s));
    float ml = Hh(xy + float2(-s, 0.0));                                    float mr = Hh(xy + float2(s, 0.0));
    float bl = Hh(xy + float2(-s, s));  float bc = Hh(xy + float2(0.0, s));  float br = Hh(xy + float2(s, s));
    float gx = ((tr + 2.0 * mr + br) - (tl + 2.0 * ml + bl)) / (8.0 * s) * domeH;
    float gy = ((bl + 2.0 * bc + br) - (tl + 2.0 * tc + tr)) / (8.0 * s) * domeH;
    float3 n = normalize(float3(-gx, -gy, 1.0));
    float r = clamp(length(n.xy), 0.0, 1.0);               // 0 tube centre … 1 silhouette
    float2 dir = n.xy / max(r, 1e-4);
    float2 L = normalize(float2(-0.55, -0.85));             // key light: top-left
    float facing = 0.5 + 0.5 * dot(dir, L);

    float3 tint = float3(0.72, 0.86, 1.0);
    // silhouette: a hairline of light, then a dark refraction band
    float rim = gs(r, 0.985, 0.03) * 1.3;
    float dark = smoothstep(0.78, 0.86, r) * (1.0 - smoothstep(0.95, 0.985, r));
    // the bright refracted streak running inside the tube (strongest on the lit side)
    float inner = gs(r, 0.66, 0.07) * (0.3 + 2.6 * facing * facing * facing);
    // the far wall's reflection: a softer streak on the shadow side
    float far = gs(r, 0.42, 0.06) * (1.0 - facing) * 0.35;
    // a thin specular core and moving studio strips reflected along the tube
    float core = gs(r, 0.1, 0.06) * 0.22;
    float strips = 0.5 + 0.5 * sin(dot(dir, float2(0.8, 0.6)) * 6.0 + r * 9.0 + time * 0.7);
    strips = pow(strips, 10.0) * 0.35 * smoothstep(0.2, 0.7, r) * (1.0 - smoothstep(0.85, 0.95, r));

    float3 eqc = float3(eq.eval(float2(clamp((xy.x - x0) / max(tw, 1.0), 0.0, 1.0) * 63.0 + 0.5, 0.5)).rgb);
    float3 col = tint * (rim + inner + far + core + strips) * bright;
    col *= 1.0 - 0.85 * dark;
    // dispersion: warm and cool fringes either side of the inner streak
    float patch = smoothstep(0.2, 0.9, 0.5 + 0.5 * sin(xy.x * 0.021 + xy.y * 0.013 + time * 0.4));
    float3 rainbow = float3(1.0, 0.5, 0.12) * gs(r, 0.75, 0.04) + float3(0.2, 0.5, 1.0) * gs(r, 0.54, 0.05)
                   + float3(1.0, 0.25, 0.6) * gs(r, 0.86, 0.025) * 0.6;
    col += rainbow * disp * (0.15 + 1.1 * patch) * (0.4 + 0.8 * facing);
    // the music, caught in the edges
    col += eqc * eqAmt * (rim * 1.6 + inner * 0.7 + 0.03);
    // faint body so the glass reads as a solid even where it's dark
    col += tint * 0.02;
    col *= 0.85 + 0.4 * level;
    // over-exposed highlights bloom toward white
    float peak = max(max(col.r, col.g), col.b);
    col = mix(col, float3(1.0), smoothstep(1.0, 2.2, peak));
    float a = clamp(max(peak, 0.0), 0.0, 1.0) * cover;
    return half4(half3(min(col, float3(1.0)) * cover), half(a));
}
"""
    }
}
