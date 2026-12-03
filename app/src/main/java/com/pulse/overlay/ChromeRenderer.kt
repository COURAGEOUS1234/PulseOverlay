package com.pulse.overlay

import android.annotation.TargetApi
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.random.Random

class ChromeSettings {
    var drips = 12            // number of drips hanging from the sheet (4 … 30)
    var dripWidth = 1f        // drip thickness
    var reach = 1f            // how far drips run down with their band
    var mass = 1f             // thickness of the liquid sheet along the top
    var sag = 1f              // how much the sheet bellies down over loud bands
    var viscosity = 1f        // 0.5 runny … 2.5 syrupy: how slowly drips stretch and pull back
    var drops = 1f            // drops breaking off long drips on kicks
    var gravity = 1f          // how fast falling drops accelerate
    var clarity = 0.35f       // 0 = crystal clear body · 1 = solid liquid metal
    var reflections = 1f      // studio reflections in the surface
    var highlights = 1f       // sharp white speculars
    var iridescence = 1f      // magenta/orange oil-film along the lower edges
    var iridShift = 0f        // shifts the film colours
    var roll = 0.9f           // slow undulation across the sheet
    var edgeDark = 1f         // dark refraction edge
    var shadow = 0.6f         // soft shadow cast on the screen behind
    var ownColours = true     // off = the film takes the album / colour-mode colours
    var bottom = true         // curtain along the bottom (drips rise) · off = hangs from the top
    var shimmer = 0.6f        // fine moving ripples on the surface that make the light shimmer
    var shimmerScale = 1f     // ripple size (small = fine glitter, large = slow swells)
    var shimmerSpeed = 1f     // how fast the ripples travel (only while music plays)
    var sharpness = 1f        // highlight sharpness (higher = smaller, crisper glints)
    var detail = 1f           // extra window strips in the reflections (richer shimmer)
    var lightDeg = 0f         // rotates the studio lighting
    var roundness = 1f        // how round / thick the glass looks
}

/**
 * Liquid chrome (Android 13+): a clear, chrome-edged glass liquid hanging from the top of the screen,
 * dripping down over the music. Each drip sits on a slice of the spectrum and stretches down with
 * it, pulling back slowly like a viscous liquid; kicks snap the bulbs off long drips as falling drops.
 * The sheet itself bellies down over loud bands and rolls slowly while music plays.
 *
 * Rendering: drips, bulbs and the sheet are drawn as overlapping discs into a RenderNode, blurred
 * into a smooth metaball field, and shaded by AGSL: a meniscus height profile (sqrt of the field)
 * gives circular cross-sections; normals feed a photo-studio environment (overhead softbox, a window
 * strip each side, dark gaps), Fresnel-weighted over a semi-clear body; a dark total-internal-
 * reflection band and bright lip along the silhouette; thin-film iridescence in patches on down-
 * facing edges; two sharp speculars; and a soft contact shadow on whatever is behind the overlay.
 */
@TargetApi(33)
class ChromeRenderer(private val density: Float) {
    var set = ChromeSettings()

