package com.pulse.overlay

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Follows the melody in the full mix, for any genre. Two methods run side by side:
 *  - Lead and bass pitch: harmonic summation. Each candidate note (1/8-semitone grid) scores the
 *    whitened spectrum at its first harmonics, weighted 0.84^(h-1). Upper harmonics give
 *    semitone accuracy despite the ~23 Hz FFT bins. A continuity bonus keeps the line from
 *    jumping between voices, and a peakiness confidence marks frames where no clear note sounds.
 *  - Chroma: the energy of the 12 note names (C … B), stable even in dense mixes where no single
 *    line dominates (EDM, rock walls of sound).
 * Consumers read [snapshot]. The "note" field picks the confident lead pitch, else the strongest
 * chroma class, so the colour still follows the music when the line is unclear.
 */
class MelodyTracker {
    class Snapshot(
        @JvmField val pitch: Float,      // MIDI note (float) of the lead line, NaN if none
        @JvmField val conf: Float,       // 0..1
        @JvmField val bass: Float,       // MIDI note of the bass line, NaN if none
        @JvmField val bassConf: Float,
        @JvmField val chroma: FloatArray,// 12 values 0..1, C = 0
        @JvmField val noteClass: Int,    // 0..11, the note the colour should follow (-1 = nothing)
        @JvmField val tNanos: Long,
    )

    @Volatile var snapshot = Snapshot(Float.NaN, 0f, Float.NaN, 0f, FloatArray(12), -1, 0L)
    @Volatile var leadLowHz = 110f
    @Volatile var leadHighHz = 1100f
    @Volatile var sensitivity = 0.5f      // 0 strict … 1 shows uncertain notes too

    private var whitened = FloatArray(0)
    private var tmp = FloatArray(0)
    private var prefix = FloatArray(0)
    private var prevLead = Float.NaN
    private var prevBass = Float.NaN
    private val chroma = FloatArray(12)
    private val chromaSmooth = FloatArray(12)

    fun process(left: FloatArray, right: FloatArray?, binHz: Float, silent: Boolean, dt: Float, now: Long) {
        val n = left.size
        if (silent || n < 16) {
            snapshot = Snapshot(Float.NaN, 0f, Float.NaN, 0f, FloatArray(12), -1, now)
            prevLead = Float.NaN; prevBass = Float.NaN
            return
        }
        if (whitened.size != n) { whitened = FloatArray(n); tmp = FloatArray(n) }
        // 1. compress (sqrt) and mono-mix
        for (k in 0 until n) tmp[k] = sqrt(if (right != null) (left[k] + right[k]) * 0.5f else left[k])
        // 2. whiten: divide by a running ±8-bin local mean, keep only what pokes above it
        val r = 8
        if (prefix.size != n + 1) prefix = FloatArray(n + 1)
        for (k in 0 until n) prefix[k + 1] = prefix[k] + tmp[k]
        for (k in 0 until n) {
            val lo = max(0, k - r); val hi = min(n - 1, k + r)
            val env = (prefix[hi + 1] - prefix[lo]) / (hi - lo + 1) + 1e-9f
            whitened[k] = max(tmp[k] / env - 1f, 0f)
        }

        // 3. lead and bass lines
        val (lead, lc) = harmonicSum(binHz, leadLowHz, leadHighHz, 8, prevLead)
        val (bass, bc) = harmonicSum(binHz, 35f, 250f, 6, prevBass)
        val thr = 3.4f - 1.6f * sensitivity.coerceIn(0f, 1f)        // peakiness needed for a voiced note
        val leadConf = ((lc - thr) / 3.5f).coerceIn(0f, 1f)
        val bassConf = ((bc - thr) / 3.5f).coerceIn(0f, 1f)
        prevLead = if (leadConf > 0f) lead else Float.NaN
        prevBass = if (bassConf > 0f) bass else Float.NaN

        // 4. chroma over 80 Hz … 4 kHz
        chroma.fill(0f)
        val k0 = max(1, (80f / binHz).toInt()); val k1 = min(n - 1, (4000f / binHz).toInt())
        for (k in k0..k1) {
            val w = whitened[k]; if (w <= 0f) continue
            val midi = 69f + 12f * log2(k * binHz / 440f)
            val pc = ((midi % 12f) + 12f) % 12f
            val i0 = pc.toInt() % 12; val fr = pc - pc.toInt()
            chroma[i0] += w * w * (1 - fr); chroma[(i0 + 1) % 12] += w * w * fr
        }
        var cm = 1e-9f; for (v in chroma) cm = max(cm, v)
        val a = 1f - exp(-dt / 0.12f)
        var best = 0f; var bi = -1
        for (i in 0 until 12) {
            chromaSmooth[i] += (chroma[i] / cm - chromaSmooth[i]) * a
            if (chromaSmooth[i] > best) { best = chromaSmooth[i]; bi = i }
        }
        val note = if (leadConf > 0.15f) ((lead.roundToInt() % 12) + 12) % 12 else bi
        snapshot = Snapshot(
            if (leadConf > 0f) lead else Float.NaN, leadConf,
            if (bassConf > 0f) bass else Float.NaN, bassConf,
            chromaSmooth.copyOf(), note, now,
        )
    }

    /** Best candidate (MIDI) and its peakiness (best salience / mean salience). */
    private fun harmonicSum(binHz: Float, lo: Float, hi: Float, harmonics: Int, prev: Float): Pair<Float, Float> {
        val steps = 8
        val count = (log2(hi / lo) * 12 * steps).toInt()
        var sum = 0f; var bestS = -1f; var bestRaw = 0f; var bestMidi = Float.NaN
        val n = whitened.size
        for (i in 0 until count) {
            val f0 = lo * 2f.pow(i / (12f * steps))
            var s = 0f; var wgt = 1f
            for (h in 1..harmonics) {
                val b = h * f0 / binHz
                if (b >= n - 1) break
                val j = b.toInt(); val fr = b - j
                s += wgt * (whitened[j] * (1 - fr) + whitened[j + 1] * fr)
                wgt *= 0.84f
            }
            sum += s
            val midi = 69f + 12f * log2(f0 / 440f)
            val bonus = if (prev.isNaN()) 1f else 1f + 0.25f * exp(-((midi - prev) / 2f).let { it * it })
            if (s * bonus > bestS) { bestS = s * bonus; bestRaw = s; bestMidi = midi }
        }
        val mean = sum / max(1, count) + 1e-6f
        return Pair(bestMidi, bestRaw / mean)
    }

    private fun log2(x: Float) = (ln(x.toDouble()) / LN2).toFloat()

    companion object {
        private val LN2 = ln(2.0)
        val NAMES = arrayOf("C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B")
    }
}
