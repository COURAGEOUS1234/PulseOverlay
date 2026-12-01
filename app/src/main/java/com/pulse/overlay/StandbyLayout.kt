package com.pulse.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import kotlin.random.Random

/**
 * The standby ("always-on") screen: pure black, the visualiser, and a clock styled to match the theme.
 * Shared by [StandbyActivity] (shown over the lock screen when the screen goes off) and [PulseDream]
 * (Android screensaver while charging). Shifts everything a few pixels every minute against burn-in.
 */
class StandbyLayout(context: Context, private val prefs: Prefs) : FrameLayout(context) {
    private val processor = VisualizerService.liveProcessor ?: SpectrumProcessor(bandCount = 128)
    val viz = OverlayView(context, processor)
    private val clock = ClockRenderer(resources.displayMetrics.density)
    private var lastNs = 0L
    private val clockView = object : View(context) {
        override fun onDraw(canvas: Canvas) {
            if (viz.albumPalette !== VisualizerService.livePalette) viz.albumPalette = VisualizerService.livePalette
            if (prefs.b("sb_clock", true)) {
                val y = height * when (prefs.f("sb_pos", 0f).toInt()) { 1 -> 0.42f; 2 -> 0.3f; else -> 0.17f }
                val now = System.nanoTime(); val dt = if (lastNs == 0L) 0.016f else ((now - lastNs) / 1e9f).coerceAtMost(0.1f); lastNs = now
                clock.draw(canvas, width / 2f, y, viz.style, processor.level, processor.beat, viz::accent, viz.monochrome, processor.bands, dt)
            }
            postInvalidateOnAnimation()
        }
    }
    private val rnd = Random(System.nanoTime())
    private val shift = object : Runnable {
        override fun run() {
            if (prefs.b("sb_shift", true)) {
                val d = resources.displayMetrics.density * 6f
                translationX = (rnd.nextFloat() - 0.5f) * 2 * d; translationY = (rnd.nextFloat() - 0.5f) * 2 * d
            }
            postDelayed(this, 60_000)
        }
    }

    init {
        setBackgroundColor(Color.BLACK)
        addView(viz, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(clockView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        apply()
    }

    fun apply() {
        viz.configureFrom(prefs)
        val theme = prefs.f("sb_theme", -1f).toInt()
        if (theme in VizStyle.entries.indices) viz.style = VizStyle.entries[theme]
        viz.sizeFraction = prefs.f("sb_size", 0.35f)
        viz.edgeGlow = if (prefs.b("sb_edge", false)) viz.edgeGlow else 0f
        viz.diagnostics = false
        viz.albumPalette = VisualizerService.livePalette
        clock.set.apply {
            look = prefs.f("sb_look", ClockLook.CRYSTAL.ordinal.toFloat()).toInt(); h24 = prefs.b("sb_24h", android.text.format.DateFormat.is24HourFormat(context))
            seconds = prefs.b("sb_sec", false); date = prefs.b("sb_date", true)
            sizeDp = prefs.f("sb_csize", 84f); pulse = prefs.f("sb_pulse", 1f)
        }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); post(shift) }
    override fun onDetachedFromWindow() { removeCallbacks(shift); super.onDetachedFromWindow() }
}
