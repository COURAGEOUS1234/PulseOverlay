package com.pulse.overlay

import android.os.SystemClock
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Turns raw FFT frames into log-spaced, auto-gained, smoothed bands in 0..1, per stereo channel.
 * Written from the audio thread, read from the UI thread via volatile array swaps.
 *
 * - Stereo: [bandsL]/[bandsR] share one auto-gain so loudness stays comparable; [bands] is their mean.
 * - Shape: 3-tap smoothing across neighbouring bands (one coherent form, not jagged spikes), and
 *   adaptive balance that nudges each band toward the overall average over a few seconds so treble
 *   isn't dwarfed by bass (strength = [balance]).
 * - Drums: three onset envelopes from separate regions: kick (< 150 Hz) → [beat],
 *   snare (1.5–4 kHz) → [snare], hi-hats (7–16 kHz) → [hat]. Each jumps to 1 on a hit and decays.
 */
class SpectrumProcessor(private val bandCount: Int = 64) : FrameSink {

    @Volatile var bands: FloatArray = FloatArray(bandCount)
        private set
    @Volatile var bandsL: FloatArray = FloatArray(bandCount)
        private set
    @Volatile var bandsR: FloatArray = FloatArray(bandCount)
        private set
    @Volatile var wave: FloatArray = FloatArray(WAVE_POINTS)
        private set

    /** Kick-drum envelope (0..1). Kept as `beat` because every theme already uses it. */
    @Volatile var beat = 0f
        private set
    @Volatile var snare = 0f
        private set
    @Volatile var hat = 0f
        private set

    /** Mean band level 0..1. */
    @Volatile var level = 0f
        private set

    /** How fast bands fall after a peak (units/s). Higher = snappier, tighter to the audio. */
    @Volatile var decayPerSec = 3f

    /** Absolute silence gate (linear magnitude, before any gain). Set per source by the service. */
    @Volatile var gate = 0.000056f

    /** 0 = raw spectrum, 1 = strongly equalised toward the average shape. */
    @Volatile var balance = 0.6f

    // ---- diagnostics
    @Volatile var diagPeakDb = -200f
    @Volatile var diagGated = false
    @Volatile var diagGainFloorDb = 0f
    @Volatile var diagFrames = 0L

    @Volatile var lastFrameNanos = 0L
        private set

    /** Melody / bass line / note-class follower (see MelodyTracker). */
    val melody = MelodyTracker()
    @Volatile var melodyEnabled = false

    private val smoothL = FloatArray(bandCount)
    private val smoothR = FloatArray(bandCount)
    private val rawL = FloatArray(bandCount)
    private val rawR = FloatArray(bandCount)
    private val tmp = FloatArray(bandCount)
    private val vMono = FloatArray(bandCount)
    private val meanDb = FloatArray(bandCount) { -60f }
    private var peakDb = PEAK_FLOOR_DB
    private var lastNanos = 0L

    private val edges = FloatArray(bandCount + 1) {
        MIN_HZ * (MAX_HZ / MIN_HZ).pow(it.toFloat() / bandCount)
    }
    private val tilt = FloatArray(bandCount) {
        val centre = sqrt(edges[it] * edges[it + 1])
        TILT_DB_PER_OCTAVE * log2(centre / MIN_HZ)
    }
    private val kickRange = region(0f, 150f)
    private val snareRange = region(1500f, 4000f)
    private val hatRange = region(7000f, 16000f)

    private val kick = Onset(jump = 0.12f, min = 0.3f, gapNs = 150_000_000L, avgSec = 0.45f, decaySec = 0.18f)
    private val snareOn = Onset(jump = 0.14f, min = 0.35f, gapNs = 120_000_000L, avgSec = 0.35f, decaySec = 0.14f)
    private val hatOn = Onset(jump = 0.10f, min = 0.25f, gapNs = 60_000_000L, avgSec = 0.25f, decaySec = 0.09f)

    /** Geometric centre frequency of band [i] (for the HUD's peak readout). */
    fun bandCenterHz(i: Int): Float = sqrt(edges[i.coerceIn(0, bandCount - 1)] * edges[i.coerceIn(0, bandCount - 1) + 1])

    private fun region(lo: Float, hi: Float): IntRange {
        val a = (0 until bandCount).firstOrNull { edges[it + 1] > lo } ?: 0
        val b = (0 until bandCount).lastOrNull { edges[it] < hi } ?: (bandCount - 1)
        return a..max(a, b)
    }

    private class Onset(val jump: Float, val min: Float, val gapNs: Long, val avgSec: Float, val decaySec: Float) {
        var avg = 0f
        var env = 0f
        var last = 0L
        fun update(x: Float, dt: Float, now: Long): Float {
            env *= exp(-dt / decaySec)
            if (x - avg > jump && x > min && now - last > gapNs) { env = 1f; last = now }
            avg += (x - avg) * (1f - exp(-dt / avgSec))
            return env
        }
    }

