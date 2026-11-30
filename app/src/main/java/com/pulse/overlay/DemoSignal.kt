package com.pulse.overlay

import android.os.Handler
import android.os.Looper
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Synthetic 122 BPM groove for the settings preview, so themes can be judged without music:
 * kick on every beat, snare on 2 and 4, hi-hats on eighths (panned left/right), a slowly
 * moving pad in the mids and a bass line. Fed straight into a [SpectrumProcessor] at ~60 Hz.
 */
class DemoSignal(private val sink: FrameSink) {
    private val handler = Handler(Looper.getMainLooper())
    private val bins = 1024
    private val binHz = 48_000f / 2048f
    private val left = FloatArray(bins)
    private val right = FloatArray(bins)
    private val wave = FloatArray(2048)
    private var t0 = 0L
    private var running = false

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            frame((System.nanoTime() - t0) / 1e9f)
            handler.postDelayed(this, 16)
        }
    }

    fun start() {
        if (running) return
        running = true
        t0 = System.nanoTime()
        handler.post(tick)
    }

    fun stop() {
        running = false
        handler.removeCallbacks(tick)
    }

    private fun frame(t: Float) {
        val beat = 60f / 122f
        val phase = (t % beat) / beat                     // 0..1 within the beat
        val beatIdx = (t / beat).toInt()
        val kick = exp(-phase * 9f)
        val snare = if (beatIdx % 2 == 1) exp(-phase * 12f) else 0f
        val eighth = ((t / (beat / 2f)) % 1f)
        val hat = exp(-eighth * 18f)
        val hatLeft = ((t / (beat / 2f)).toInt() % 2 == 0)
        val pad = 0.5f + 0.5f * sin(t * 0.35f)
        val bassNote = 55f * (1f + 0.25f * ((beatIdx / 4) % 3))

        for (k in 1 until bins) {
            val f = k * binHz
            var m = 0.0004f
            if (f in 40f..130f) m += 0.45f * kick * bump(f, 60f, 35f)
            m += 0.12f * bump(f, bassNote, 12f) + 0.06f * bump(f, bassNote * 2f, 15f)
            if (f in 200f..3000f) m += 0.035f * pad * (0.6f + 0.4f * sin(f * 0.004f + t * 1.7f))
            if (f in 1500f..4500f) m += 0.12f * snare
            left[k] = m
            right[k] = m
            if (f in 6500f..16000f) {
                val h = 0.05f * hat
                if (hatLeft) { left[k] += h; right[k] += h * 0.3f } else { right[k] += h; left[k] += h * 0.3f }
            }
        }
        for (i in wave.indices) {
            val tt = t + i / 48_000f
            wave[i] = (0.6f * kick * sin(2f * PI.toFloat() * 60f * tt) + 0.2f * sin(2f * PI.toFloat() * bassNote * tt))
        }
        sink.onFrame(left, right, binHz, wave)
    }

    private fun bump(f: Float, centre: Float, width: Float): Float {
        val d = (f - centre) / width
        return exp(-d * d)
    }
}
