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
import kotlin.math.sqrt

/** Live-adjustable look for Liquid obsidian (plain class: safe to hold on any API level). */
class ObsidianSettings {
    var height = 1f       // how high the liquid rises / droplets fly, × Size
    var saturation = 1.1f // rim + nebula colour saturation
    var gloss = 1f        // reflection + highlight strength
    var rimWidth = 1f     // spectrum band width
    var droplets = 1f     // amount of thrown droplets
    var nebula = 1f       // starfield/nebula visibility inside the liquid
    var viscosity = 1f    // 0.5 runny … 2 thick: how far blobs reach to fuse (field blur)
    var thickness = 1f    // depth of the resting pool
    var wobble = 1f       // surface wobble amount
    var dropSize = 1f     // droplet radius scale
    var gravity = 1f      // how fast thrown liquid falls back
    var stretch = 1f      // teardrop tail length while flying
    var flow = 1f         // sideways flow speed of the pool
    var blobs = 16        // bulges across the pool (8 … 40)
}

/**
 * "Liquid obsidian" (Android 13+): studio-lit glossy black liquid with a thermal-spectrum rim.
 *
 * Motion is strictly audio-driven: in silence the pool is a still, thin film. Pool bulges follow
 * the bands under them directly. Droplets are only thrown on detected bass onsets.
 *
 * Shading (AGSL on the blurred metaball field):
 *  - Anti-aliased surface edge (smoothstep over one pixel of field gradient), so outlines aren't jagged.
 *  - Normals from a 3×3 Sobel over a wider tap, using a dome height curve h = sqrt(q).
 *    That removes 8-bit banding and gives steep, rounded edges like real surface tension.
 *  - Studio environment reflection: a grey cyclorama, a large rectangular key softbox upper-left and a
 *    vertical strip light right, as crisp window-shaped reflections like the reference. Fresnel-
 *    weighted on near-black, plus a tight point specular for sparkle on small beads.
 *  - Thermal rim outside the edge: dark red → red → orange → yellow → cyan → blue. Hotter and
 *    narrower facing the light, with a soft bloom beyond it and a soft contact shadow cast down-right
 *    onto whatever is behind the overlay.
 *  - Interior: fbm nebula + round twinkling stars, visible through the gloss and pulsing on beats.
 *  - Album-art mode: rim runs through the art's colours dark → bright, the body is tinted by the
 *    darkest, the nebula swirls between the mid tones, and highlights lean to the brightest.
 */
@TargetApi(33)
class ObsidianRenderer(private val density: Float) {

    private val shader = RuntimeShader(AGSL)
    private val node = RenderNode("obsidian")
    private val blob = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    // Droplets are drawn black (opaque): alpha = liquid shape, red channel = "pool" vs "droplet",
    // so the shader can give the main mass the full rim and droplets a thin one.
    private val drop = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val tail = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private var time = 0f
    private var scroll = 0f
    private var lastBeat = 0f
    private var lastSnare = 0f
    private var lastHat = 0f
    private var rng = 0x2545F491

    private val dx = FloatArray(MAX_DROPS)
    private val dy = FloatArray(MAX_DROPS)
    private val dvx = FloatArray(MAX_DROPS)
    private val dvy = FloatArray(MAX_DROPS)
    private val dr = FloatArray(MAX_DROPS)
    private val alive = BooleanArray(MAX_DROPS)

    private fun rand(): Float {
        var s = rng
        s = s xor (s shl 13); s = s xor (s ushr 17); s = s xor (s shl 5)
        rng = s
        return (s ushr 8) * (1f / 16_777_216f)
    }

    private fun lum(c: Int) = 0.2126f * Color.red(c) + 0.7152f * Color.green(c) + 0.0722f * Color.blue(c)

