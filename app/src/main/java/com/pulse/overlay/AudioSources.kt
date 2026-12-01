package com.pulse.overlay

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.audiofx.Visualizer
import android.media.projection.MediaProjection
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/**
 * Receives one analysis frame: linear magnitudes per FFT bin for the left channel (or mono) and
 * the right channel (null for mono sources), Hz per bin, and mono time-domain samples (-1..1).
 */
interface FrameSink {
    fun onFrame(left: FloatArray, right: FloatArray?, binHz: Float, waveform: FloatArray)
}

interface AudioSource {
    /** Throws if the source can't start (unsupported device, missing permission). */
    fun start(sink: FrameSink)
    fun stop()
}

/**
 * Captures what other apps are playing via AudioPlaybackCapture (Android 10+). Rebuilt to verify
 * itself instead of assuming:
 *  - Records 48 kHz stereo PCM16, the internal mix's native format (no conversion stage), and
 *    analyses left and right separately (stereo visuals) plus a mono mix for the waveform.
 *  - Reports the device the recorder is actually routed to ([routeName]) and the audio source id,
 *    so diagnostics show whether it hears the internal playback mix or a microphone.
 *    [routedToMic] lets the service refuse a mic route instead of drawing room noise.
 *  - Always analyses the newest audio: after one blocking hop it drains any backlog without
 *    blocking, so delay stays small and constant under load.
 *  - A stream that re-delivers byte-identical buffers is treated as silence.
 * Apps that set allowAudioPlaybackCapture="false", and calls, come through as silence.
 */
class PlaybackCaptureSource(private val projection: MediaProjection) : AudioSource {
    private val sampleRate = 48_000
    private val fftSize = 2048
    private val hop = 512 // mono samples per analysis step (≈10.7 ms)

    @Volatile private var running = false
    /** Consecutive reads byte-identical to the previous one (stuck/stale stream). */
    @Volatile var repeats = 0
        private set
    @Volatile var routeName = "?"
        private set
    @Volatile var routedToMic = false
        private set
    @Volatile var sourceId = -1
        private set
    private var record: AudioRecord? = null
    private var thread: Thread? = null

    @SuppressLint("MissingPermission") // RECORD_AUDIO is checked in MainActivity before the service starts
    override fun start(sink: FrameSink) {
        val config = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build()
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT
        )
        val rec = AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(max(minBuf, hop * 4 * 8))
            .setAudioPlaybackCaptureConfig(config)
            .build()
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            error("AudioRecord failed to initialise for playback capture")
        }
        rec.startRecording()
        sourceId = rec.audioSource
        updateRoute(rec)
        rec.addOnRoutingChangedListener(
            android.media.AudioRouting.OnRoutingChangedListener { updateRoute(it as AudioRecord) }, null,
        )
        record = rec
        running = true
        thread = Thread({ loop(rec, sink) }, "pulse-capture").apply { start() }
    }

    private fun updateRoute(rec: AudioRecord) {
        val d = rec.routedDevice
        routeName = when (d?.type) {
            null -> "none"
            android.media.AudioDeviceInfo.TYPE_REMOTE_SUBMIX -> "playback-mix"
            android.media.AudioDeviceInfo.TYPE_BUILTIN_MIC -> "BUILT-IN MIC"
            android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET -> "HEADSET MIC"
            android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "BT MIC"
            else -> "type${d.type}"
        }
        routedToMic = d?.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_MIC ||
            d?.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET ||
            d?.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO
    }

    private fun loop(rec: AudioRecord, sink: FrameSink) {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
        val stereoHop = hop * 2
        val chunk = ShortArray(fftSize * 4)
        val prev = ShortArray(stereoHop)
        val ringL = FloatArray(fftSize)
        val ringR = FloatArray(fftSize)
        val mono = FloatArray(fftSize)
        val fftL = Fft(fftSize)
        val fftR = Fft(fftSize)
        val binHz = sampleRate.toFloat() / fftSize
        while (running) {
            var got = 0
            while (got < stereoHop && running) {
                val n = rec.read(chunk, got, stereoHop - got, AudioRecord.READ_BLOCKING)
                if (n < 0) return // recorder stopped / dead
                got += n
            }
            if (!running) return
            var same = true
            for (i in 0 until stereoHop) if (chunk[i] != prev[i]) { same = false; break }
            System.arraycopy(chunk, 0, prev, 0, stereoHop)
            repeats = if (same) repeats + 1 else 0
            if (repeats >= 2) java.util.Arrays.fill(chunk, 0, got, 0.toShort())
            push(ringL, ringR, chunk, got)
            while (running) { // drain backlog: only the newest audio matters
                val n = rec.read(chunk, 0, chunk.size, AudioRecord.READ_NON_BLOCKING)
                if (n < 0) return
                if (n == 0) break
                push(ringL, ringR, chunk, n)
            }
            for (i in 0 until fftSize) mono[i] = (ringL[i] + ringR[i]) * 0.5f
            sink.onFrame(fftL.magnitudes(ringL), fftR.magnitudes(ringR), binHz, mono)
        }
    }

    /** Appends n interleaved stereo samples to the sliding left/right windows (newest fftSize kept). */
    private fun push(ringL: FloatArray, ringR: FloatArray, src: ShortArray, n: Int) {
        val frames = n / 2
        if (frames <= 0) return
        if (frames >= fftSize) {
            val base = (frames - fftSize) * 2
            for (i in 0 until fftSize) {
                ringL[i] = src[base + 2 * i] / 32768f
                ringR[i] = src[base + 2 * i + 1] / 32768f
            }
        } else {
            System.arraycopy(ringL, frames, ringL, 0, fftSize - frames)
            System.arraycopy(ringR, frames, ringR, 0, fftSize - frames)
            for (i in 0 until frames) {
                ringL[fftSize - frames + i] = src[2 * i] / 32768f
                ringR[fftSize - frames + i] = src[2 * i + 1] / 32768f
            }
        }
    }

    override fun stop() {
        running = false
        record?.let { runCatching { it.stop() } }
        thread?.join(500)
        record?.release()
        record = null
        thread = null
    }
}

