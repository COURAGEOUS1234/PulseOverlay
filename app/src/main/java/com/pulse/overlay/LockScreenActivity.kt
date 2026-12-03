package com.pulse.overlay

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController

/**
 * Pulse on the lock screen. Android hides overlay windows while the lock screen is up unless an app
 * window is shown on top of it, so this transparent, show-when-locked screen sits over the keyguard
 * (your wallpaper shows through) with the theme clock — and while it's up, the visualiser overlay is
 * allowed to draw too. Swipe up or double-tap to bring up your PIN / fingerprint and unlock.
 */
class LockScreenActivity : Activity() {
    private lateinit var prefs: Prefs

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        instance = this
        prefs = Prefs(this)
        setShowWhenLocked(true)
        window.insetsController?.let {
            it.hide(WindowInsets.Type.navigationBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        val v = LockView(this, prefs)
        setContentView(v)
        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean { unlock(); return true }
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (vy < -600f) { unlock(); return true }
                return false
            }
        })
        v.setOnTouchListener { _, e -> gd.onTouchEvent(e); true }
    }

    private fun unlock() {
        val km = getSystemService(KeyguardManager::class.java)
        if (!km.isKeyguardLocked) { finish(); return }
        km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() { finish() }
        })
    }

    override fun onDestroy() { if (instance === this) instance = null; super.onDestroy() }

    companion object {
        @Volatile var instance: LockScreenActivity? = null
    }

    private class LockView(ctx: Context, private val prefs: Prefs) : View(ctx) {
        private val clock = ClockRenderer(resources.displayMetrics.density)
        private val hint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(200, 255, 255, 255); textAlign = Paint.Align.CENTER
            textSize = 13f * resources.displayMetrics.density; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            letterSpacing = 0.08f; setShadowLayer(6f, 0f, 0f, Color.argb(140, 0, 0, 0))
        }
        private var lastNs = 0L
        private val idle = SpectrumProcessor(bandCount = 128)

        private fun colorAt(t: Float): Int {
            val p = VisualizerService.livePalette
            if (p == null || p.isEmpty()) return Color.HSVToColor(floatArrayOf((200f + 160f * t) % 360f, 0.7f, 1f))
            val x = t.coerceIn(0f, 1f) * (p.size - 1); val i = x.toInt().coerceAtMost(p.size - 2).coerceAtLeast(0)
            return if (p.size == 1) p[0] else CartoonKit.mix(p[i], p[i + 1], x - i)
        }

        override fun onDraw(canvas: Canvas) {
            val pr = VisualizerService.liveProcessor ?: idle
            clock.set.apply {
                look = prefs.f("sb_look", ClockLook.CRYSTAL.ordinal.toFloat()).toInt()
                h24 = prefs.b("sb_24h", android.text.format.DateFormat.is24HourFormat(context))
                seconds = prefs.b("sb_sec", false); date = prefs.b("sb_date", true)
                sizeDp = prefs.f("sb_csize", 84f); pulse = prefs.f("sb_pulse", 1f)
            }
            val now = System.nanoTime(); val dt = if (lastNs == 0L) 0.016f else ((now - lastNs) / 1e9f).coerceAtMost(0.1f); lastNs = now
            val style = runCatching { Prefs(context).style }.getOrDefault(VizStyle.BARS)
            clock.draw(canvas, width / 2f, height * 0.2f, style, pr.level, pr.beat, ::colorAt, false, pr.bands, dt)
            canvas.drawText("Swipe up to unlock", width / 2f, height * 0.5f, hint)
            postInvalidateOnAnimation()
        }
    }
}
