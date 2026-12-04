package com.pulse.overlay

import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.content.Context
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/** Full-screen, non-interactive drawing surface. Redraws every vsync while attached. */
@SuppressLint("ViewConstructor")
class OverlayView(context: Context, private val processor: SpectrumProcessor) : View(context) {

    var style: VizStyle = VizStyle.BARS
    var sizeFraction: Float = 0.3f

    /** Debug readout of what the audio pipeline is receiving. */
    var diagnostics = false
    var diagSource = ""
    /** Media-session play state: true/false, or null when unknown (no notification access). */
    var playState: PlaybackStateWatcher? = null
    var captureSource: PlaybackCaptureSource? = null
    var autoSource: AutoSource? = null
    var soundStatus: (() -> String)? = null
    private var notPlayingSince = 0L
    private val audioManager = context.getSystemService(android.media.AudioManager::class.java)
    private var playersCheckedAt = 0L
    private var mediaPlayers = -1   // active media/game/unknown players per AudioManager
    private var noPlayersSince = 0L
    private var playersEverSeen = false // only trust "0 players" once this phone has reported one
    private val diagPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 13f * resources.displayMetrics.density
        typeface = android.graphics.Typeface.MONOSPACE
        setShadowLayer(4f, 0f, 0f, Color.BLACK)
    }
    private var diagLastFrames = 0L
    private var diagLastT = 0L
    private var diagFps = 0f
    private var drawFps = 0f

    /** Plain-white colour mode. */
    var monochrome = false

    // ---- immersion settings (live)
    var stereo = true            // left half = left channel, right half = right (bass in the centre)
    var glow = 0.6f              // ambient glow strength around bars/lines (0 = off)
    var edgeGlow = 0.5f          // screen-edge lighting on the beat (0 = off)
    var sparkles = true          // hi-hat sparkles
    var bottomFade = true        // soften the bottom edge
    @Volatile var hiddenByApp = false // per-app rule says hide over the current app
    var preview = false          // settings-screen preview: driven by a demo signal, ignore player state
    var springiness = 1f         // 0 = follow the audio directly, 1 = full spring bounce
    var barCount = 64            // bars across the screen (resampled from the analysis bands)
    var barThickness = 0.72f     // fraction of each bar's slot
    var edgeWidthDp = 6f
    var edgeSoftDp = 14f
    var edgeBase = 0.15f
    var edgeSpin = 0f
    var edgeTrigger = EdgeTrigger.KICK
    val terrain = TerrainRenderer(resources.displayMetrics.density)
    private val readouts = TerrainReadouts()
    private val beatTimes = ArrayDeque<Long>()
    private var lastBeatForBpm = 0f
    private var springPos = FloatArray(0)

    // springs: one position + velocity per band
    private var vel = FloatArray(0)
    private var fade = 0f        // global fade for play/pause/app-hide (0..1)
    private var snareNow = 0f
    private var hatNow = 0f
    private var lastHat = 0f
    private var lastSnare = 0f
    private var lastEffectKey = ""

    val salt = SaltSim(resources.displayMetrics.density)
    private var obsidian: ObsidianRenderer? = null
    val obsidianSettings = ObsidianSettings()
    val matterSettings = MatterSettings()
    val streaks = StreaksRenderer(resources.displayMetrics.density)
    val shapes = ShapesRenderer(resources.displayMetrics.density)
    val turing = ReactionRenderer(resources.displayMetrics.density, turingLook = true)
    val labyrinth = ReactionRenderer(resources.displayMetrics.density, turingLook = false)
    val doodle = DoodleRenderer(resources.displayMetrics.density)
    val tiki = TikiRenderer(resources.displayMetrics.density)
    val crowd = CrowdRenderer(resources.displayMetrics.density)
    val chromeSettings = ChromeSettings()
    val contourSettings = ContourSettings()
    private var contour: ContourRenderer? = null
    private var contourFailed = false
    private var chrome: ChromeRenderer? = null
    private var chromeFailed = false
    val snow = SnowSettings()

    /** 0 = smooth, 1 = instant: how tightly the drawing follows the analysed audio. */
    var response = 0.8f

    /** Holds visuals back to match delayed output (e.g. Bluetooth headphones), 0–500 ms. */
    var syncDelayMs = 0

    private class Snap(val t: Long, val bands: FloatArray, val beat: Float, val level: Float)
    private val history = ArrayDeque<Snap>()
    private var silent = FloatArray(0)
    private val silentWave = FloatArray(SpectrumProcessor.WAVE_POINTS)
    private var beatNow = 0f
    private var levelNow = 0f
    private var obsidianFailed = false

    /** Album-art palette ([ArtPalette.SIZE] stops) or null for the shifting rainbow. */
    @Volatile var albumPalette: IntArray? = null

    /** Live screen copy for real glass blur; null → frosted fallback. */
    @Volatile var backdrop: ScreenBackdrop? = null

    private val density = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val hsv = floatArrayOf(0f, 0.85f, 1f)
    private var shown = FloatArray(0)
    private var shownWave = FloatArray(SpectrumProcessor.WAVE_POINTS)
    private var hueShift = 0f
    private var lastNanos = 0L
    private var time = 0f

    // Palette easing: stops glide to the new album's colours over ~0.5 s.
    private val pal = IntArray(ArtPalette.SIZE)
    private var palActive = false

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val now = System.nanoTime()
        val dt = if (lastNanos == 0L) 0.016f else ((now - lastNanos) / 1e9f).coerceIn(0f, 0.1f)
        lastNanos = now
        lastDt = dt

        // Render-side easing so the 20 Hz Visualizer source still animates smoothly at 60/120 Hz.
        var target = if (stereo) stereoLayout(processor.bandsL, processor.bandsR) else processor.bands
        beatNow = processor.beat
        levelNow = processor.level
        snareNow = processor.snare
        hatNow = processor.hat
        val nowN = android.os.SystemClock.elapsedRealtimeNanos()
        // If the player itself says nothing is playing, trust it over the audio stream.
        val sessionSilent = if (!preview && playState?.playing == false) {
            if (notPlayingSince == 0L) notPlayingSince = nowN
            nowN - notPlayingSince > PAUSE_GRACE_NANOS
        } else { notPlayingSince = 0L; false }
        // Android's own list of active players: if nothing that we capture is playing, it's silence,
        // whatever the input stream contains. Polled ~10×/s.
        if (nowN - playersCheckedAt > 100_000_000L) {
            playersCheckedAt = nowN
            mediaPlayers = runCatching {
                audioManager.activePlaybackConfigurations.count {
                    val u = it.audioAttributes.usage
                    u == android.media.AudioAttributes.USAGE_MEDIA || u == android.media.AudioAttributes.USAGE_GAME ||
                        u == android.media.AudioAttributes.USAGE_UNKNOWN
                }
            }.getOrDefault(-1)
            if (mediaPlayers > 0) playersEverSeen = true
        }
        val playersSilent = if (!preview && playersEverSeen && mediaPlayers == 0) {
            if (noPlayersSince == 0L) noPlayersSince = nowN
            nowN - noPlayersSince > PAUSE_GRACE_NANOS
        } else { noPlayersSince = 0L; false }
        val stale = sessionSilent || playersSilent || nowN - processor.lastFrameNanos > STALE_NANOS
        if (stale) { // no audio arriving (everything paused): fall to silence, don't freeze
            if (silent.size != target.size) silent = FloatArray(target.size)
            target = silent; beatNow = 0f; levelNow = 0f; snareNow = 0f; hatNow = 0f
        }
        if (syncDelayMs > 0) {
            val nowMs = android.os.SystemClock.uptimeMillis()
            history.addLast(Snap(nowMs, target, beatNow, levelNow))
            val cutoff = nowMs - syncDelayMs
            while (history.size > 1 && history[1].t <= cutoff) history.removeFirst()
            val snap = history.first()
            target = snap.bands; beatNow = snap.beat; levelNow = snap.level
        } else if (history.isNotEmpty()) {
            history.clear()
        }
        // Visualisation decay: after a hit, bars fall back no faster than this (0 = natural).
        if (fallPerSec > 0f) {
            if (held.size != target.size) held = FloatArray(target.size)
            val drop = fallPerSec * dt
            for (i in target.indices) held[i] = max(target[i], held[i] - drop)
            target = held
        }
        if (shown.size != target.size) {
            shown = FloatArray(target.size); vel = FloatArray(target.size); springPos = FloatArray(target.size)
        }
        // Spring per band: overshoots a touch and settles, so peaks have weight instead of
        // sliding mechanically. Response sets stiffness; damping ratio ≈ 0.6.
        val k = 140f + 900f * response
        val c = 2f * 0.6f * kotlin.math.sqrt(k)
        var remaining = dt
        while (remaining > 0f) {
            val h = min(remaining, 1f / 240f)
            for (i in springPos.indices) {
                vel[i] += (k * (target[i] - springPos[i]) - c * vel[i]) * h
                springPos[i] = (springPos[i] + vel[i] * h).coerceIn(0f, 1.15f)
            }
            remaining -= h
        }
        // Spring amount: 0 shows the audio exactly as analysed, 1 shows the full spring motion.
        for (i in shown.indices) shown[i] = target[i] + (springPos[i] - target[i]) * springiness

        // Fade in/out on play/pause and per-app hide (~0.3 s), and idle cheaply when invisible.
        val fadeTarget = if (stale || hiddenByApp) 0f else 1f
        fade += (fadeTarget - fade) * min(1f, dt / 0.12f)
        if (fade < 0.01f && fadeTarget == 0f) {
            fade = 0f
            alpha = 0f
            history.clear()
            postInvalidateDelayed(100) // ~10 checks/s instead of 120 frames/s while nothing shows
            return
        }
        alpha = fade
        val w = if (stale) silentWave else processor.wave
        if (w.size == shownWave.size) for (i in w.indices) shownWave[i] += (w[i] - shownWave[i]) * 0.5f
        // Animation clock only runs while there is sound: no idle drift, wobble or colour cycling.
        val activity = min(1f, levelNow * 5f)
        time += dt * activity
        hueShift = (hueShift + dt * 15f * activity) % 360f
        updatePalette(dt)
        updateEffects()

        // Theme visibility and snow visibility are independent: each gets its own layer alpha
        // (the overlay window itself stays at the 0.8 maximum that still lets touches through).
        syncMelody()
        val vizLayer = if (vizAlpha < 0.995f) canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), (vizAlpha * 255).toInt()) else -1
        when (style) {
            VizStyle.BARS -> drawBars(canvas, mirrored = false)
            VizStyle.MIRROR -> drawBars(canvas, mirrored = true)
            VizStyle.WAVE -> drawWave(canvas)
            VizStyle.RING -> drawRing(canvas)
            VizStyle.GLASS -> drawGlass(canvas)
            VizStyle.MATTER -> drawMatter(canvas, dt)
            VizStyle.OBSIDIAN -> drawObsidian(canvas, dt)
            VizStyle.STREAKS -> streaks.draw(canvas, width, height, dt, shown, levelNow, beatNow, sizeFraction, ::colorAt, monochrome)
            VizStyle.SHAPES -> shapes.draw(canvas, width, height, dt, shown, beatNow, ::colorAt, monochrome)
            VizStyle.TURING -> turing.draw(canvas, width, height, dt, shown, levelNow, beatNow, ::colorAt, monochrome)
            VizStyle.LABYRINTH -> labyrinth.draw(canvas, width, height, dt, shown, levelNow, beatNow, ::colorAt, monochrome)
            VizStyle.DOODLE -> doodle.draw(canvas, width, height, dt, shown, levelNow, beatNow, hatNow, ::colorAt, monochrome)
            VizStyle.CHROME -> drawChrome(canvas, dt)
            VizStyle.CONTOUR -> drawContour(canvas, dt)
            VizStyle.TIKI -> tiki.draw(canvas, width, height, dt, shown, levelNow, beatNow, hatNow, ::colorAt, monochrome)
            VizStyle.MELODY -> melody.draw(canvas, 0f, height * (1f - melodySettings.area.coerceIn(0.1f, 1f)), width.toFloat(), height.toFloat(),
                dt, processor.melody, levelNow, ::colorAt, monochrome)
            VizStyle.CROWD -> crowd.draw(canvas, width, height, dt, shown, levelNow, beatNow, hatNow, ::colorAt, monochrome)
            VizStyle.TERRAIN -> {
                updateReadouts()
                terrain.draw(canvas, width, height, dt, shown, sizeFraction, ::colorAt, monochrome, readouts)
            }
            VizStyle.SALT -> {
                salt.step(width, height, dt, shown, max(beatNow, snareNow * 0.7f), sizeFraction)
                salt.draw(canvas, ::colorAt, monochrome)
            }
        }
        if (sparkles && style in SPARKLE_STYLES) drawSparkles(canvas, dt)
        if (edgeGlow > 0f) drawEdgeGlow(canvas)
        if (vizLayer >= 0) canvas.restoreToCount(vizLayer)
        // melody layer over any theme, with its own opacity
        if (melodySettings.layer && style != VizStyle.MELODY) {
            val hh = height * melodySettings.layerHeight.coerceIn(0.1f, 1f)
            val top = when (melodySettings.layerPos) { 2 -> height * 0.06f; 1 -> (height - hh) / 2f; else -> height - hh }
            val ml = canvas.saveLayerAlpha(0f, top, width.toFloat(), top + hh, (melodySettings.layerOpacity * vizAlpha.coerceAtLeast(0.2f) * 255).toInt().coerceIn(0, 255))
            melody.draw(canvas, 0f, top, width.toFloat(), top + hh, dt, processor.melody, levelNow, ::colorAt, monochrome)
            canvas.restoreToCount(ml)
        }
        if (snow.enabled && snowAlpha > 0.005f) {
            val sl = if (snowAlpha < 0.995f) canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), (snowAlpha * 255).toInt()) else -1
            drawSnow(canvas, dt)
            if (sl >= 0) canvas.restoreToCount(sl)
        }
        lastHat = hatNow
        lastSnare = snareNow
        if (diagnostics) drawDiagnostics(canvas, dt)
        postInvalidateOnAnimation()
    }

    private fun playersSilentNow() = (playersEverSeen && mediaPlayers == 0) || playState?.playing == false

    private fun activePlayers(): String = runCatching {
        val am = context.getSystemService(android.media.AudioManager::class.java)
        val cfgs = am.activePlaybackConfigurations
        if (cfgs.isEmpty()) "none" else cfgs.joinToString(",") { usageName(it.audioAttributes.usage) } + " (${cfgs.size})"
    }.getOrDefault("?")

    private fun usageName(u: Int) = when (u) {
        android.media.AudioAttributes.USAGE_MEDIA -> "media"
        android.media.AudioAttributes.USAGE_GAME -> "game"
        android.media.AudioAttributes.USAGE_NOTIFICATION -> "notif"
        android.media.AudioAttributes.USAGE_ASSISTANCE_SONIFICATION -> "ui"
        android.media.AudioAttributes.USAGE_UNKNOWN -> "unknown"
        else -> "u$u"
    }

    private fun drawDiagnostics(canvas: Canvas, dt: Float) {
        val now = android.os.SystemClock.elapsedRealtimeNanos()
        if (now - diagLastT > 1_000_000_000L) {
            diagFps = (processor.diagFrames - diagLastFrames) * 1e9f / max(1L, now - diagLastT)
            diagLastFrames = processor.diagFrames
            diagLastT = now
        }
        drawFps += ((if (dt > 0f) 1f / dt else 0f) - drawFps) * 0.05f
        val ageMs = (now - processor.lastFrameNanos) / 1_000_000L
        var maxBand = 0f
        for (v in shown) maxBand = max(maxBand, v)
        val stale = playersSilentNow()
        val lines = listOf(
            "PULSE DIAG  v${BuildInfo.version(context)}  src=$diagSource",
            "audio frames/s ${"%.0f".format(diagFps)}   last frame ${ageMs} ms ago",
            "input peak ${"%.1f".format(processor.diagPeakDb)} dBFS   gate ${"%.1f".format(20f * kotlin.math.log10(processor.gate))} dB   ${if (processor.diagGated) "GATED(silent)" else "open"}",
            "gain floor ${"%.1f".format(processor.diagGainFloorDb)} dB   level ${"%.2f".format(levelNow)}   beat ${"%.2f".format(beatNow)}",
            "max band ${"%.2f".format(maxBand)}   draw ${"%.0f".format(drawFps)} fps   style=$style",
            "media: ${playState?.let { w -> (when (w.playing) { true -> "PLAYING"; false -> "NOT PLAYING"; null -> "unknown" }) + "  [" + w.summary + "]" } ?: "no notification access"}",
            "players: ${activePlayers()}   repeated chunks ${captureSource?.repeats ?: 0}",
            "route: ${captureSource?.let { it.routeName + "  source=" + it.sourceId } ?: "n/a"}   gate: ${if (stale) "SILENT" else "live"}",
            "auto: ${autoSource?.using ?: "-"}   sessions: ${AudioSessions.open.values.joinToString(",") { it.substringAfterLast('.') }.ifEmpty { "none" }}",
            "eq: ${soundStatus?.invoke() ?: "off"}",
        )
        var y = 60f * density
        for (l in lines) { canvas.drawText(l, 12f * density, y, diagPaint); y += diagPaint.textSize * 1.35f }
    }

    private fun updateReadouts() {
        val nowMs = android.os.SystemClock.uptimeMillis()
        if (beatNow > 0.9f && lastBeatForBpm <= 0.9f) {
            beatTimes.addLast(nowMs)
            while (beatTimes.size > 9) beatTimes.removeFirst()
        }
        lastBeatForBpm = beatNow
        val gaps = beatTimes.zipWithNext { a, b -> (b - a).toFloat() }.filter { it in 250f..1500f }.sorted()
        readouts.bpm = if (gaps.size >= 3 && nowMs - (beatTimes.lastOrNull() ?: 0L) < 4000) 60000f / gaps[gaps.size / 2] else 0f
        readouts.inputDb = processor.diagPeakDb
        readouts.level = levelNow
        readouts.beat = beatNow
        readouts.stereo = stereo
        val mono = processor.bands
        var best = 0
        for (i in mono.indices) if (mono[i] > mono[best]) best = i
        readouts.peakHz = if (mono.isNotEmpty() && mono[best] > 0.05f) processor.bandCenterHz(best) else 0f
    }

    // ---------------------------------------------------------------- immersion

    /** Stereo layout: bass in the centre, left channel fanning out to the left edge, right to the right. */
    private fun stereoLayout(l: FloatArray, r: FloatArray): FloatArray {
        val n = l.size
        val half = n / 2
        val out = FloatArray(n)
        for (i in 0 until half) {
            val b = (half - 1 - i) * 2
            out[i] = (l[b] + l[min(b + 1, n - 1)]) * 0.5f
            val j = i * 2
            out[half + i] = (r[j] + r[min(j + 1, n - 1)]) * 0.5f
        }
        return out
    }

    /**
     * GPU post-effects on the whole overlay (Android 12+):
     *  - ambient glow: a soft, slightly brightened blur of the visuals underneath them, breathing
     *    with kicks and flaring on snares;
     *  - bottom fade: the last ~14 dp dissolve instead of cutting off at the screen edge.
     * Obsidian and Glass do their own lighting, so they only get the fade.
     */
    private fun updateEffects() {
        if (Build.VERSION.SDK_INT >= 31) applyEffects31()
    }

    @TargetApi(31)
    private fun applyEffects31() {
        val glowOn = glow > 0f && style in GLOW_STYLES
        if (!glowOn && !bottomFade) {
            if (lastEffectKey != "none") { setRenderEffect(null); lastEffectKey = "none" }
            return
        }
        lastEffectKey = "on"
        val identity = RenderEffect.createOffsetEffect(0f, 0f)
        var e: RenderEffect = identity
        if (glowOn) {
            val g = (glow * (0.55f + 0.5f * snareNow + 0.3f * beatNow)).coerceAtMost(1.4f)
            val cm = ColorMatrix(floatArrayOf(
                1.25f, 0f, 0f, 0f, 0f,
                0f, 1.25f, 0f, 0f, 0f,
                0f, 0f, 1.25f, 0f, 0f,
                0f, 0f, 0f, g, 0f,
            ))
            val r = (16f + 10f * beatNow) * density
            val halo = RenderEffect.createChainEffect(
                RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(cm)),
                RenderEffect.createBlurEffect(r, r, Shader.TileMode.DECAL),
            )
            e = RenderEffect.createBlendModeEffect(halo, identity, BlendMode.SRC_OVER) // visuals over their glow
        }
        if (bottomFade && height > 0) {
            val fh = 14f * density
            val mask = RenderEffect.createShaderEffect(
                LinearGradient(0f, height - fh, 0f, height.toFloat(), Color.WHITE, Color.TRANSPARENT, Shader.TileMode.CLAMP)
            )
            e = RenderEffect.createBlendModeEffect(e, mask, BlendMode.DST_IN)
        }
        setRenderEffect(e)
    }

    // Hi-hat sparkles: small four-point glints that pop above the treble bars and fade.
    private class Spark(var x: Float, var y: Float, var vy: Float, val life: Float, val size: Float, var t: Float)
    private val sparks = ArrayList<Spark>()
    private val rnd = Random(11)
    private val sparkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }

    private fun drawSparkles(canvas: Canvas, dt: Float) {
        val w = width.toFloat()
        val h = height.toFloat()
        val n = shown.size
        if (n == 0 || w == 0f) return
        if (hatNow > 0.9f && lastHat <= 0.9f && sparks.size < 90) {
            repeat(5 + rnd.nextInt(6)) {
                val u = 0.62f + 0.38f * rnd.nextFloat() // treble region
                val x = if (stereo) {
                    if (rnd.nextBoolean()) (1f - u) * w * 0.5f else (0.5f + u * 0.5f) * w
                } else u * w
                val idx = ((x / w) * (n - 1)).toInt().coerceIn(0, n - 1)
                val barTop = h - shown[idx] * h * sizeFraction * (if (style == VizStyle.MIRROR) 0.5f else 1f)
                sparks += Spark(x, barTop - rnd.nextFloat() * 24f * density, -(30f + 60f * rnd.nextFloat()) * density,
                    0.35f + 0.25f * rnd.nextFloat(), (1.5f + 2f * rnd.nextFloat()) * density, 0f)
            }
        }
        val it = sparks.iterator()
        while (it.hasNext()) {
            val sp = it.next()
            sp.t += dt
            if (sp.t >= sp.life) { it.remove(); continue }
            sp.y += sp.vy * dt
            val a = 1f - sp.t / sp.life
            val c = lerpColor(colorAt(sp.x / w), Color.WHITE, 0.6f)
            sparkPaint.color = c
            sparkPaint.alpha = (a * 255).toInt()
            sparkPaint.strokeWidth = sp.size * 0.45f
            val arm = sp.size * (1.5f + a)
            canvas.drawLine(sp.x - arm, sp.y, sp.x + arm, sp.y, sparkPaint)
            canvas.drawLine(sp.x, sp.y - arm, sp.x, sp.y + arm, sparkPaint)
            canvas.drawCircle(sp.x, sp.y, sp.size * 0.5f, sparkPaint)
        }
    }

    // Snow: tiny particles that float off the bar peaks, swaying faster and wider in loud parts,
    // fading as they rise.
    private class Flake(var x0: Float, var y: Float, val y0: Float, var ph: Float, val size: Float, val f: Float)
    private val flakes = ArrayList<Flake>()
    private var snowAcc = 0f
    private val flakePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun drawSnow(canvas: Canvas, dt: Float) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w == 0f || shown.size < 2) return
        val sn = snow
        val intensity = (levelNow + beatNow * 0.6f).coerceIn(0f, 1.5f)
        val maxH = h * sizeFraction * if (style == VizStyle.MIRROR) 0.5f else 1f
        // Liquid chrome hangs from the top, so its "peaks" are drip tips and flakes drift downward.
        val down = style == VizStyle.CHROME && !chromeSettings.bottom
        snowAcc += dt * sn.amount * 120f * (0.15f + levelNow)
        while (snowAcc >= 1f && flakes.size < 900) {
            snowAcc -= 1f
            val u = rnd.nextFloat()
            val pos = u * (shown.size - 1)
            val a = pos.toInt().coerceAtMost(shown.size - 2)
            val e = shown[a] + (shown[a + 1] - shown[a]) * (pos - a)
            if (e < 0.08f) continue                       // only from bars that are up
            val y = if (down) e * maxH * 1.6f else h - e * maxH
            flakes += Flake(u * w, y, y, rnd.nextFloat() * 6.28f, (0.6f + rnd.nextFloat()) * sn.sizeDp * density, 0.6f + rnd.nextFloat() * 0.8f)
        }
        if (snowAcc > 1f) snowAcc = 1f
        val rise = sn.rise * 55f * density * (0.6f + intensity)
        val sway = sn.sway * 9f * density * (0.4f + 1.8f * intensity)
        val swaySpeed = 2.2f * (1f + 3f * intensity)
        val fadeH = sn.fadeDp * density
        val it = flakes.iterator()
        while (it.hasNext()) {
            val fl = it.next()
            fl.y += if (down) rise * fl.f * dt else -rise * fl.f * dt
            fl.ph += swaySpeed * fl.f * dt
            val a = 1f - abs(fl.y0 - fl.y) / fadeH
            if (a <= 0f || fl.y < 0f || fl.y > h) { it.remove(); continue }
            val x = fl.x0 + sin(fl.ph) * sway * fl.f
            flakePaint.color = lerpColor(Color.WHITE, colorAt(fl.x0 / w), 0.25f)
            flakePaint.alpha = (a * 230).toInt()
            canvas.drawCircle(x, fl.y, fl.size, flakePaint)
        }
    }

    // Screen-edge lighting: a soft accent-gradient halo around the display border, pulsing on kicks.
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val edgeRect = RectF()
    private var cornerR = -1f
    private var appliedSoft = -1f
    private var edgeAngle = 0f
    private val edgeMatrix = Matrix()
    private var lastDt = 0.016f

    private fun drawEdgeGlow(canvas: Canvas) {
        val hit = when (edgeTrigger) {
            EdgeTrigger.KICK -> beatNow
            EdgeTrigger.SNARE -> snareNow
            EdgeTrigger.HATS -> hatNow
            EdgeTrigger.ALL -> max(beatNow, max(snareNow, hatNow * 0.8f))
            EdgeTrigger.LEVEL -> min(1f, levelNow * 1.8f)
        }
        val a = edgeGlow * (edgeBase * min(1f, levelNow * 3f) + (1f - edgeBase) * hit)
        if (a < 0.02f || width == 0) return
        if (cornerR < 0f) cornerR = screenCornerRadius()
        if (edgeSoftDp != appliedSoft) {
            appliedSoft = edgeSoftDp
            edgePaint.maskFilter = if (edgeSoftDp > 0.5f)
                android.graphics.BlurMaskFilter(edgeSoftDp * density, android.graphics.BlurMaskFilter.Blur.NORMAL) else null
        }
        val inset = 2f * density
        edgeRect.set(inset, inset, width - inset, height - inset)
        val stops = gradientColors(ArtPalette.SIZE + 1)
        val loop = IntArray(stops.size + 1) { if (it < stops.size) stops[it] else stops[0] }
        val sweep = android.graphics.SweepGradient(width / 2f, height / 2f, loop, null)
        if (edgeSpin > 0f) {
            edgeAngle = (edgeAngle + edgeSpin * 90f * lastDt * (0.3f + levelNow)) % 360f
            edgeMatrix.setRotate(edgeAngle, width / 2f, height / 2f)
            sweep.setLocalMatrix(edgeMatrix)
        }
        edgePaint.shader = sweep
        edgePaint.strokeWidth = edgeWidthDp * density
        edgePaint.alpha = (a.coerceAtMost(1f) * 255).toInt()
        canvas.drawRoundRect(edgeRect, cornerR, cornerR, edgePaint)
    }

    private fun screenCornerRadius(): Float {
        if (Build.VERSION.SDK_INT >= 31) {
            val r = rootWindowInsets?.getRoundedCorner(android.view.RoundedCorner.POSITION_TOP_LEFT)?.radius
            if (r != null && r > 0) return r.toFloat()
        }
        return 40f * density
    }

    // ---------------------------------------------------------------- colour

    // New album → colours sweep across the screen left to right over ~0.9 s.
    private val palFrom = IntArray(ArtPalette.SIZE)
    private var palTarget: IntArray? = null
    private var sweep = 1f

    private fun updatePalette(dt: Float) {
        val target = albumPalette
        if (target == null || target.size != pal.size) {
            palActive = false
            palTarget = null
            return
        }
        if (!palActive) {
            target.copyInto(pal)
            palActive = true
            palTarget = target
            sweep = 1f
        } else if (target !== palTarget) {
            pal.copyInto(palFrom)      // what's on screen now
            target.copyInto(pal)
            palTarget = target
            sweep = 0f
        }
        if (sweep < 1f) sweep = min(1f, sweep + dt / 0.9f)
    }

    /** Colour at position t ∈ 0..1 across the visual. */
    /** Current palette colour at t ∈ 0..1 (used by the standby clock). */
    fun accent(t: Float): Int = colorAt(t)

    val melodySettings = MelodySettings()
    private val melody = MelodyRenderer(resources.displayMetrics.density)
    private var tintColour = Color.WHITE
    private var tintAmt = 0f

    /** Turns melody analysis on only when something uses it; follows the current note for theme tinting. */
    private fun syncMelody() {
        val m = melodySettings
        melody.set = m
        processor.melodyEnabled = style == VizStyle.MELODY || m.layer || m.tint > 0f
        processor.melody.sensitivity = m.sensitivity
        when (m.range) {
            1 -> { processor.melody.leadLowHz = 220f; processor.melody.leadHighHz = 2200f }
            2 -> { processor.melody.leadLowHz = 65f; processor.melody.leadHighHz = 520f }
            else -> { processor.melody.leadLowHz = 110f; processor.melody.leadHighHz = 1100f }
        }
        val note = processor.melody.snapshot.noteClass
        if (m.tint > 0f && note >= 0 && !monochrome) {
            val target = Color.HSVToColor(floatArrayOf(note * 30f, 0.75f, 1f))
            tintColour = lerpColor(tintColour, target, 0.08f)      // ease between notes
            tintAmt += (m.tint - tintAmt) * 0.1f
        } else tintAmt *= 0.92f
    }

    /** Theme visibility (0…1) and snow visibility (0…1), applied separately. */
    var vizAlpha = 1f
    var snowAlpha = 1f
    /** Max fall speed of the bands after a hit, in full heights per second (0 = natural). */
    var fallPerSec = 0f
    private var held = FloatArray(0)

    private fun colorAt(t: Float): Int {
        val c = baseColorAt(t)
        return if (tintAmt > 0.01f) lerpColor(c, tintColour, tintAmt) else c
    }

    private fun baseColorAt(t: Float): Int {
        if (monochrome) return Color.rgb(245, 243, 236)
        if (palActive) {
            val now = sample(pal, t)
            if (sweep >= 1f) return now
            val front = sweep * 1.4f - 0.2f                          // soft wipe front
            val f = ((front - t) / 0.25f + 0.5f).coerceIn(0f, 1f)
            return lerpColor(sample(palFrom, t), now, f)
        }
        hsv[0] = (hueShift + 280f * t) % 360f
        return Color.HSVToColor(hsv)
    }

    private fun sample(p: IntArray, t: Float): Int {
        val pos = t.coerceIn(0f, 1f) * (p.size - 1)
        val i = floor(pos).toInt().coerceAtMost(p.size - 2)
        return lerpColor(p[i], p[i + 1], pos - i)
    }

    private fun color(i: Int, n: Int) = colorAt(i.toFloat() / max(1, n - 1))

    private fun gradientColors(stops: Int, towardWhite: Float = 0f) = IntArray(stops) {
        lerpColor(colorAt(it.toFloat() / (stops - 1)), Color.WHITE, towardWhite)
    }

    // ---------------------------------------------------------------- classic styles

    private var barVals = FloatArray(0)
    private var barLines = FloatArray(0)
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Resamples the analysis bands to [n] evenly spaced values (linear interpolation). */
    private fun resampled(n: Int): FloatArray {
        if (barVals.size != n) barVals = FloatArray(n)
        val m = shown.size
        for (i in 0 until n) {
            val pos = if (n == 1) 0f else i * (m - 1f) / (n - 1f)
            val a = pos.toInt().coerceAtMost(m - 2)
            barVals[i] = shown[a] + (shown[a + 1] - shown[a]) * (pos - a)
        }
        return barVals
    }

    /**
     * Bars: [barCount] (10–5000) evenly spaced across the bottom, [barThickness] of each slot wide,
     * drawn as one batched line call so thousands stay smooth. One accent gradient runs through
     * the whole row; tips catch a little light when bars are wide enough to show it.
     */
    private fun drawBars(canvas: Canvas, mirrored: Boolean) {
        if (shown.size < 2 || width == 0) return
        val n = barCount.coerceIn(10, 5000)
        val vals = resampled(n)
        val w = width.toFloat()
        val h = height.toFloat()
        val maxH = h * sizeFraction * if (mirrored) 0.5f else 1f
        val slot = w / n
        val bw = max(0.6f, slot * barThickness)
        val round = bw >= 6f * density
        val need = n * (if (mirrored) 8 else 4)
        if (barLines.size < need) barLines = FloatArray(need)
        var k = 0
        val capInset = if (round) bw / 2f else 0f
        for (i in 0 until n) {
            val bh = vals[i] * maxH
            if (bh < 0.75f * density) continue
            val x = (i + 0.5f) * slot
            barLines[k] = x; barLines[k + 1] = h + capInset; barLines[k + 2] = x; barLines[k + 3] = h - bh + capInset
            k += 4
            if (mirrored) {
                barLines[k] = x; barLines[k + 1] = -capInset; barLines[k + 2] = x; barLines[k + 3] = bh - capInset
                k += 4
            }
        }
        if (k == 0) return
        barPaint.strokeWidth = bw
        barPaint.strokeCap = if (round) Paint.Cap.ROUND else Paint.Cap.BUTT
        barPaint.shader = LinearGradient(0f, 0f, w, 0f, gradientColors(max(7, ArtPalette.SIZE + 1)), null, Shader.TileMode.CLAMP)
        barPaint.alpha = 255
        canvas.drawLines(barLines, 0, k, barPaint)
        barPaint.shader = null
        // Lit tips (only visible on bars at least a few px wide).
        if (bw >= 3f * density && !mirrored) {
            var t = 0
            val tip = min(3f * density, bw)
            for (i in 0 until n) {
                val bh = vals[i] * maxH
                if (bh < 4f * density) continue
                val x = (i + 0.5f) * slot
                barLines[t] = x; barLines[t + 1] = h - bh + capInset + tip; barLines[t + 2] = x; barLines[t + 3] = h - bh + capInset
                t += 4
            }
            barPaint.color = Color.argb((70 + 90 * snareNow).toInt(), 255, 255, 255)
            canvas.drawLines(barLines, 0, t, barPaint)
        }
    }

    private fun drawWave(canvas: Canvas) {
        val pts = shownWave
        val level = if (shown.isEmpty()) 0f else shown.average().toFloat()
        var peak = 0.05f
        for (v in pts) peak = max(peak, abs(v))
        val amp = height * sizeFraction * 0.5f * min(1f, level * 2.2f) / peak
        val baseY = height * (1f - sizeFraction * 0.5f)
        val dx = width.toFloat() / (pts.size - 1)

        path.reset()
        path.moveTo(0f, baseY - pts[0] * amp)
        for (i in 1 until pts.size) {
            val x0 = (i - 1) * dx
            val y0 = baseY - pts[i - 1] * amp
            val y1 = baseY - pts[i] * amp
            path.quadTo(x0, y0, (x0 + i * dx) / 2f, (y0 + y1) / 2f)
        }
        stroke.strokeWidth = 4f * density
        stroke.shader = LinearGradient(0f, 0f, width.toFloat(), 0f, gradientColors(max(7, ArtPalette.SIZE + 1)), null, Shader.TileMode.CLAMP)
        canvas.drawPath(path, stroke)
        stroke.shader = null
    }

    private fun drawRing(canvas: Canvas) {
        if (shown.size < 2) return
        val n = (barCount / 2).coerceIn(8, 360) // each value is drawn mirrored on both sides
        val vals = resampled(n)
        val cx = width / 2f
        val cy = height / 2f
        val minDim = min(width, height).toFloat()
        val baseR = minDim * 0.16f
        val maxLen = minDim * sizeFraction * 0.7f
        stroke.strokeWidth = max(2f * density, (PI * baseR / n).toFloat() * 0.7f)
        for (i in 0 until n) {
            val len = vals[i] * maxLen
            if (len < density) continue
            stroke.color = color(i, n)
            val t = PI * (i + 0.5) / n
            for (a in doubleArrayOf(-PI / 2 + t, -PI / 2 - t)) { // mirror left/right, bass at the top
                val c = cos(a).toFloat()
                val s = sin(a).toFloat()
                canvas.drawLine(cx + c * baseR, cy + s * baseR, cx + c * (baseR + len), cy + s * (baseR + len), stroke)
            }
        }
    }

    // ---------------------------------------------------------------- liquid glass

    private val glassRects = Array(GLASS_BARS) { RectF() }
    private val glassOn = BooleanArray(GLASS_BARS)
    private val glassPath = Path()
    private val sheenMatrix = Matrix()
    private val sheenShader = LinearGradient(
        0f, 0f, 0f, 1f,
        intArrayOf(Color.argb(150, 255, 255, 255), Color.argb(30, 255, 255, 255), Color.TRANSPARENT),
        floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP,
    )
    private val srcRect = Rect()
    private val dstRect = RectF()
    private var glassNode: RenderNode? = null

    private fun drawGlass(canvas: Canvas) {
        val n = shown.size
        if (n == 0) return
        val h = height.toFloat()
        val maxH = h * sizeFraction
        val slot = width.toFloat() / GLASS_BARS
        val barW = slot * 0.78f
        val rad = barW / 2f
        val lift = beatNow * 6f * density // whole row hops slightly on the beat

        glassPath.reset()
        for (g in 0 until GLASS_BARS) {
            val from = g * n / GLASS_BARS
            val to = max(from + 1, (g + 1) * n / GLASS_BARS)
            var e = 0f
            for (k in from until to) e += shown[k]
            e /= (to - from)
            val bh = e * maxH + lift
            glassOn[g] = bh > 3f * density
            if (!glassOn[g]) continue
            val l = g * slot + (slot - barW) / 2f
            glassRects[g].set(l, h - max(bh, barW), l + barW, h + rad)
            glassPath.addRoundRect(glassRects[g], rad, rad, Path.Direction.CW)
        }
        if (glassPath.isEmpty) return

        // 1. What's behind, blurred and slightly saturated, only inside the bar shapes.
        val blurred = Build.VERSION.SDK_INT >= 31 && canvas.isHardwareAccelerated && drawBlurredBackdrop(canvas)
        if (!blurred) {
            fill.color = Color.argb(60, 255, 255, 255) // frosted fallback: no access to the pixels behind
            canvas.drawPath(glassPath, fill)
        }

        // 2. Tint, sheen, rim and specular highlight per bar.
        stroke.strokeWidth = 1.2f * density
        stroke.color = Color.argb(110, 255, 255, 255)
        for (g in 0 until GLASS_BARS) {
            if (!glassOn[g]) continue
            val r = glassRects[g]
            val c = color(g, GLASS_BARS)
            fill.color = Color.argb(if (blurred) 70 else 110, Color.red(c), Color.green(c), Color.blue(c))
            canvas.drawRoundRect(r, rad, rad, fill)

            sheenMatrix.setScale(1f, min(r.height(), 140f * density))
            sheenMatrix.postTranslate(0f, r.top)
            sheenShader.setLocalMatrix(sheenMatrix)
            fill.shader = sheenShader
            canvas.drawRoundRect(r, rad, rad, fill)
            fill.shader = null

            canvas.drawRoundRect(r, rad, rad, stroke)

            fill.color = Color.argb(170, 255, 255, 255)
            val sx = r.left + barW * 0.22f
            val sy = r.top + rad * 0.45f
            canvas.drawRoundRect(sx, sy, sx + barW * 0.16f, sy + min(r.height() * 0.3f, 28f * density),
                barW * 0.08f, barW * 0.08f, fill)
        }
    }

    @TargetApi(31)
    private fun drawBlurredBackdrop(canvas: Canvas): Boolean {
        val bd = backdrop ?: return false
        val bmp = bd.frame ?: return false
        val node = glassNode ?: RenderNode("glass").also { glassNode = it }
        if (node.width != width || node.height != height) {
            node.setPosition(0, 0, width, height)
            val sat = ColorMatrix().apply { setSaturation(1.35f) }
            node.setRenderEffect(
                RenderEffect.createChainEffect(
                    RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(sat)),
                    RenderEffect.createBlurEffect(18f * density, 18f * density, Shader.TileMode.CLAMP),
                )
            )
        }
        srcRect.set(0, 0, bd.frameWidth, bd.frameHeight)
        dstRect.set(0f, 0f, width.toFloat(), height.toFloat())
        val rc = node.beginRecording()
        rc.drawBitmap(bmp, srcRect, dstRect, null)
        node.endRecording()
        canvas.save()
        canvas.clipPath(glassPath)
        canvas.drawRenderNode(node)
        canvas.restore()
        return true
    }

    // ---------------------------------------------------------------- contour lines

    private fun drawContour(canvas: Canvas, dt: Float) {
        if (Build.VERSION.SDK_INT < 33 || !canvas.isHardwareAccelerated || contourFailed) { labyrinth.draw(canvas, width, height, dt, shown, levelNow, beatNow, ::colorAt, monochrome); return }
        drawContour33(canvas, dt)
    }

    @TargetApi(33)
    private fun drawContour33(canvas: Canvas, dt: Float) {
        try {
            val r = contour ?: ContourRenderer(density).also { contour = it }
            r.set = contourSettings
            r.draw(canvas, width, height, dt, shown, levelNow, ::colorAt, monochrome)
        } catch (e: RuntimeException) {
            contourFailed = true
            android.util.Log.e("PulseOverlay", "Contour shader failed", e)
        }
    }

    // ---------------------------------------------------------------- liquid chrome

    private fun drawChrome(canvas: Canvas, dt: Float) {
        if (Build.VERSION.SDK_INT < 33 || !canvas.isHardwareAccelerated || chromeFailed) { drawMatter(canvas, dt); return }
        drawChrome33(canvas, dt)
    }

    @TargetApi(33)
    private fun drawChrome33(canvas: Canvas, dt: Float) {
        try {
            val r = chrome ?: ChromeRenderer(density).also { chrome = it }
            r.set = chromeSettings
            r.draw(canvas, width, height, dt, shown, levelNow, beatNow, sizeFraction,
                if (palActive && !monochrome) pal.copyOf() else null, monochrome)
        } catch (e: RuntimeException) {
            chromeFailed = true
            android.util.Log.e("PulseOverlay", "Liquid chrome shader failed", e)
        }
    }

    // ---------------------------------------------------------------- liquid obsidian

    private fun drawObsidian(canvas: Canvas, dt: Float) {
        if (Build.VERSION.SDK_INT < 33 || !canvas.isHardwareAccelerated || obsidianFailed) {
            drawMatter(canvas, dt) // AGSL needs Android 13+
            return
        }
        drawObsidian33(canvas, dt)
    }

    @TargetApi(33)
    private fun drawObsidian33(canvas: Canvas, dt: Float) {
        try {
            val r = obsidian ?: ObsidianRenderer(density).also { obsidian = it }
            r.draw(
                canvas, width, height, dt, shown, levelNow, beatNow, snareNow, hatNow, sizeFraction,
                if (palActive && !monochrome) pal.copyOf() else null, monochrome, obsidianSettings,
            )
        } catch (e: RuntimeException) {
            // AGSL compiles on-device; if this GPU/driver rejects it, degrade instead of crashing.
            obsidianFailed = true
            android.util.Log.e("PulseOverlay", "Liquid obsidian shader failed", e)
            android.widget.Toast.makeText(context, "Liquid obsidian isn't supported on this device: showing Morphing matter", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    // ---------------------------------------------------------------- morphing matter

    private class Pore(val x: Float, val y: Float, val speed: Float, val size: Float, val phase: Float)

    private val pores = Random(7).let { rnd ->
        List(PORES) { Pore(rnd.nextFloat(), rnd.nextFloat(), 0.02f + rnd.nextFloat() * 0.05f, rnd.nextFloat(), rnd.nextFloat() * 6.28f) }
    }
    private var scroll = 0f
    private var rimNode: RenderNode? = null
    private var foam: FoamRenderer? = null
    private var foamFailed = false
    private var gooRim = -1f
    private var gooCore = -1f
    private var coreNode: RenderNode? = null
    private val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { blendMode = BlendMode.CLEAR }

    /**
     * Gooey metaballs: soft blobs drawn into a RenderNode, blurred, then alpha-thresholded so
     * neighbours fuse and split like liquid. Two layers (pale rim + saturated core) give depth;
     * drifting "pores" punched out before the blur become morphing cells.
     */
    private fun drawMatter(canvas: Canvas, dt: Float) {
        val n = shown.size
        if (n == 0 || width == 0) return
        val w = width.toFloat()
        val h = height.toFloat()
        val maxH = h * sizeFraction
        val level = levelNow
        val beat = max(beatNow, snareNow * 0.6f)
        var treble = 0f
        for (k in (n * 2 / 3) until n) treble += shown[k]
        treble /= (n - n * 2 / 3)

        val mb = matterSettings.blobs.coerceIn(6, 40)
        scroll = (scroll + dt * (level * 220f + beat * 120f) * density * matterSettings.flow) % (w + 2 * w / mb)
        val hw = Build.VERSION.SDK_INT >= 31 && canvas.isHardwareAccelerated
        if (hw) {
            drawMatterLayer(canvas, coreOnly = false, w, h, maxH, level, beat, treble)
            drawMatterLayer(canvas, coreOnly = true, w, h, maxH, level, beat, treble)
        } else {
            // Pre-Android 12: no RenderEffect, so plain soft circles (no fusing).
            matterBlobs(w, h, maxH, beat, 1f) { x, y, r, t ->
                fill.color = colorAt(t)
                fill.alpha = 190
                canvas.drawCircle(x, y, r, fill)
            }
            fill.alpha = 255
        }
    }

    @TargetApi(33)
    private fun drawFoam(canvas: Canvas, dt: Float, level: Float, beat: Float, treble: Float): Boolean = try {
        val f = foam ?: FoamRenderer(density).also { foam = it }
        f.shadowFoam = matterSettings.shadow; f.gloss = matterSettings.gloss; f.tint = matterSettings.tint
        f.draw(canvas, width, height, dt, shown, level, beat, treble, sizeFraction, matterSettings,
            if (palActive && !monochrome) pal.copyOf() else null, gradientColors(4), monochrome)
        true
    } catch (e: RuntimeException) {
        foamFailed = true
        android.util.Log.e("PulseOverlay", "Foam shader failed; using classic matter", e)
        false
    }

    @TargetApi(31)
    private fun drawMatterLayer(
        canvas: Canvas, coreOnly: Boolean, w: Float, h: Float, maxH: Float,
        level: Float, beat: Float, treble: Float,
    ) {
        val node = (if (coreOnly) coreNode else rimNode) ?: RenderNode(if (coreOnly) "core" else "rim").also {
            if (coreOnly) coreNode = it else rimNode = it
        }
        val goo = matterSettings.gooeyness
        val applied = if (coreOnly) gooCore else gooRim
        if (node.width != width || node.height != height || applied != goo) {
            if (coreOnly) gooCore = goo else gooRim = goo
            node.setPosition(0, 0, width, height)
            // alpha' = 20·α − 9·255 → hard edge around α≈0.45 after the blur = liquid surface
            val threshold = ColorMatrix(floatArrayOf(
                1f, 0f, 0f, 0f, 0f,
                0f, 1f, 0f, 0f, 0f,
                0f, 0f, 1f, 0f, 0f,
                0f, 0f, 0f, 20f, -9f * 255f,
            ))
            node.setRenderEffect(
                RenderEffect.createChainEffect(
                    RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(threshold)),
                    RenderEffect.createBlurEffect(14f * density * matterSettings.gooeyness, 14f * density * matterSettings.gooeyness, Shader.TileMode.DECAL),
                )
            )
        }
        val rc = node.beginRecording()
        val scale = if (coreOnly) 0.62f else 1f
        fill.shader = LinearGradient(0f, 0f, w, 0f,
            gradientColors(5, towardWhite = if (coreOnly) 0f else matterSettings.rim), null, Shader.TileMode.CLAMP)
        // A floor keeps the matter anchored to the bottom edge so blobs grow out of one body.
        val floorH = ((if (coreOnly) 6f else 14f) * density + level * maxH * 0.18f * scale) * matterSettings.floor
        rc.drawRect(-w * 0.1f, h - floorH, w * 1.1f, h + 40f * density, fill)
        matterBlobs(w, h, maxH, beat, scale) { x, y, r, _ -> rc.drawCircle(x, y, r, fill) }
        fill.shader = null

        // Pores drift sideways and breathe with the treble.
        val matterTop = h - maxH * (0.25f + level * 0.75f)
        for ((pi, p) in pores.withIndex()) {
            if (pi >= matterSettings.pores) break
            if (coreOnly != (p.size < 0.5f)) continue // split pores between the layers
            val px = ((p.x + time * p.speed) % 1f) * w
            val py = matterTop + (h - matterTop) * (0.15f + 0.8f * p.y)
            val pr = (if (coreOnly) 4f else 7f) * density * (1f + 1.6f * treble) * matterSettings.poreSize *
                (0.7f + 0.3f * sin(time * 2f + p.phase))
            rc.drawCircle(px, py, pr, clearPaint)
        }
        node.endRecording()
        canvas.drawRenderNode(node)
    }

    /** Emits blob circles (x, y, radius, colour position) along the bottom, flowing with [scroll]. */
    private inline fun matterBlobs(
        w: Float, h: Float, maxH: Float, beat: Float, scale: Float,
        emit: (Float, Float, Float, Float) -> Unit,
    ) {
        val n = shown.size
        val mb = matterSettings.blobs.coerceIn(6, 40)
        val slot = w / mb
        for (i in 0 until mb + 2) {
            var x = ((i * slot + scroll) % (w + 2 * slot)) - slot
            x += sin(time * 0.9f + i * 1.7f) * slot * 0.35f * matterSettings.wobble
            val t = (x / w).coerceIn(0f, 1f)
            val e = shown[(t * (n - 1)).toInt()] // energy of the band under this point of the screen
            val r = (slot * 0.42f + e * maxH * 0.42f + beat * slot * 0.35f) * scale * matterSettings.blobSize
            val y = h - r * 0.3f - e * maxH * 0.38f * scale + sin(time * 1.3f + i) * 3f * density
            emit(x, y, r, t)
        }
    }

    companion object {
        private const val STALE_NANOS = 120_000_000L
        private val GLOW_STYLES = setOf(VizStyle.BARS, VizStyle.MIRROR, VizStyle.WAVE, VizStyle.RING, VizStyle.SALT, VizStyle.MATTER, VizStyle.TERRAIN, VizStyle.STREAKS, VizStyle.SHAPES)
        private val SPARKLE_STYLES = setOf(VizStyle.BARS, VizStyle.MIRROR, VizStyle.WAVE, VizStyle.RING, VizStyle.GLASS)
        private val SNOW_STYLES = setOf(VizStyle.BARS, VizStyle.MIRROR, VizStyle.GLASS, VizStyle.STREAKS)
        private const val PAUSE_GRACE_NANOS = 80_000_000L
        private const val GLASS_BARS = 20
        private const val MATTER_BLOBS = 18
        private const val PORES = 60

        private fun lerpColor(a: Int, b: Int, f: Float): Int {
            val t = f.coerceIn(0f, 1f)
            return Color.argb(
                (Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * t).toInt(),
                (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
                (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
                (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt(),
            )
        }
    }
}
