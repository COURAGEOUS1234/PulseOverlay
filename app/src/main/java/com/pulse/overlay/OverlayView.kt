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

    val salt = SaltSim(resources.displayMetrics.density)
    private var obsidian: ObsidianRenderer? = null
    val obsidianSettings = ObsidianSettings()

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

        // Render-side easing so the 20 Hz Visualizer source still animates smoothly at 60/120 Hz.
        var target = processor.bands
        beatNow = processor.beat
        levelNow = processor.level
        val nowN = android.os.SystemClock.elapsedRealtimeNanos()
        // If the player itself says nothing is playing, trust it over the audio stream.
        val sessionSilent = if (playState?.playing == false) {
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
        val playersSilent = if (playersEverSeen && mediaPlayers == 0) {
            if (noPlayersSince == 0L) noPlayersSince = nowN
            nowN - noPlayersSince > PAUSE_GRACE_NANOS
        } else { noPlayersSince = 0L; false }
        val stale = sessionSilent || playersSilent || nowN - processor.lastFrameNanos > STALE_NANOS
        if (stale) { // no audio arriving (everything paused): fall to silence, don't freeze
            if (silent.size != target.size) silent = FloatArray(target.size)
            target = silent; beatNow = 0f; levelNow = 0f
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
        if (shown.size != target.size) shown = FloatArray(target.size)
        val ease = 0.2f + 0.8f * response
        for (i in shown.indices) shown[i] += (target[i] - shown[i]) * ease
        val w = if (stale) silentWave else processor.wave
        if (w.size == shownWave.size) for (i in w.indices) shownWave[i] += (w[i] - shownWave[i]) * 0.5f
        // Animation clock only runs while there is sound: no idle drift, wobble or colour cycling.
        val activity = min(1f, levelNow * 5f)
        time += dt * activity
        hueShift = (hueShift + dt * 15f * activity) % 360f
        updatePalette()

        when (style) {
            VizStyle.BARS -> drawBars(canvas, mirrored = false)
            VizStyle.MIRROR -> drawBars(canvas, mirrored = true)
            VizStyle.WAVE -> drawWave(canvas)
            VizStyle.RING -> drawRing(canvas)
            VizStyle.GLASS -> drawGlass(canvas)
            VizStyle.MATTER -> drawMatter(canvas, dt)
            VizStyle.OBSIDIAN -> drawObsidian(canvas, dt)
            VizStyle.SALT -> {
                salt.step(width, height, dt, shown, beatNow, sizeFraction)
                salt.draw(canvas, ::colorAt, monochrome)
            }
        }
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
        )
        var y = 60f * density
        for (l in lines) { canvas.drawText(l, 12f * density, y, diagPaint); y += diagPaint.textSize * 1.35f }
    }

    // ---------------------------------------------------------------- colour

    private fun updatePalette() {
        val target = albumPalette
        if (target == null || target.size != pal.size) {
            palActive = false
            return
        }
        if (!palActive) {
            target.copyInto(pal)
            palActive = true
        } else {
            for (k in pal.indices) pal[k] = lerpColor(pal[k], target[k], 0.06f)
        }
    }

    /** Colour at position t ∈ 0..1 across the visual. */
    private fun colorAt(t: Float): Int {
        if (monochrome) return Color.rgb(245, 243, 236)
        if (palActive) {
            val pos = t.coerceIn(0f, 1f) * (pal.size - 1)
            val i = floor(pos).toInt().coerceAtMost(pal.size - 2)
            return lerpColor(pal[i], pal[i + 1], pos - i)
        }
        hsv[0] = (hueShift + 280f * t) % 360f
        return Color.HSVToColor(hsv)
    }

    private fun color(i: Int, n: Int) = colorAt(i.toFloat() / max(1, n - 1))

    private fun gradientColors(stops: Int, towardWhite: Float = 0f) = IntArray(stops) {
        lerpColor(colorAt(it.toFloat() / (stops - 1)), Color.WHITE, towardWhite)
    }

    // ---------------------------------------------------------------- classic styles

    private fun drawBars(canvas: Canvas, mirrored: Boolean) {
        val n = shown.size
        if (n == 0) return
        val h = height.toFloat()
        val maxH = h * sizeFraction * if (mirrored) 0.5f else 1f
        val slot = width.toFloat() / n
        val barW = slot * 0.72f
        val radius = barW * 0.35f
        for (i in 0 until n) {
            val bh = shown[i] * maxH
            if (bh < density) continue
            val left = i * slot + (slot - barW) / 2f
            fill.color = color(i, n)
            canvas.drawRoundRect(left, h - bh, left + barW, h + radius, radius, radius, fill)
            if (mirrored) canvas.drawRoundRect(left, -radius, left + barW, bh, radius, radius, fill)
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
        stroke.shader = LinearGradient(0f, 0f, width.toFloat(), 0f, gradientColors(3), null, Shader.TileMode.CLAMP)
        canvas.drawPath(path, stroke)
        stroke.shader = null
    }

    private fun drawRing(canvas: Canvas) {
        val n = shown.size
        if (n == 0) return
        val cx = width / 2f
        val cy = height / 2f
        val minDim = min(width, height).toFloat()
        val baseR = minDim * 0.16f
        val maxLen = minDim * sizeFraction * 0.7f
        stroke.strokeWidth = max(2f * density, (PI * baseR / n).toFloat() * 0.7f)
        for (i in 0 until n) {
            val len = shown[i] * maxLen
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
                canvas, width, height, dt, shown, levelNow, beatNow, sizeFraction,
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
        val beat = beatNow
        var treble = 0f
        for (k in (n * 2 / 3) until n) treble += shown[k]
        treble /= (n - n * 2 / 3)

        scroll = (scroll + dt * (level * 220f + beat * 120f) * density) % (w + 2 * w / MATTER_BLOBS)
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

    @TargetApi(31)
    private fun drawMatterLayer(
        canvas: Canvas, coreOnly: Boolean, w: Float, h: Float, maxH: Float,
        level: Float, beat: Float, treble: Float,
    ) {
        val node = (if (coreOnly) coreNode else rimNode) ?: RenderNode(if (coreOnly) "core" else "rim").also {
            if (coreOnly) coreNode = it else rimNode = it
        }
        if (node.width != width || node.height != height) {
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
                    RenderEffect.createBlurEffect(14f * density, 14f * density, Shader.TileMode.DECAL),
                )
            )
        }
        val rc = node.beginRecording()
        val scale = if (coreOnly) 0.62f else 1f
        fill.shader = LinearGradient(0f, 0f, w, 0f,
            gradientColors(5, towardWhite = if (coreOnly) 0f else 0.6f), null, Shader.TileMode.CLAMP)
        // A floor keeps the matter anchored to the bottom edge so blobs grow out of one body.
        val floorH = (if (coreOnly) 6f else 14f) * density + level * maxH * 0.18f * scale
        rc.drawRect(-w * 0.1f, h - floorH, w * 1.1f, h + 40f * density, fill)
        matterBlobs(w, h, maxH, beat, scale) { x, y, r, _ -> rc.drawCircle(x, y, r, fill) }
        fill.shader = null

        // Pores drift sideways and breathe with the treble.
        val matterTop = h - maxH * (0.25f + level * 0.75f)
        for (p in pores) {
            if (coreOnly != (p.size < 0.5f)) continue // split pores between the layers
            val px = ((p.x + time * p.speed) % 1f) * w
            val py = matterTop + (h - matterTop) * (0.15f + 0.8f * p.y)
            val pr = (if (coreOnly) 4f else 7f) * density * (1f + 1.6f * treble) *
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
        val slot = w / MATTER_BLOBS
        for (i in 0 until MATTER_BLOBS + 2) {
            var x = ((i * slot + scroll) % (w + 2 * slot)) - slot
            x += sin(time * 0.9f + i * 1.7f) * slot * 0.35f
            val t = (x / w).coerceIn(0f, 1f)
            val e = shown[(t * (n - 1)).toInt()] // energy of the band under this point of the screen
            val r = (slot * 0.42f + e * maxH * 0.42f + beat * slot * 0.35f) * scale
            val y = h - r * 0.3f - e * maxH * 0.38f * scale + sin(time * 1.3f + i) * 3f * density
            emit(x, y, r, t)
        }
    }

    companion object {
        private const val STALE_NANOS = 120_000_000L
        private const val PAUSE_GRACE_NANOS = 80_000_000L
        private const val GLASS_BARS = 20
        private const val MATTER_BLOBS = 18
        private const val PORES = 28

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
