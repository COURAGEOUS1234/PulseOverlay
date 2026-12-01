package com.pulse.overlay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.audiofx.AudioEffect
import android.media.audiofx.BassBoost
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.PresetReverb
import android.media.audiofx.Virtualizer
import android.os.Build
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.pow

/**
 * Audio sessions announced by music players (ACTION_OPEN/CLOSE_AUDIO_EFFECT_CONTROL_SESSION).
 * Used both to attach the EQ and, for apps that block screen capture, to visualise their stream.
 * Shared by the manifest receiver (works while the app isn't running, where Android allows it)
 * and the service's runtime receiver.
 */
object AudioSessions {
    /** session id → package name, most recent last. */
    val open = ConcurrentHashMap<Int, String>()
    @Volatile var latest: Int = 0
        private set
    private val listeners = mutableListOf<() -> Unit>()

    fun onIntent(intent: Intent) {
        val id = intent.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, AudioEffect.ERROR)
        if (id <= 0) return
        val pkg = intent.getStringExtra(AudioEffect.EXTRA_PACKAGE_NAME) ?: "?"
        when (intent.action) {
            AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION -> { open[id] = pkg; latest = id }
            AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION -> {
                open.remove(id)
                if (latest == id) latest = open.keys.lastOrNull() ?: 0
            }
        }
        synchronized(listeners) { listeners.toList() }.forEach { it() }
    }

    fun listen(l: () -> Unit) = synchronized(listeners) { listeners += l }
    fun unlisten(l: () -> Unit) = synchronized(listeners) { listeners -= l }

    val filter = IntentFilter().apply {
        addAction(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)
        addAction(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION)
    }
}

/** Manifest receiver for session broadcasts. */
class SessionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = AudioSessions.onIntent(intent)
}

/** Everything the Sound tab controls. Gains in dB, times in ms. */
class SoundSettings {
    var enabled = false
    var bands = 16                     // 8, 16, 32 or 64
    var gains = FloatArray(64)         // per band, −12…+12 dB (first [bands] used)
    var preamp = 0f                    // −12…+12 dB input gain
    var compEnabled = false
    var compThreshold = -18f           // dBFS
    var compRatio = 3f                 // :1
    var compAttack = 10f
    var compRelease = 120f
    var compKnee = 6f
    var compMakeup = 0f
    var limiterEnabled = true
    var limiterThreshold = -1f
    var bass = 0f                      // 0…1
    var width = 0f                     // 0…1 (virtualizer)
    var loudness = 0f                  // 0…12 dB
    var reverb = 0                     // 0 = off, else PresetReverb preset 1..6
    var global = false                 // also try session 0 (many ROMs refuse)
}

/**
 * Applies [SoundSettings] to every announced session (and optionally the global mix) using
 * DynamicsProcessing (preamp → pre-EQ with 8–64 log-spaced bands → compressor → limiter), plus
 * BassBoost, Virtualizer, LoudnessEnhancer and PresetReverb. Reports per-session status.
 */
class SoundEngine(private val context: Context) {
    private class Chain(
        val dp: DynamicsProcessing?, val bass: BassBoost?, val virt: Virtualizer?,
        val loud: LoudnessEnhancer?, val rev: PresetReverb?, var bands: Int,
    )