    fun draw(
        canvas: Canvas, w: Int, h: Int, dt: Float, bands: FloatArray, level: Float, beat: Float,
        snare: Float, hat: Float,
        sizeFraction: Float, palette: IntArray?, mono: Boolean, set: ObsidianSettings,
    ) {
        if (w == 0 || h == 0 || bands.isEmpty()) return
        val wf = w.toFloat()
        val maxH = h * sizeFraction * set.height
        val regionH = min(h.toFloat(), maxH * 1.3f + 80f * density)
        val top = h - regionH
        val bottom = regionH
        val g = 2600f * density * set.gravity
        val n = bands.size
        val active = min(1f, level * 5f) // 0 in silence → no idle motion at all
        dropScale = set.dropSize * set.viscosity.coerceAtLeast(1f)
        time += dt * active               // stars, nebula and wobble freeze in silence

        // ---- droplets: thrown only on bass onsets, merge back into the pool
        val kick = beat > 0.9f && lastBeat <= 0.9f
        lastBeat = beat
        val floorH = (3f + 26f * level * set.height) * density * set.thickness
        val surface = bottom - floorH
        if (kick && set.droplets > 0f) {
            val count = ((4 + level * 12f) * set.droplets).toInt()
            repeat(count) { spawn(wf, surface, maxH, bands, g, big = true) }
        }
        // Snare → a medium splash; hi-hat → a fine spray.
        if (snare > 0.9f && lastSnare <= 0.9f && set.droplets > 0f) {
            repeat((3 * set.droplets).toInt().coerceAtLeast(1)) { spawn(wf, surface, maxH * 0.6f, bands, g, big = true) }
        }
        if (hat > 0.9f && lastHat <= 0.9f && set.droplets > 0f) {
            repeat((2 * set.droplets).toInt().coerceAtLeast(1)) { spawn(wf, surface, maxH * 0.5f, bands, g, big = false) }
        }
        lastSnare = snare
        lastHat = hat
        if (set.droplets > 0f && rand() < dt * 10f * level * level * set.droplets) {
            spawn(wf, surface, maxH, bands, g, big = false)
        }
        for (i in 0 until MAX_DROPS) {
            if (!alive[i]) continue
            dvy[i] += g * dt
            dvx[i] *= 1f - 0.5f * dt
            dx[i] += dvx[i] * dt
            dy[i] += dvy[i] * dt
            if (dx[i] < 0f || dx[i] > wf) dvx[i] = -dvx[i] * 0.5f
            dx[i] = dx[i].coerceIn(0f, wf)
            if (dvy[i] > 0f && dy[i] > surface - dr[i] * 0.2f) alive[i] = false
        }

        // ---- density field (white = pool, black = droplets; alpha = liquid)
        // The node extends past the screen on the sides and bottom so the blur never sees an
        // artificial edge there (which would draw a rim along the screen border).
        val blurDp = BLUR_DP * set.viscosity
        val m = (blurDp * density * 3f).toInt()
        node.setPosition(-m, top.toInt(), w + m, h + m)
        val rc = node.beginRecording()
        rc.translate(m.toFloat(), 0f)
        rc.drawRect(-m - 10f, surface, wf + m + 10f, bottom + m + 10f, blob)
        val poolBlobs = set.blobs.coerceIn(8, 40)
        val slot = wf / poolBlobs
        scroll = (scroll + dt * (level * 150f + beat * 80f) * density * set.flow) % (wf + 2 * slot)
        for (i in 0 until poolBlobs + 2) {
            var x = ((i * slot + scroll) % (wf + 2 * slot)) - slot
            x += sin(time * 0.8f + i * 1.9f) * slot * 0.3f * active * set.wobble
            val e = bands[((x / wf).coerceIn(0f, 1f) * (n - 1)).toInt()]
            val r = slot * 0.2f + e * maxH * 0.32f + beat * slot * 0.2f
            val cy = surface + r * 0.45f - e * maxH * 0.25f
            rc.drawCircle(x, cy, r, blob)
        }
        for (i in 0 until MAX_DROPS) {
            if (!alive[i]) continue
            val r = dr[i]
            val sp = sqrt(dvx[i] * dvx[i] + dvy[i] * dvy[i])
            val len = min(sp * 0.03f * set.stretch, r * 3.5f * set.stretch)
            if (len > 1f) {
                tail.strokeWidth = r * 1.1f
                rc.drawLine(dx[i], dy[i], dx[i] - dvx[i] / sp * len, dy[i] - dvy[i] / sp * len, tail)
            }
            rc.drawCircle(dx[i], dy[i], r, drop)
        }
        node.endRecording()

        // ---- shading uniforms
        val blur = blurDp * density
        shader.setFloatUniform("time", time)
        shader.setFloatUniform("beat", beat)
        shader.setFloatUniform("tap", max(2f, 2.5f * density))
        shader.setFloatUniform("domeH", blur * 2.2f)
        shader.setFloatUniform("mode", if (mono) 2f else if (palette != null) 1f else 0f)
        shader.setFloatUniform("sat", set.saturation)
        shader.setFloatUniform("gloss", set.gloss)
        shader.setFloatUniform("rimW", 22f * density * set.rimWidth) // px
        shader.setFloatUniform("nebAmt", set.nebula)
        shader.setFloatUniform("shadowOff", 5f * density)
        val p = (palette ?: DEFAULT_PAL).sortedBy { lum(it) }
        val last = p.size - 1
        shader.setColorUniform("c0", p[0])
        shader.setColorUniform("c1", p[last / 3])
        shader.setColorUniform("c2", p[2 * last / 3])
        shader.setColorUniform("c3", p[last])
        node.setRenderEffect(
            RenderEffect.createChainEffect(
                RenderEffect.createRuntimeShaderEffect(shader, "content"),
                RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.DECAL),
            )
        )
        canvas.drawRenderNode(node)
    }

    private var dropScale = 1f

    private fun spawn(w: Float, surface: Float, maxH: Float, bands: FloatArray, g: Float, big: Boolean) {
        val i = alive.indexOfFirst { !it }
        if (i < 0) return
        var bx = 0f
        var be = -1f
        repeat(3) {
            val x = rand() * w
            val e = bands[((x / w) * (bands.size - 1)).toInt()]
            if (e > be) { be = e; bx = x }
        }
        if (be < 0.15f) return // nothing loud enough here to throw liquid
        val apex = maxH * be * (0.6f + 0.4f * rand()) * if (big) 1f else 0.45f
        val up = sqrt(2f * g * apex)
        // Never below ~0.8 × blur radius, or the drop would vanish under the threshold.
        dr[i] = (if (big) 7.5f + 9f * rand() else 7f + 2f * rand()) * density * (0.85f + 0.4f * be) *
            dropScale.coerceAtLeast(0.6f) // below ~0.6 drops would vanish under the blur threshold
        dx[i] = bx
        dy[i] = surface + dr[i] * 0.6f
        dvx[i] = (rand() * 2f - 1f) * up * 0.22f
        dvy[i] = -up
        alive[i] = true
    }

    companion object {
        private const val MAX_DROPS = 90
        private const val POOL_BLOBS = 16
        private const val BLUR_DP = 9f
        private val DEFAULT_PAL = intArrayOf(Color.RED, Color.rgb(255, 140, 0), Color.YELLOW, Color.CYAN)

        private val AGSL = """
            uniform shader content;
            uniform float time;
            uniform float beat;
            uniform float tap;
            uniform float domeH;
            uniform float mode;
            uniform float sat;
            uniform float gloss;
            uniform float rimW;
            uniform float nebAmt;
            uniform float shadowOff;
            layout(color) uniform half4 c0;
            layout(color) uniform half4 c1;
            layout(color) uniform half4 c2;
            layout(color) uniform half4 c3;

            const float T = 0.5;

            float F(float2 p) { return float(content.eval(p).a); }

            float3 hue(float h) {
                float3 k = abs(fract(float3(h) + float3(1.0, 0.6666667, 0.3333333)) * 6.0 - 3.0);
                return clamp(k - 1.0, 0.0, 1.0);
            }

            float3 sat3(float3 c, float s) {
                float l = dot(c, float3(0.2126, 0.7152, 0.0722));
                return max(mix(float3(l), c, s), 0.0);
            }

            // s: 0 = at the surface (hot), 1 = outer edge of the band (cool)
            float3 rimColor(float s) {
                s = clamp(s, 0.0, 1.0);
                float3 c;
                if (mode < 0.5) {
                    // Reference order: deep red → red → orange → yellow → thin cyan → blue.
                    c = mix(float3(0.35, 0.0, 0.0), float3(0.95, 0.08, 0.02), smoothstep(0.0, 0.15, s));
                    c = mix(c, float3(1.0, 0.42, 0.0), smoothstep(0.12, 0.38, s));
                    c = mix(c, float3(1.0, 0.86, 0.12), smoothstep(0.36, 0.58, s));
                    c = mix(c, float3(0.15, 0.8, 1.0), smoothstep(0.6, 0.76, s));
                    c = mix(c, float3(0.12, 0.32, 0.98), smoothstep(0.78, 0.95, s));
                } else if (mode < 1.5) {
                    float p = s * 3.0;
                    if (p < 1.0) c = mix(float3(c0.rgb), float3(c1.rgb), p);
                    else if (p < 2.0) c = mix(float3(c1.rgb), float3(c2.rgb), p - 1.0);
                    else c = mix(float3(c2.rgb), float3(c3.rgb), p - 2.0);
                } else {
                    c = mix(float3(1.0), float3(0.6, 0.65, 0.72), s);
                }
                return sat3(c, sat);
            }

            float hash(float2 p) { return fract(sin(dot(p, float2(127.1, 311.7))) * 43758.5453); }

            float noise(float2 p) {
                float2 i = floor(p);
                float2 f = fract(p);
                float2 u = f * f * (3.0 - 2.0 * f);
                return mix(mix(hash(i), hash(i + float2(1.0, 0.0)), u.x),
                           mix(hash(i + float2(0.0, 1.0)), hash(i + float2(1.0, 1.0)), u.x), u.y);
            }

            float fbm(float2 p) {
                float v = 0.0;
                float a = 0.5;
                for (int i = 0; i < 4; i++) {
                    v += a * noise(p);
                    p = p * 2.03 + float2(17.0, 9.0);
                    a *= 0.5;
                }
                return v;
            }

            // Studio: grey cyclorama, rectangular key softbox upper-left, vertical strip light right.
            float3 env(float3 R) {
                float up = -R.y;
                float3 cyc = mix(float3(0.015), float3(0.62, 0.64, 0.68), smoothstep(-0.35, 0.85, up));
                float2 kb = R.xy - float2(-0.40, -0.55);
                float key = (1.0 - smoothstep(0.17, 0.20, abs(kb.x))) * (1.0 - smoothstep(0.10, 0.125, abs(kb.y)));
                float2 sb = R.xy - float2(0.60, -0.05);
                float strip = (1.0 - smoothstep(0.03, 0.045, abs(sb.x))) * (1.0 - smoothstep(0.32, 0.40, abs(sb.y)));
                return cyc * 0.5 + float3(key) * 14.0 + float3(strip) * 7.0;
            }

            half4 main(float2 xy) {
                float f = F(xy);
                float2 so = float2(0.45, 1.0) * shadowOff;
                float fs = F(xy - so);
                if (f < 0.015 && fs < T - 0.3) return half4(0.0);

                float s = tap;
                float tl = F(xy + float2(-s, -s)); float tc = F(xy + float2(0.0, -s)); float tr = F(xy + float2(s, -s));
                float ml = F(xy + float2(-s, 0.0));                                     float mr = F(xy + float2(s, 0.0));
                float bl = F(xy + float2(-s, s));  float bc = F(xy + float2(0.0, s));  float br = F(xy + float2(s, s));
                float gx = ((tr + 2.0 * mr + br) - (tl + 2.0 * ml + bl)) / (8.0 * s);
                float gy = ((bl + 2.0 * bc + br) - (tl + 2.0 * tc + tr)) / (8.0 * s);
                float glen = length(float2(gx, gy));
                float2 outward = glen > 0.000001 ? -float2(gx, gy) / glen : float2(0.0, -1.0);
                float facing = clamp(dot(outward, normalize(float2(-0.4, -0.92))) * 0.5 + 0.5, 0.0, 1.0);

                // Signed distance to the surface in pixels (+ outside), from the field gradient.
                float sd = (T - f) / max(glen, 0.0001);
                float edge = smoothstep(0.75, -0.75, sd);            // ~1 px anti-aliased edge

                // Big masses get the full rim; small droplets only a thin one, and
                // sub-threshold specks none at all (no rim-only ghosts).
                half4 cs = content.eval(xy);
                float poolK = cs.a > 0.002 ? float(cs.r / cs.a) : 0.0;
                float massK = smoothstep(0.25, 0.85, poolK);
                float rimPx = rimW * mix(0.75, 1.35, facing) * mix(0.07, 1.0, massK);
                float d = clamp(sd / rimPx, 0.0, 1.0);
                float sRim = d * mix(1.15, 0.97, facing);
                float rimA = (1.0 - smoothstep(0.9, 1.0, d)) * 0.97;
                float3 rimC = rimColor(sRim);
                float d2 = clamp(sd / (rimPx * 2.2), 0.0, 1.0);
                float bloomA = pow(1.0 - d2, 2.0) * 0.3 * step(0.0, sd);
                float3 bloomC = rimColor(0.75);
                float shA = smoothstep(T - 0.3, T + 0.1, fs) * 0.32;
                float3 outC = rimC * rimA + bloomC * bloomA * (1.0 - rimA);
                float outA = rimA + bloomA * (1.0 - rimA);
                outA = outA + shA * (1.0 - outA);

                if (edge <= 0.0) return half4(half3(outC), half(outA));

                float q = clamp((f - T) / (1.0 - T), 0.02, 1.0);
                float dhdf = 0.5 / sqrt(q) / (1.0 - T);
                float3 N = normalize(float3(-gx * dhdf * domeH, -gy * dhdf * domeH, 1.0));
                float3 V = float3(0.0, 0.0, 1.0);
                float nv = clamp(N.z, 0.0, 1.0);
                float fres = 0.05 + 0.95 * pow(1.0 - nv, 5.0);
                float3 R = reflect(-V, N);
                float3 L = normalize(float3(-0.4, -0.7, 0.6));
                float nh = max(dot(N, normalize(L + V)), 0.0);
                float spark = pow(nh, 400.0) * 3.0;

                bool album = mode > 0.5 && mode < 1.5;
                float3 shine = album ? mix(float3(1.0), float3(c3.rgb), 0.22) : float3(1.0);
                float3 body = album ? float3(c0.rgb) * 0.08 + 0.004 : float3(0.006);

                float depth = smoothstep(T + 0.15, 0.97, f) * nebAmt;
                float2 cell = floor(xy / 7.0);
                float hs = hash(cell);
                float2 off = float2(hash(cell + 3.1), hash(cell + 7.7)) * 0.6 + 0.2;
                float star = step(0.985, hs) * smoothstep(0.16, 0.0, length(fract(xy / 7.0) - off))
                           * (0.6 + 0.4 * sin(time * 2.5 + hs * 50.0));
                float neb = fbm(xy * 0.0045 + float2(time * 0.02, -time * 0.015));
                neb = smoothstep(0.55, 0.9, neb);
                float3 nebC = album ? mix(float3(c1.rgb), float3(c2.rgb), fbm(xy * 0.003 + 5.0))
                                    : mix(float3(0.05, 0.15, 0.6), float3(0.2, 0.75, 1.0), neb);
                float3 voidC = (float3(star) * shine + sat3(nebC, sat) * neb * (0.45 + 0.7 * beat)) * depth;

                float seam = 1.0 - smoothstep(T, T + 0.05, f);
                float3 inC = body + voidC * (1.0 - fres)
                           + shine * env(R) * fres * gloss
                           + shine * spark * gloss
                           + rimColor(0.0) * seam * 0.6;
                inC = min(inC, float3(1.0));

                float3 col = inC * edge + outC * (1.0 - edge);
                float a = edge + outA * (1.0 - edge);
                return half4(half3(col), half(a));
            }
        """.trimIndent()
    }
}
