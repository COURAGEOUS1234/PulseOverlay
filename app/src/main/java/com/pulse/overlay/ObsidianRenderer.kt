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

/**
 * "Liquid obsidian" (Android 13+): glossy black liquid metaballs with a thermal-spectrum rim.
 *
 * Pipeline per frame:
 *  1. Draw a white density field into a RenderNode limited to the bottom strip: a flowing pool of
 *     blobs (driven by the bands) plus beat-thrown droplets drawn as teardrops (head + thinner
 *     tail along velocity) that pinch off the pool and merge back in.
 *  2. Blur it (metaball field), then an AGSL shader reads the blurred alpha:
 *     - outside the surface: a thin spectrum band, black → red → orange → yellow → cyan → blue,
 *       hotter and narrower on the side facing the light, fading out like a glow;
 *     - inside: near-black liquid lit from the field's gradient as a height map: a sharp
 *       specular highlight, a broad soft one, Fresnel rim, softbox sky reflection;
 *     - deep inside: a faint starfield and nebula seen "through" the glossy surface,
 *       pulsing with the beat.
 */
@TargetApi(33)
class ObsidianRenderer(private val density: Float) {

    private val shader = RuntimeShader(AGSL)
    private val node = RenderNode("obsidian")
    private val blob = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val tail = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private var time = 0f
    private var scroll = 0f
    private var lastBeat = 0f
    private var rng = 0x2545F491

    // Droplets (fixed pool, recycled; they always start inside the liquid).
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

    /**
     * @param palette 4 album-art stops, or null
     * @param mono plain-white mode → silver rim
     */
    fun draw(
        canvas: Canvas, w: Int, h: Int, dt: Float, bands: FloatArray, level: Float, beat: Float,
        sizeFraction: Float, palette: IntArray?, mono: Boolean,
    ) {
        if (w == 0 || h == 0 || bands.isEmpty()) return
        time += dt
        val wf = w.toFloat()
        val maxH = h * sizeFraction
        val regionH = min(h.toFloat(), maxH * 1.25f + 60f * density)
        val top = h - regionH
        val bottom = regionH // local coords inside the node
        val g = 2600f * density
        val n = bands.size

        // ---- simulate droplets
        val kick = beat > 0.9f && lastBeat <= 0.9f
        lastBeat = beat
        val floorH = (10f + 30f * level) * density
        val surface = bottom - floorH
        if (kick) {
            val count = 4 + (level * 12f).toInt()
            repeat(count) { spawn(wf, surface, maxH, bands, g, big = true) }
        }
        // Continuous spray from loud regions.
        if (rand() < dt * 12f * level) spawn(wf, surface, maxH, bands, g, big = false)
        for (i in 0 until MAX_DROPS) {
            if (!alive[i]) continue
            dvy[i] += g * dt
            dvx[i] *= 1f - 0.5f * dt
            dx[i] += dvx[i] * dt
            dy[i] += dvy[i] * dt
            if (dx[i] < 0f || dx[i] > wf) dvx[i] = -dvx[i] * 0.5f
            dx[i] = dx[i].coerceIn(0f, wf)
            if (dvy[i] > 0f && dy[i] > surface - dr[i] * 0.2f) alive[i] = false // merged back in
        }

        // ---- record the density field
        node.setPosition(0, top.toInt(), w, h)
        val rc = node.beginRecording()
        rc.drawRect(-20f, surface, wf + 20f, bottom + 40f * density, blob)
        val slot = wf / POOL_BLOBS
        scroll = (scroll + dt * (14f + level * 160f + beat * 90f) * density) % (wf + 2 * slot)
        for (i in 0 until POOL_BLOBS + 2) {
            var x = ((i * slot + scroll) % (wf + 2 * slot)) - slot
            x += sin(time * 0.8f + i * 1.9f) * slot * 0.3f
            val e = bands[((x / wf).coerceIn(0f, 1f) * (n - 1)).toInt()]
            val r = slot * 0.42f + e * maxH * 0.32f + beat * slot * 0.25f
            val cy = surface + r * 0.35f - e * maxH * 0.22f + sin(time * 1.4f + i) * 2f * density
            rc.drawCircle(x, cy, r, blob)
        }
        for (i in 0 until MAX_DROPS) {
            if (!alive[i]) continue
            val r = dr[i]
            val sp = sqrt(dvx[i] * dvx[i] + dvy[i] * dvy[i])
            val len = min(sp * 0.035f, r * 4f)
            if (len > 1f) {
                // Teardrop: tail trails behind the head, thinner than it.
                tail.strokeWidth = r * 1.15f
                rc.drawLine(dx[i], dy[i], dx[i] - dvx[i] / sp * len, dy[i] - dvy[i] / sp * len, tail)
            }
            rc.drawCircle(dx[i], dy[i], r, blob)
        }
        node.endRecording()

        // ---- shade
        shader.setFloatUniform("time", time)
        shader.setFloatUniform("beat", beat)
        shader.setFloatUniform("px", max(1.5f, 1.5f * density))
        shader.setFloatUniform("nscale", BLUR_DP * density * 0.9f)
        shader.setFloatUniform("mode", if (mono) 2f else if (palette != null) 1f else 0f)
        val p = (palette ?: DEFAULT_PAL).sortedBy { lum(it) }
        shader.setColorUniform("c0", p[0])
        shader.setColorUniform("c1", p[1 % p.size])
        shader.setColorUniform("c2", p[2 % p.size])
        shader.setColorUniform("c3", p[3 % p.size])
        // Uniforms are captured when the effect is created, so rebuild it each frame (cheap).
        node.setRenderEffect(
            RenderEffect.createChainEffect(
                RenderEffect.createRuntimeShaderEffect(shader, "content"),
                RenderEffect.createBlurEffect(BLUR_DP * density, BLUR_DP * density, Shader.TileMode.DECAL),
            )
        )
        canvas.drawRenderNode(node)
    }