/**
 * Legacy route: Visualizer attached to the global output mix (session 0).
 * No consent prompt, but deprecated for session 0 — some ROMs return silence or refuse to create it.
 */
class GlobalVisualizerSource(private val session: Int = 0) : AudioSource {
    private var visualizer: Visualizer? = null

    override fun start(sink: FrameSink) {
        val v = Visualizer(session) // throws RuntimeException / UnsupportedOperationException when unavailable
        try {
            v.enabled = false
            v.captureSize = Visualizer.getCaptureSizeRange()[1].coerceAtMost(1024)
            v.scalingMode = Visualizer.SCALING_MODE_NORMALIZED
            v.setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                private var wave = FloatArray(0)

                override fun onWaveFormDataCapture(vis: Visualizer, waveform: ByteArray, samplingRate: Int) {
                    // 8-bit unsigned PCM
                    wave = FloatArray(waveform.size) { ((waveform[it].toInt() and 0xFF) - 128) / 128f }
                }

                override fun onFftDataCapture(vis: Visualizer, fft: ByteArray, samplingRate: Int) {
                    val n = fft.size
                    val mags = FloatArray(n / 2)
                    mags[0] = abs(fft[0].toFloat()) / 128f
                    for (k in 1 until n / 2) {
                        mags[k] = hypot(fft[2 * k].toFloat(), fft[2 * k + 1].toFloat()) / 128f
                    }
                    val binHz = samplingRate / 1000f / n // samplingRate is in milliHertz
                    sink.onFrame(mags, null, binHz, wave)
                }
            }, Visualizer.getMaxCaptureRate(), true, true)
            v.enabled = true
        } catch (e: RuntimeException) {
            v.release()
            throw e
        }
        visualizer = v
    }

    override fun stop() {
        visualizer?.let {
            runCatching { it.enabled = false }
            it.release()
        }
        visualizer = null
    }
}


/**
 * Auto: playback capture first; if capture stays silent while music is playing (an app that
 * blocks capture, e.g. some Spotify versions), switch to a Visualizer on the player's announced
 * audio session (or the global mix). Switches back as soon as capture carries sound again.
 */
class AutoSource(projection: MediaProjection, private val processor: SpectrumProcessor) : AudioSource {
    val capture = PlaybackCaptureSource(projection)
    private var viz: GlobalVisualizerSource? = null
    private var vizSession = -1
    @Volatile private var lastCaptureSound = 0L
    @Volatile var using = "capture"
        private set
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var downstream: FrameSink? = null

    private val captureSink = object : FrameSink {
        override fun onFrame(left: FloatArray, right: FloatArray?, binHz: Float, waveform: FloatArray) {
            var peak = 0f
            for (k in 1 until left.size) peak = max(peak, left[k])
            val now = android.os.SystemClock.elapsedRealtime()
            if (peak > CAPTURE_GATE) lastCaptureSound = now
            if (now - lastCaptureSound < 600 || viz == null) {
                using = "capture"
                processor.gate = CAPTURE_GATE
                downstream?.onFrame(left, right, binHz, waveform)
            }
        }
    }
    private val vizSink = object : FrameSink {
        override fun onFrame(left: FloatArray, right: FloatArray?, binHz: Float, waveform: FloatArray) {
            if (android.os.SystemClock.elapsedRealtime() - lastCaptureSound >= 600) {
                using = if (vizSession > 0) "session ${AudioSessions.open[vizSession]?.substringAfterLast('.') ?: vizSession}" else "global mix"
                processor.gate = 0.03f
                downstream?.onFrame(left, right, binHz, waveform)
            }
        }
    }
    private val sessionListener: () -> Unit = { handler.post { attachViz() } }

    override fun start(sink: FrameSink) {
        downstream = sink
        capture.start(captureSink)
        AudioSessions.listen(sessionListener)
        attachViz()
    }

    /** Follows the most recently announced session; falls back to the global mix. */
    private fun attachViz() {
        val target = AudioSessions.latest
        if (target == vizSession && viz != null) return
        viz?.stop(); viz = null
        for (id in listOf(target, 0).distinct()) {
            val v = GlobalVisualizerSource(id)
            if (runCatching { v.start(vizSink) }.isSuccess) { viz = v; vizSession = id; return }
        }
        vizSession = -1
    }

    override fun stop() {
        AudioSessions.unlisten(sessionListener)
        viz?.stop(); viz = null
        capture.stop()
    }

    companion object { const val CAPTURE_GATE = 0.000056f }
}