    private val shader = RuntimeShader(AGSL)
    private val node = RenderNode("chrome")
    private val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val tail = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }

    private var key = ""
    private var dx = FloatArray(0); private var thin = BooleanArray(0); private var len = FloatArray(0); private var jit = FloatArray(0)
    private val fx = FloatArray(MAX); private val fy = FloatArray(MAX); private val fv = FloatArray(MAX); private val fr = FloatArray(MAX)
    private val alive = BooleanArray(MAX)
    private var time = 0f; private var lastBeat = 0f
    private val rnd = Random(9)

    private fun layout(w: Int) {
        val n = set.drips.coerceIn(4, 30)
        val k = "$w:$n"
        if (k == key) return
        key = k
        val r = Random(21 + n)
        val slot = w.toFloat() / n
        dx = FloatArray(n) { (it + 0.5f) * slot + (r.nextFloat() - 0.5f) * 0.5f * slot }
        thin = BooleanArray(n) { r.nextFloat() < 0.2f }
        jit = FloatArray(n) { 0.7f + r.nextFloat() * 0.4f }
        len = FloatArray(n)
    }

    fun draw(
        canvas: Canvas, w: Int, h: Int, dt: Float, bands: FloatArray, level: Float, beat: Float,
        sizeFraction: Float, palette: IntArray?, mono: Boolean,
    ) {
        if (w == 0 || h == 0 || bands.size < 2) return
        layout(w)
        val s = set
        val wf = w.toFloat(); val d = density
        val peak = CartoonKit.peak(bands)
        val fade = min(1f, peak * 6f)
        val active = min(1f, level * 5f)
        time += dt * active * 0.8f
        val maxLen = h * sizeFraction * 1.6f * s.reach

        // ---- drips: stretch with their band, pull back slowly (viscous)
        val visc = s.viscosity.coerceIn(0.3f, 3f)
        val kick = beat > 0.6f && lastBeat <= 0.6f
        lastBeat = beat
        val base = (14f + 70f * level * s.mass) * d * fade * s.mass.coerceAtLeast(0.2f)
        var anyLen = false
        for (i in dx.indices) {
            val e = CartoonKit.bandAt(bands, dx[i] / wf)
            val target = e.pow(1.2f) * maxLen * jit[i] * (if (thin[i]) 1.5f else 1f)
            val rate = if (target > len[i]) 5f / visc else 1.2f / visc
            len[i] += (target - len[i]) * min(1f, dt * rate)
            if (len[i] > 1f) anyLen = true
            if (kick && s.drops > 0f && len[i] > maxLen * 0.45f && rnd.nextFloat() < 0.5f * s.drops) {
                val slot = (0 until MAX).firstOrNull { !alive[it] }
                if (slot != null) {
                    alive[slot] = true; fx[slot] = dx[i]; fy[slot] = base + len[i] + bulb(i, e) * 0.6f
                    fv[slot] = 0f; fr[slot] = bulb(i, e) * 0.85f
                    len[i] *= 0.45f
                }
            }
        }
        val g = 2200f * d * s.gravity
        var anyDrop = false
        val regionH = min(h.toFloat(), base + maxLen * 1.7f + 120f * d)
        for (i in 0 until MAX) {
            if (!alive[i]) continue
            fv[i] += g * dt; fy[i] += fv[i] * dt
            if (fy[i] - fr[i] > regionH) alive[i] = false else anyDrop = true
        }
        if (fade < 0.01f && !anyLen && !anyDrop) return

        // ---- field (white discs; the node extends past the screen so the blur sees no edge)
        val blur = 10f * d * (0.8f + 0.2f * visc)
        val m = (blur * 3f).toInt()
        val rc: android.graphics.RecordingCanvas
        if (s.bottom) {
            // same liquid, mirrored to rise from the bottom; the shader still works in screen space
            node.setPosition(-m, h - regionH.toInt() - m, w + m, h + m)
            rc = node.beginRecording()
            rc.translate(m.toFloat(), m.toFloat() + regionH.toInt()); rc.scale(1f, -1f)
        } else {
            node.setPosition(-m, -m, w + m, regionH.toInt() + m)
            rc = node.beginRecording()
            rc.translate(m.toFloat(), m.toFloat())
        }
        rc.drawRect(-m - 10f, -m - 10f, wf + m + 10f, base, white)
        val nb = 14
        for (i in 0..nb) {
            val x = i * wf / nb
            val e = CartoonKit.bandAt(bands, x / wf)
            rc.drawCircle(x, base - 10f * d + e * 40f * d * s.sag * fade, (16f + e * 30f * s.sag) * d * fade, white)
        }
        for (i in dx.indices) {
            val l = len[i]
            if (l < 2f) continue
            val e = CartoonKit.bandAt(bands, dx[i] / wf)
            val w0 = (if (thin[i]) 12f else 20f) * d * s.dripWidth
            val w1 = (if (thin[i]) 6.5f else 9f) * d * s.dripWidth
            val y1 = base + l
            val steps = max(2, (l / (w1 * 0.8f)).toInt())
            for (k in 0..steps) {
                val t = k.toFloat() / steps
                rc.drawCircle(dx[i], base + l * t, w0 + (w1 - w0) * min(1f, t * 1.6f), white)
            }
            rc.drawCircle(dx[i], y1 + bulb(i, e) * 0.6f, bulb(i, e) * (1f + 0.08f * beat), white)
        }
        for (i in 0 until MAX) {
            if (!alive[i]) continue
            val tl = min(fv[i] * 0.025f, fr[i] * 3f)
            if (tl > 1f) { tail.strokeWidth = fr[i] * 1.2f; rc.drawLine(fx[i], fy[i], fx[i], fy[i] - tl, tail) }
            rc.drawCircle(fx[i], fy[i], fr[i], white)
        }
        node.endRecording()

        // ---- shading
        shader.setFloatUniform("tap", max(1f, 1.15f * d))        // finer normals → higher-resolution shimmer
        shader.setFloatUniform("domeH", blur * 2.6f * s.roundness)
        shader.setFloatUniform("flip", if (s.bottom) -1f else 1f)
        shader.setFloatUniform("shimmer", s.shimmer)
        shader.setFloatUniform("shimFreq", 0.16f / (d * s.shimmerScale.coerceIn(0.2f, 4f)))
        shader.setFloatUniform("shimT", time * s.shimmerSpeed * 2.2f)
        shader.setFloatUniform("sharp", s.sharpness)
        shader.setFloatUniform("detail", s.detail)
        val lr = Math.toRadians(s.lightDeg.toDouble())
        shader.setFloatUniform("lrot", kotlin.math.cos(lr).toFloat(), kotlin.math.sin(lr).toFloat())
        shader.setFloatUniform("clarity", s.clarity)
        shader.setFloatUniform("refl", s.reflections)
        shader.setFloatUniform("spec", s.highlights)
        shader.setFloatUniform("irid", s.iridescence)
        shader.setFloatUniform("iridShift", s.iridShift)
        shader.setFloatUniform("shadowAmt", s.shadow)
        shader.setFloatUniform("shadowOff", 6f * d)
        shader.setFloatUniform("edgeDark", s.edgeDark)
        shader.setFloatUniform("mode", if (mono) 2f else if (palette != null && !s.ownColours) 1f else 0f)
        shader.setFloatUniform("time", time)
        shader.setFloatUniform("roll", s.roll)
        val p = (palette ?: DEFAULT_PAL).sortedBy { CartoonKit.luminance(it) }
        val last = p.size - 1
        shader.setColorUniform("c0", p[last / 3]); shader.setColorUniform("c1", p[last / 2])
        shader.setColorUniform("c2", p[2 * last / 3]); shader.setColorUniform("c3", p[last])
        node.setRenderEffect(
            RenderEffect.createChainEffect(
                RenderEffect.createRuntimeShaderEffect(shader, "content"),
                RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.DECAL),
            )
        )
        canvas.drawRenderNode(node)
    }

    private fun bulb(i: Int, e: Float) = (if (thin[i]) 10f else 15f) * density * set.dripWidth * (0.85f + 0.4f * e)

    companion object {
        private const val MAX = 24
        private val DEFAULT_PAL = intArrayOf(Color.MAGENTA, Color.rgb(255, 70, 140), Color.rgb(255, 140, 50), Color.rgb(140, 80, 255))
        val AGSL = """
uniform shader content;
uniform float tap;
uniform float domeH;
uniform float clarity;
uniform float refl;
uniform float spec;
uniform float irid;
uniform float iridShift;
uniform float shadowAmt;
uniform float shadowOff;
uniform float edgeDark;
uniform float mode;
uniform float time;
uniform float roll;
uniform float flip;
uniform float shimmer;
uniform float shimFreq;
uniform float shimT;
uniform float sharp;
uniform float detail;
uniform float2 lrot;
layout(color) uniform half4 c0;
layout(color) uniform half4 c1;
layout(color) uniform half4 c2;
layout(color) uniform half4 c3;

float F(float2 p) { return float(content.eval(p).a); }
float Hh(float2 p) {
    float b = sqrt(clamp((F(p) - 0.47) / 0.53, 0.0, 1.0));
    // slow rolling undulation across wide areas (the big sheet), none on thin drips
    float2 q = p * 0.0042;
    float u = sin(q.x * 1.3 + time * 0.5 + sin(q.y * 1.7 - time * 0.3)) * 0.5
            + sin(q.y * 2.1 - q.x * 0.7 + time * 0.4) * 0.5;
    return b + roll * b * b * b * b * (0.5 + 0.5 * u);
}

float3 hue(float h) {
    float3 k = abs(fract(float3(h) + float3(1.0, 0.6666667, 0.3333333)) * 6.0 - 3.0);
    return clamp(k - 1.0, 0.0, 1.0);
}

// Photo studio seen in the chrome: bright overhead softbox, two vertical window strips,
// a mid-grey horizon and a dark floor.
float3 env(float3 Rin) {
    float3 R = float3(lrot.x * Rin.x - lrot.y * Rin.y, lrot.y * Rin.x + lrot.x * Rin.y, Rin.z);
    float up = -R.y;
    float ax = abs(R.x);
    float3 c = mix(float3(0.10), float3(0.62), smoothstep(-0.6, 0.3, up));
    c = mix(c, float3(0.9), smoothstep(0.5, 0.85, up));
    float box = (1.0 - smoothstep(0.4, 0.48, abs(R.x + 0.08))) * smoothstep(0.66, 0.74, up);
    // a bright window strip on each side with a dark gap between it and the centre
    float strip = (1.0 - smoothstep(0.04, 0.07, abs(ax - 0.7))) * (1.0 - smoothstep(0.55, 0.8, abs(R.y + 0.05)));
    float gap = (1.0 - smoothstep(0.07, 0.14, abs(ax - 0.5))) * (1.0 - smoothstep(0.3, 0.7, abs(R.y)));
    float edge = smoothstep(0.82, 0.97, ax);
    c *= (1.0 - 0.8 * gap) * (1.0 - 0.75 * edge);
    // finer secondary window strips: more, crisper reflections when detail is raised
    float fine = (1.0 - smoothstep(0.012, 0.03, abs(ax - 0.35))) + (1.0 - smoothstep(0.01, 0.025, abs(ax - 0.88)))
               + 0.7 * (1.0 - smoothstep(0.01, 0.022, abs(R.y + 0.42)));
    return c + float3(box) * 1.5 + float3(strip) * (R.x < 0.0 ? 2.2 : 1.5) + float3(fine) * detail * 1.1;
}

float3 film(float t) {
    if (mode < 0.5) {
        // magenta → hot pink → orange → violet, like oil-on-glass
        float3 a = mix(float3(0.85, 0.1, 0.95), float3(1.0, 0.25, 0.55), smoothstep(0.0, 0.35, t));
        a = mix(a, float3(1.0, 0.55, 0.2), smoothstep(0.35, 0.6, t));
        return mix(a, float3(0.55, 0.3, 1.0), smoothstep(0.65, 1.0, t));
    }
    if (mode < 1.5) {
        float p = t * 3.0;
        if (p < 1.0) return mix(float3(c0.rgb), float3(c1.rgb), p);
        if (p < 2.0) return mix(float3(c1.rgb), float3(c2.rgb), p - 1.0);
        return mix(float3(c2.rgb), float3(c3.rgb), p - 2.0);
    }
    return float3(0.85);
}

half4 main(float2 xy) {
    float f = F(xy);
    float fs = F(xy - float2(0.35, 1.0) * shadowOff);
    if (f < 0.2 && fs < 0.12) return half4(0.0);

    // anti-aliased edge from the field gradient
    float e1 = F(xy + float2(1.0, 0.0)) - F(xy - float2(1.0, 0.0));
    float e2 = F(xy + float2(0.0, 1.0)) - F(xy - float2(0.0, 1.0));
    float gl = max(length(float2(e1, e2)) * 0.5, 1e-4);
    float cover = clamp(0.5 + (f - 0.5) / gl, 0.0, 1.0);

    // contact shadow cast on the screen behind
    float sh = smoothstep(0.12, 0.55, fs) * 0.32 * shadowAmt;
    if (cover <= 0.0) return half4(0.0, 0.0, 0.0, sh);

    float s = tap;
    float tl = Hh(xy + float2(-s, -s)); float tc = Hh(xy + float2(0.0, -s)); float tr = Hh(xy + float2(s, -s));
    float ml = Hh(xy + float2(-s, 0.0));                                    float mr = Hh(xy + float2(s, 0.0));
    float bl = Hh(xy + float2(-s, s));  float bc = Hh(xy + float2(0.0, s));  float br = Hh(xy + float2(s, s));
    float gx = ((tr + 2.0 * mr + br) - (tl + 2.0 * ml + bl)) / (8.0 * s) * domeH;
    float gy = ((bl + 2.0 * bc + br) - (tl + 2.0 * tc + tr)) / (8.0 * s) * domeH;
    // fine travelling ripples on the surface → shimmering highlights (stronger where the glass is thick)
    float th = Hh(xy);
    float2 q = xy * shimFreq;
    float2 rp = float2(sin(q.x * 1.3 + q.y * 0.7 + shimT) + 0.6 * sin(q.x * 2.9 - q.y * 1.9 - shimT * 1.4) + 0.35 * sin(q.y * 5.1 + q.x * 0.6 + shimT * 2.1),
                       cos(q.y * 1.5 - q.x * 0.6 + shimT * 0.9) + 0.6 * cos(q.y * 3.1 + q.x * 1.7 + shimT * 1.2) + 0.35 * cos(q.x * 4.7 - q.y * 0.9 - shimT * 1.8));
    gx += rp.x * shimmer * 0.055 * th; gy += rp.y * shimmer * 0.055 * th;
    float3 n = normalize(float3(-gx, -gy, 1.0));
    float rim = 1.0 - n.z;                                   // 0 flat top … 1 at the silhouette
    float3 R = float3(0.0, 0.0, -1.0) + 2.0 * n.z * n;
    float fres = 0.04 + 0.96 * pow(rim, 5.0);

    float3 E = env(R) * refl;
    float thick = Hh(xy);
    float3 body = float3(0.52, 0.53, 0.56) * (1.0 - 0.25 * thick) + E * 0.18;
    float3 col = mix(body, E, clamp(fres, 0.0, 1.0));

    // total-internal-reflection band: the dark "ink" just inside the edge, with a bright lip on it
    float band = smoothstep(0.55, 0.82, rim) * (1.0 - smoothstep(0.96, 0.995, rim));
    col = mix(col, E * 0.1 + float3(0.012), clamp(band * edgeDark, 0.0, 1.0));
    float lip = smoothstep(0.95, 0.995, rim);
    col += E * lip * 0.7;

    // thin-film iridescence on the down-facing edges (where the liquid thins out)
    float down = smoothstep(-0.1, 0.6, n.y * flip);
    float patch = smoothstep(0.35, 0.85, 0.5 + 0.5 * sin(xy.x * 0.0105 + 1.3) * sin(xy.y * 0.006 + xy.x * 0.003 + 0.4));
    float fw = irid * smoothstep(0.5, 0.9, rim) * down * patch;
    float3 fc = film(fract(rim * 1.3 + xy.x * 0.0009 + iridShift));
    col = mix(col, fc * (0.75 + 0.7 * dot(E, float3(0.33))), clamp(fw, 0.0, 0.9));

    // caustic glow inside the lower part of round beads (light focused through the glass)
    float caus = smoothstep(0.15, 0.0, rim) * smoothstep(0.0, 0.5, n.y + 0.2) * 0.0;
    // two sharp studio speculars
    float3 L1 = normalize(float3(-0.35, -0.8, 0.55));
    float3 L2 = normalize(float3(0.75, -0.2, 0.6));
    float sp = pow(max(dot(n, normalize(L1 + float3(0, 0, 1))), 0.0), 140.0 * sharp) * 2.4
             + pow(max(dot(n, normalize(L2 + float3(0, 0, 1))), 0.0), 90.0 * sharp) * 1.2;
    col += float3(sp * spec);

    float a = mix(clarity, 1.0, clamp(max(fres * 1.15, band * edgeDark), 0.0, 1.0));
    a = clamp(max(a, sp * spec), 0.0, 1.0) * cover;
    float outA = a + sh * (1.0 - a);
    return half4(half3(col * a), half(outA));
}
"""
    }
}