    private fun lum(c: Int) = 0.2126f * Color.red(c) + 0.7152f * Color.green(c) + 0.0722f * Color.blue(c)

    private fun spawn(w: Float, surface: Float, maxH: Float, bands: FloatArray, g: Float, big: Boolean) {
        val i = alive.indexOfFirst { !it }
        if (i < 0) return
        // Prefer louder spots: best of 3 random positions.
        var bx = 0f
        var be = -1f
        repeat(3) {
            val x = rand() * w
            val e = bands[((x / w) * (bands.size - 1)).toInt()]
            if (e > be) { be = e; bx = x }
        }
        val apex = maxH * (0.25f + 0.75f * be) * (0.6f + 0.4f * rand()) * if (big) 1f else 0.5f
        val up = sqrt(2f * g * apex)
        dr[i] = (if (big) 7f + 9f * rand() else 5f + 3f * rand()) * density * (0.7f + 0.5f * be)
        dx[i] = bx
        dy[i] = surface + dr[i] * 0.6f // starts inside the liquid, so it necks and pinches off
        dvx[i] = (rand() * 2f - 1f) * up * 0.25f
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
            uniform float px;
            uniform float nscale;
            uniform float mode;
            layout(color) uniform half4 c0;
            layout(color) uniform half4 c1;
            layout(color) uniform half4 c2;
            layout(color) uniform half4 c3;

            const float T = 0.5;
            const float BAND = 0.22;

            float fieldAt(float2 p) { return float(content.eval(p).a); }

            float3 hue(float h) {
                float3 k = abs(fract(float3(h) + float3(1.0, 0.6666667, 0.3333333)) * 6.0 - 3.0);
                return clamp(k - 1.0, 0.0, 1.0);
            }

            float3 edgeColor(float s) {
                s = clamp(s, 0.0, 1.0);
                if (mode < 0.5) return hue(s * 0.64);          // red → orange → yellow → green → cyan → blue
                if (mode < 1.5) {
                    float p = s * 3.0;
                    if (p < 1.0) return mix(float3(c0.rgb), float3(c1.rgb), p);
                    if (p < 2.0) return mix(float3(c1.rgb), float3(c2.rgb), p - 1.0);
                    return mix(float3(c2.rgb), float3(c3.rgb), p - 2.0);
                }
                return mix(float3(1.0), float3(0.55, 0.6, 0.68), s); // silver
            }

            float hash(float2 p) { return fract(sin(dot(p, float2(127.1, 311.7))) * 43758.5453); }

            float noise(float2 p) {
                float2 i = floor(p);
                float2 f = fract(p);
                float2 u = f * f * (3.0 - 2.0 * f);
                return mix(mix(hash(i), hash(i + float2(1.0, 0.0)), u.x),
                           mix(hash(i + float2(0.0, 1.0)), hash(i + float2(1.0, 1.0)), u.x), u.y);
            }

            half4 main(float2 xy) {
                float f = fieldAt(xy);
                if (f < T - BAND) return half4(0.0);

                float gx = fieldAt(xy + float2(px, 0.0)) - fieldAt(xy - float2(px, 0.0));
                float gy = fieldAt(xy + float2(0.0, px)) - fieldAt(xy - float2(0.0, px));
                float glen = length(float2(gx, gy));
                float2 outward = glen > 0.00001 ? -float2(gx, gy) / glen : float2(0.0, -1.0);
                float2 light2 = normalize(float2(-0.35, -0.94));     // upper-left key light
                float facing = clamp(dot(outward, light2) * 0.5 + 0.5, 0.0, 1.0);

                // Outside the surface: thin thermal rim that glows outward.
                if (f < T) {
                    float d = (T - f) / BAND;
                    float s = d * mix(1.15, 0.55, facing);           // hotter/narrower toward the light
                    float a = pow(1.0 - d, 1.6) * 0.95;
                    return half4(half3(edgeColor(s) * a), half(a));
                }

                // Inside: glossy black liquid, field gradient used as a height map.
                float3 N = normalize(float3(-gx * nscale / (2.0 * px), -gy * nscale / (2.0 * px), 1.0));
                float3 L = normalize(float3(-0.35, -0.75, 0.65));
                float3 V = float3(0.0, 0.0, 1.0);
                float3 H = normalize(L + V);
                float nh = max(dot(N, H), 0.0);
                float spec = pow(nh, 140.0) * 1.8 + pow(nh, 16.0) * 0.10;
                float fres = 0.04 + 0.96 * pow(1.0 - clamp(N.z, 0.0, 1.0), 5.0);
                float3 R = reflect(-V, N);
                float sky = smoothstep(-0.1, 0.9, -R.y);
                float env = (0.05 + 0.6 * sky) * fres + 0.015;

                // Deep inside: stars and nebula behind the gloss.
                float depth = smoothstep(T + 0.12, 0.98, f);
                float h = hash(floor(xy / 5.0));
                float star = step(0.994, h) * (0.55 + 0.45 * sin(time * 3.0 + h * 60.0));
                float neb = noise(xy * 0.004 + float2(time * 0.03, 0.0)) * noise(xy * 0.009 - float2(0.0, time * 0.02));
                bool album = mode > 0.5 && mode < 1.5;
                // Album mode: nebula swirls between two art colours, stars take the brightest accent.
                float swirl = noise(xy * 0.006 + float2(0.0, time * 0.05));
                float3 nebCol = album ? mix(float3(c1.rgb), float3(c2.rgb), swirl) : float3(0.15, 0.45, 1.0);
                float3 starCol = album ? mix(float3(1.0), float3(c3.rgb), 0.5) : float3(1.0);
                float3 voidCol = (starCol * star + nebCol * neb * (0.35 + 0.6 * beat)) * depth;

                // Body: near-black, tinted toward the art's darkest colour; reflections carry a hint of its accent.
                float3 body = album ? float3(c0.rgb) * 0.10 + 0.006 : float3(0.012);
                float3 shine = album ? mix(float3(1.0), float3(c3.rgb), 0.25) : float3(1.0);

                // Hot seam just inside the boundary, continuous with the outer rim.
                float seam = 1.0 - smoothstep(T, T + 0.06, f);
                float3 col = body + voidCol + edgeColor(0.0) * seam * 0.55 + shine * (env + spec);
                return half4(half3(col), 1.0);
            }
        """.trimIndent()
    }
}