    private val chains = HashMap<Int, Chain>()
    @Volatile var status: String = "off"
        private set
    var settings = SoundSettings()
    private val sessionListener: () -> Unit = { android.os.Handler(android.os.Looper.getMainLooper()).post { sync() } }
    private val runtimeReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = AudioSessions.onIntent(i)
    }
    private var registered = false

    fun start() {
        if (!registered) {
            registered = true
            if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(runtimeReceiver, AudioSessions.filter, Context.RECEIVER_EXPORTED)
            else context.registerReceiver(runtimeReceiver, AudioSessions.filter)
            AudioSessions.listen(sessionListener)
        }
        sync()
    }

    fun stop() {
        if (registered) {
            registered = false
            runCatching { context.unregisterReceiver(runtimeReceiver) }
            AudioSessions.unlisten(sessionListener)
        }
        chains.keys.toList().forEach { release(it) }
        status = "off"
        lastStatus = status
    }

    /** Re-applies settings; attaches to new sessions and drops closed ones. */
    fun sync() {
        val s = settings
        val wanted = if (!s.enabled) emptySet() else buildSet {
            addAll(AudioSessions.open.keys)
            if (s.global) add(0)
        }
        chains.keys.filter { it !in wanted }.forEach { release(it) }
        val report = mutableListOf<String>()
        for (id in wanted) {
            val existing = chains[id]
            val chain = if (existing == null || existing.bands != s.bands) {
                if (existing != null) release(id)
                build(id, s).also { chains[id] = it }
            } else existing
            apply(chain, s)
            val name = if (id == 0) "global" else (AudioSessions.open[id] ?: "?").substringAfterLast('.')
            report += "$name ${if (chain.dp != null) "✓" else "✗"}"
        }
        status = when {
            !s.enabled -> "off"
            report.isEmpty() -> "waiting for a player to announce its audio"
            else -> report.joinToString("  ")
        }
        lastStatus = status
    }

    private fun build(id: Int, s: SoundSettings): Chain {
        val dp = runCatching {
            val cfg = DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2,
                true, s.bands,   // pre-EQ
                true, 1,         // multiband compressor (1 band = broadband)
                false, 0,        // post-EQ
                true,            // limiter
            ).build()
            DynamicsProcessing(0, id, cfg)
        }.onFailure { Log.w("PulseSound", "DP on session $id failed", it) }.getOrNull()
        return Chain(
            dp,
            runCatching { BassBoost(0, id) }.getOrNull(),
            runCatching { Virtualizer(0, id) }.getOrNull(),
            runCatching { LoudnessEnhancer(id) }.getOrNull(),
            runCatching { PresetReverb(0, id) }.getOrNull(),
            s.bands,
        )
    }

    private fun apply(c: Chain, s: SoundSettings) {
        c.dp?.let { dp ->
            runCatching {
                dp.setInputGainAllChannelsTo(s.preamp)
                val eq = DynamicsProcessing.Eq(true, true, s.bands)
                for (b in 0 until s.bands) {
                    val cutoff = (32f * (16000f / 32f).pow((b + 1f) / s.bands)) // log-spaced band edges
                    eq.setBand(b, DynamicsProcessing.EqBand(true, cutoff, s.gains[b]))
                }
                dp.setPreEqAllChannelsTo(eq)
                val band = DynamicsProcessing.MbcBand(
                    s.compEnabled, 20000f, s.compAttack, s.compRelease, s.compRatio, s.compThreshold,
                    s.compKnee, -90f, 1f, 0f, s.compMakeup, // knee, gate, expander, pre-gain, make-up
                )
                dp.setMbcBandAllChannelsTo(0, band)
                dp.setLimiterAllChannelsTo(DynamicsProcessing.Limiter(true, s.limiterEnabled, 0, 1f, 60f, 10f, s.limiterThreshold, 0f))
                dp.enabled = true
            }.onFailure { Log.w("PulseSound", "apply DP failed", it) }
        }
        c.bass?.let { runCatching { it.setStrength((s.bass * 1000).toInt().toShort()); it.enabled = s.bass > 0f } }
        c.virt?.let { runCatching { it.setStrength((s.width * 1000).toInt().toShort()); it.enabled = s.width > 0f } }
        c.loud?.let { runCatching { it.setTargetGain((s.loudness * 100).toInt()); it.enabled = s.loudness > 0f } }
        c.rev?.let { runCatching { if (s.reverb > 0) { it.preset = s.reverb.toShort(); it.enabled = true } else it.enabled = false } }
    }

    private fun release(id: Int) {
        chains.remove(id)?.let { c ->
            listOf<AudioEffect?>(c.dp, c.bass, c.virt, c.loud, c.rev).forEach { e -> runCatching { e?.release() } }
        }
    }

    companion object {
        /** Read by the settings screen (the engine lives in the service). */
        @Volatile var lastStatus: String = "Pulse not running"
        val PRESETS: Map<String, (Float) -> Float> = mapOf(  // x = band position 0..1 → dB
            "Flat" to { _ -> 0f },
            "Bass boost" to { x -> 6f * (1f - x).pow(3) },
            "V-shape" to { x -> 5f * (2f * x - 1f).pow(2) - 1.5f },
            "Vocal" to { x -> 4f * kotlin.math.exp(-((x - 0.55f) / 0.18f).pow(2)) - 1f },
            "Treble" to { x -> 6f * x.pow(3) },
            "Loudness" to { x -> 5f * (1f - x).pow(4) + 3f * x.pow(4) },
            "Warm" to { x -> 3f * (1f - x) - 1.5f },
        )
    }
}