    override fun onFrame(left: FloatArray, right: FloatArray?, binHz: Float, waveform: FloatArray) {
        val now = SystemClock.elapsedRealtimeNanos()
        lastFrameNanos = now
        val dt = if (lastNanos == 0L) 0.016f else ((now - lastNanos) / 1e9f).coerceIn(0.001f, 0.2f)
        lastNanos = now

        val maxBin = left.size - 1
        if (maxBin < 1 || binHz <= 0f) return
        val r = right ?: left
        var rawMax = 0f
        for (k in 1..maxBin) rawMax = max(rawMax, max(left[k], r[k]))
        val silent = rawMax < gate
        diagPeakDb = 20f * log10(rawMax + 1e-9f)
        diagGated = silent
        diagFrames++

        if (melodyEnabled) melody.process(left, right, binHz, silent, dt, now)
        bandDb(left, binHz, maxBin, rawL, silent)
        bandDb(r, binHz, maxBin, rawR, silent)
        smoothAcross(rawL)
        smoothAcross(rawR)

        // Adaptive balance: learn each band's typical level, pull it toward the overall average.
        if (!silent) {
            val k = 1f - exp(-dt / BALANCE_SEC)
            var all = 0f
            for (b in 0 until bandCount) {
                meanDb[b] += ((rawL[b] + rawR[b]) * 0.5f - meanDb[b]) * k
                all += meanDb[b]
            }
            all /= bandCount
            for (b in 0 until bandCount) {
                val adj = balance * 0.6f * (meanDb[b] - all)
                rawL[b] -= adj
                rawR[b] -= adj
            }
        }

        var frameMax = -120f
        for (b in 0 until bandCount) frameMax = max(frameMax, max(rawL[b], rawR[b]))
        peakDb = max(frameMax, peakDb - PEAK_RELEASE_DB_PER_SEC * dt).coerceAtLeast(PEAK_FLOOR_DB)
        val bottom = peakDb - RANGE_DB
        diagGainFloorDb = bottom

        val attack = 1f - exp(-dt / ATTACK_SEC)
        val decay = decayPerSec * dt
        for (b in 0 until bandCount) {
            val vl = ((rawL[b] - bottom) / RANGE_DB).coerceIn(0f, 1f)
            val vr = ((rawR[b] - bottom) / RANGE_DB).coerceIn(0f, 1f)
            vMono[b] = (vl + vr) * 0.5f
            smoothL[b] = if (vl > smoothL[b]) smoothL[b] + (vl - smoothL[b]) * attack else max(vl, smoothL[b] - decay)
            smoothR[b] = if (vr > smoothR[b]) smoothR[b] + (vr - smoothR[b]) * attack else max(vr, smoothR[b] - decay)
        }
        bandsL = smoothL.copyOf()
        bandsR = smoothR.copyOf()
        bands = FloatArray(bandCount) { (smoothL[it] + smoothR[it]) * 0.5f }

        // Drums use the unsmoothed level for sharp transients.
        beat = kick.update(mean(vMono, kickRange), dt, now)
        snare = snareOn.update(mean(vMono, snareRange), dt, now)
        hat = hatOn.update(mean(vMono, hatRange), dt, now)
        level = bands.average().toFloat()

        if (waveform.isNotEmpty()) {
            val step = waveform.size.toFloat() / WAVE_POINTS
            wave = FloatArray(WAVE_POINTS) { waveform[(it * step).toInt().coerceAtMost(waveform.size - 1)] }
        }
    }

    private fun bandDb(m: FloatArray, binHz: Float, maxBin: Int, out: FloatArray, silent: Boolean) {
        for (b in 0 until bandCount) {
            if (silent) { out[b] = -200f; continue }
            val lo = (edges[b] / binHz).toInt().coerceIn(1, maxBin)
            val hi = (edges[b + 1] / binHz).toInt().coerceIn(lo, maxBin)
            var v = 0f
            for (k in lo..hi) v = max(v, m[k])
            out[b] = 20f * log10(v + 1e-7f) + tilt[b]
        }
    }

    /** [0.25, 0.5, 0.25] across neighbouring bands. */
    private fun smoothAcross(a: FloatArray) {
        for (b in 0 until bandCount) {
            val l = a[max(0, b - 1)]
            val r = a[minOf(bandCount - 1, b + 1)]
            tmp[b] = 0.25f * l + 0.5f * a[b] + 0.25f * r
        }
        tmp.copyInto(a)
    }

    private fun mean(a: FloatArray, r: IntRange): Float {
        var s = 0f
        for (i in r) s += a[i]
        return s / (r.last - r.first + 1)
    }

    companion object {
        const val WAVE_POINTS = 128
        private const val MIN_HZ = 40f
        private const val MAX_HZ = 16_000f
        private const val RANGE_DB = 42f
        private const val PEAK_FLOOR_DB = -66f
        private const val PEAK_RELEASE_DB_PER_SEC = 6f
        private const val TILT_DB_PER_OCTAVE = 3f
        private const val ATTACK_SEC = 0.025f
        private const val BALANCE_SEC = 4f
    }
}
