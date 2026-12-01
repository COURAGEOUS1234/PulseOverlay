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
import kotlin.math.sin
import kotlin.random.Random

/**
 * Morphing matter, porcelain-foam edition (Android 13+), modelled on the reference render:
 * a glossy white mass riddled with holes of every size (a few large, dozens medium, hundreds
 * small) whose thick rounded rims stand proud of the surface around black interiors, glossy
 * bubbles on the edges, and a dark grey ring foam drifting beside it on the shadow side.
 *
 * The density field is drawn into a RenderNode in three channels: red = mass, blue = raised
 * rims and spheres, green = hole interiors (ghost foam is drawn at low alpha so it never
 * counts as mass). After a blur, an AGSL shader turns the channel mix into a height field
 * and lights it. Holes live in a fixed layout that drifts with the flow; each frame only the
 * ones inside the current liquid shape are drawn, so edges come out scalloped where holes cut them.
 * Colour modes tint the porcelain (album / rainbow); Plain white keeps it monochrome.
 */
@TargetApi(33)
class FoamRenderer(private val density: Float) {
    private val shader = RuntimeShader(AGSL)
    private val node = RenderNode("foam")
    private val mass = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 0, 0) }
    private val hole = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0, 255, 0) }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0, 0, 255); style = Paint.Style.STROKE }
    private val sphere = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0, 0, 255) }
    private val ghostRim = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(95, 0, 0, 255); style = Paint.Style.STROKE }
    private val ghostHole = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(95, 0, 255, 0) }

    private var time = 0f
    private var scroll = 0f
    private var layoutKey = ""
    private var hx = FloatArray(0); private var hy = FloatArray(0); private var hr = FloatArray(0)
    private var gx = FloatArray(0); private var gOff = FloatArray(0); private var gr = FloatArray(0)
    private var lumpA = FloatArray(0); private var lumpR = FloatArray(0)
    private var bx = FloatArray(0); private var by = FloatArray(0); private var br = FloatArray(0)

    var shadowFoam = 0.8f
    var gloss = 1f
    var tint = 0.3f

    private fun layout(w: Int, h: Int, regionH: Float, set: MatterSettings) {
        val key = "$w $h ${regionH.toInt()} ${set.pores} ${set.poreSize}"
        if (key == layoutKey) return
        layoutKey = key
        val rnd = Random(3)
        val d = density
        val k = (set.pores / 28f).coerceIn(0f, 2.2f)
        val ps = set.poreSize
        // Few big, some medium, many small; placed big-first for tight packing.
        val sizes = (List((7 * k).toInt()) { rnd.nextFloat() * 18f + 16f } +
            List((45 * k).toInt()) { rnd.nextFloat() * 8f + 6f } +
            List((900 * k).toInt()) { rnd.nextFloat() * 3.1f + 2.4f }).map { it * d * ps }.sortedDescending()
        val xs = ArrayList<Float>(); val ys = ArrayList<Float>(); val rs = ArrayList<Float>()
        val span = w * 1.5f
        for (r in sizes) {
            for (t in 0 until 12) {
                val x = rnd.nextFloat() * span
                val y = h - rnd.nextFloat() * regionH
                var ok = true
                for (i in xs.indices) {
                    val dx = xs[i] - x; val dy = ys[i] - y; val m = rs[i] + r + 1.4f * d
                    if (dx * dx + dy * dy < m * m) { ok = false; break }
                }
                if (ok) { xs += x; ys += y; rs += r; break }
            }
            if (xs.size > 900) break
        }
        hx = xs.toFloatArray(); hy = ys.toFloatArray(); hr = rs.toFloatArray()
        val gn = 220
        gx = FloatArray(gn) { rnd.nextFloat() * span }
        gOff = FloatArray(gn) { (30f + rnd.nextFloat() * 150f) * d }
        gr = FloatArray(gn) { 3f * d * (1f + 9f * rnd.nextFloat() * rnd.nextFloat()) }
        lumpA = FloatArray(200) { rnd.nextFloat() }
        lumpR = FloatArray(200) { d * (4f + 18f * rnd.nextFloat() * rnd.nextFloat()) }
    }

    fun draw(
        canvas: Canvas, w: Int, h: Int, dt: Float, shown: FloatArray, level: Float, beat: Float, treble: Float,
        sizeFraction: Float, set: MatterSettings, palette: IntArray?, rainbowStops: IntArray, mono: Boolean,
    ) {
        if (w == 0 || shown.size < 2) return
        val wf = w.toFloat(); val hf = h.toFloat()
        val active = min(1f, level * 5f)
        time += dt * active
        val maxH = hf * sizeFraction
        val regionH = min(hf, maxH * 1.25f + 220f * density)
        layout(w, h, regionH, set)
        val span = wf * 1.5f
        scroll = (scroll + dt * (level * 120f + beat * 70f) * density * set.flow) % span

        // ---- blobs that form the mass (driven by the bands under them)
        val n = set.blobs.coerceIn(6, 40) + 2
        if (bx.size != n) { bx = FloatArray(n); by = FloatArray(n); br = FloatArray(n) }
        val slot = wf / (n - 2)
        val floorH = (10f * density + level * maxH * 0.2f) * set.floor
        val base = hf - floorH
        for (i in 0 until n) {
            var x = ((i * slot + scroll) % (wf + 2 * slot)) - slot
            x += sin(time * 0.9f + i * 1.7f) * slot * 0.3f * set.wobble
            val e = shown[((x / wf).coerceIn(0f, 1f) * (shown.size - 1)).toInt()]
            val r = (slot * 0.45f + e * maxH * 0.42f + beat * slot * 0.25f) * set.blobSize
            bx[i] = x; br[i] = r; by[i] = base - e * maxH * 0.4f + r * 0.25f
        }

        val top = (hf - regionH).toInt()
        // Extend past the screen sides/bottom so the blur never sees an artificial edge there.
        val m = (2.6f * density * set.gooeyness * 3f).toInt() + 2
        node.setPosition(-m, top, w + m, h + m)
        val rc = node.beginRecording()
        rc.translate(m.toFloat(), -top.toFloat())
        rc.drawRect(-20f, base, wf + 20f, hf + 40f, mass)
        for (i in 0 until n) rc.drawCircle(bx[i], by[i], br[i], mass)
        // Bubbly silhouette: lumps around each blob's upper edge, plus a few glossy spheres.
        for (i in 0 until n) {
            for (j in 0 until 6) {
                val li = (i * 6 + j) % lumpA.size
                val ang = Math.PI.toFloat() * (1.05f + 0.9f * lumpA[li])        // upper half
                val lr = lumpR[li] * set.blobSize
                val lx = bx[i] + kotlin.math.cos(ang) * br[i]
                val ly = by[i] + sin(ang) * br[i]
                rc.drawCircle(lx, ly, lr, if (j == 0 && i % 3 == 0) sphere else mass)
            }
        }

        // Holes: fixed layout drifting with the flow; draw only where the liquid currently is.
        val pulse = 1f + 0.18f * treble + 0.1f * beat
        rim.strokeWidth = 1f
        for (k in hx.indices) {
            var x = (hx[k] + scroll) % span
            if (x > wf + 60f * density) continue
            x -= 30f * density
            val y = hy[k]
            val r = hr[k] * pulse
            if (!inside(x, y, r * 0.35f, base, n)) continue
            rim.strokeWidth = max(2.6f * density, r * 0.5f) * (set.rim / 0.6f).coerceIn(0.3f, 2.5f) // rim thickness knob
            rc.drawCircle(x, y, r * 1.02f, rim)
            rc.drawCircle(x, y, r * 0.8f, hole)
        }
        // Ghost foam beside/above the mass on the shadow side.
        if (shadowFoam > 0f) {
            for (k in gx.indices) {
                if (k > gx.size * shadowFoam.coerceIn(0f, 1f)) break
                var x = (gx[k] + scroll * 0.6f) % span
                if (x > wf + 40f * density) continue
                x -= 20f * density
                val surface = envelope(x, base, n)
                val y = surface - gOff[k]
                val r = gr[k]
                if (inside(x, y, -6f * density - r, base, n)) continue  // never overlapping the mass
                ghostRim.strokeWidth = max(2.2f * density, r * 0.35f)
                rc.drawCircle(x, y, r, ghostRim)
                rc.drawCircle(x, y, r * 0.75f, ghostHole)
            }
        }
        node.endRecording()

        // ---- shade
        val blur = 2.6f * density * set.gooeyness
        shader.setFloatUniform("tap", 1.3f * density)
        shader.setFloatUniform("gloss", gloss)
        shader.setFloatUniform("mode", if (mono) 2f else if (palette != null) 1f else 0f)
        shader.setFloatUniform("tint", tint)
        shader.setFloatUniform("shadowAmt", shadowFoam.coerceAtMost(1f))
        shader.setFloatUniform("rimAmt", 1f)
        shader.setFloatUniform("width", wf)
        val p = palette ?: rainbowStops
        val last = p.size - 1
        shader.setColorUniform("c0", p[0]); shader.setColorUniform("c1", p[last / 3])
        shader.setColorUniform("c2", p[2 * last / 3]); shader.setColorUniform("c3", p[last])
        node.setRenderEffect(
            RenderEffect.createChainEffect(
                RenderEffect.createRuntimeShaderEffect(shader, "content"),
                RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.DECAL),
            )
        )
        canvas.drawRenderNode(node)
    }

    /** True if a circle of radius [margin] around (x, y) lies inside the liquid (margin < 0 = outside by that much). */
    private fun inside(x: Float, y: Float, margin: Float, base: Float, n: Int): Boolean {
        if (y > base + margin) return true
        for (i in 0 until n) {
            val dx = x - bx[i]; val dy = y - by[i]; val m = br[i] - margin
            if (m > 0f && dx * dx + dy * dy < m * m) return true
        }
        return false
    }

    /** Approximate top of the liquid at x. */
    private fun envelope(x: Float, base: Float, n: Int): Float {
        var top = base
        for (i in 0 until n) {
            val dx = x - bx[i]
            if (kotlin.math.abs(dx) < br[i]) top = min(top, by[i] - kotlin.math.sqrt(br[i] * br[i] - dx * dx))
        }
        return top
    }

    companion object {
        private val AGSL = """
uniform shader content;
uniform float tap;
uniform float gloss;
uniform float mode;      // 0 rainbow, 1 album, 2 mono
uniform float tint;      // porcelain tint strength
uniform float shadowAmt; // dark ring foam visibility
uniform float rimAmt;    // raised hole rims
uniform float width;
layout(color) uniform half4 c0;
layout(color) uniform half4 c1;
layout(color) uniform half4 c2;
layout(color) uniform half4 c3;

const float T = 0.5;

float4 S(float2 p) { return float4(content.eval(p)); }

// height of the porcelain surface from the channel mix
float Hgt(float4 c) {
    float a = c.a;
    if (a < 0.001) return 0.0;
    float hf = c.g / a;                         // hole interior
    float sp = c.b / a;                         // raised rims + spheres (domes)
    float mass = smoothstep(T - 0.06, T + 0.1, a);
    float pit = smoothstep(0.3, 0.75, hf);
    float dome = sqrt(clamp(sp, 0.0, 1.0));     // rounded profile
    return mass * (0.5 + 0.55 * rimAmt * dome - 0.95 * pit);
}

float3 palette(float u) {
    float p = clamp(u, 0.0, 1.0) * 3.0;
    if (p < 1.0) return mix(float3(c0.rgb), float3(c1.rgb), p);
    if (p < 2.0) return mix(float3(c1.rgb), float3(c2.rgb), p - 1.0);
    return mix(float3(c2.rgb), float3(c3.rgb), p - 2.0);
}

half4 main(float2 xy) {
    float4 c = S(xy);
    if (c.a < 0.02) return half4(0.0);
    float a = c.a;
    float hf = c.g / a;
    float sp = c.b / a;

    float3 tintC = mode < 1.5 ? palette(xy.x / width) : float3(1.0);
    float3 porcelain = mix(float3(0.97, 0.97, 0.98), float3(0.95) * tintC + 0.08, mode < 1.5 ? tint : 0.0);

    // ---- shadow-side foam: dark grey rings where only ghost holes are
    if (a < T - 0.06) {
        float ring = smoothstep(0.2, 0.7, sp);
        float pit = smoothstep(0.3, 0.8, hf);
        float g = 0.05 + 0.33 * ring * (1.0 - pit);
        float al = smoothstep(0.06, 0.3, a) * shadowAmt;
        float3 col = float3(g) * (mode < 1.5 ? mix(float3(1.0), tintC, tint * 0.6) : float3(1.0));
        return half4(half3(col * al), half(al));
    }

    // ---- porcelain: normals from a Sobel over the height field
    float s = tap;
    float tl = Hgt(S(xy + float2(-s, -s))); float tc = Hgt(S(xy + float2(0.0, -s))); float tr = Hgt(S(xy + float2(s, -s)));
    float ml = Hgt(S(xy + float2(-s, 0.0)));                                         float mr = Hgt(S(xy + float2(s, 0.0)));
    float bl = Hgt(S(xy + float2(-s, s)));  float bc = Hgt(S(xy + float2(0.0, s)));  float br = Hgt(S(xy + float2(s, s)));
    float gx = ((tr + 2.0 * mr + br) - (tl + 2.0 * ml + bl)) / (8.0 * s);
    float gy = ((bl + 2.0 * bc + br) - (tl + 2.0 * tc + tr)) / (8.0 * s);
    float3 N = normalize(float3(-gx * 16.0, -gy * 16.0, 1.0));
    float3 L = normalize(float3(-0.45, -0.7, 0.6));
    float3 V = float3(0.0, 0.0, 1.0);
    float diff = clamp(dot(N, L), 0.0, 1.0);
    float nh = max(dot(N, normalize(L + V)), 0.0);
    float spec = (pow(nh, 60.0) * 0.55 + pow(nh, 8.0) * 0.08) * gloss;

    float pit = smoothstep(0.35, 0.7, hf);
    // soft occlusion in crevices between rims and toward the silhouette
    float crevice = (1.0 - smoothstep(0.05, 0.4, sp)) * smoothstep(0.0, 0.25, hf + sp);
    float ao = 1.0 - 0.28 * crevice;
    ao *= mix(0.9, 1.0, smoothstep(T, T + 0.2, a));
    float3 col = porcelain * (0.66 + 0.4 * diff) * ao + float3(spec);

    // hole interior: black, a thin grey inner wall where it meets the rim
    float wall = 1.0 - smoothstep(0.4, 0.85, hf);
    float3 inside = float3(0.01) + float3(0.28) * wall * wall;
    col = mix(col, inside, pit);
    col += float3(pow(nh, 160.0) * 0.6 * gloss) * smoothstep(0.5, 0.95, sp);

    float edge = smoothstep(T - 0.06, T + 0.02, a);
    return half4(half3(min(col, float3(1.0)) * edge), half(edge));
}

        """.trimIndent()
    }
}
