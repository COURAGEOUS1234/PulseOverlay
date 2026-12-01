package com.pulse.overlay

import android.app.Activity
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager

/**
 * Standby display. Android doesn't let apps draw while the panel is truly off, so this wakes the screen
 * into a black, dimmed full-screen view over the lock screen — on OLED the black pixels stay off, which is
 * how it gets close to an always-on display. Double-tap (or the power button) closes it.
 */
class StandbyActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var layout: StandbyLayout
    private val handler = Handler(Looper.getMainLooper())
    private var silentSince = 0L
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> layout.apply(); applyWindow() }

    private val watchdog = object : Runnable {
        override fun run() {
            val p = VisualizerService.liveProcessor
            val now = SystemClock.elapsedRealtime()
            if (p == null || p.level < 0.004f) { if (silentSince == 0L) silentSince = now } else silentSince = 0L
            if (prefs.b("sb_close_silent", true) && silentSince != 0L && now - silentSince > 90_000) { finish(); return }
            handler.postDelayed(this, 5_000)
        }
    }
    private val timeout = Runnable { finish() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setShowWhenLocked(true); setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        layout = StandbyLayout(this, prefs)
        setContentView(layout)
        window.insetsController?.let {
            it.hide(WindowInsets.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        applyWindow()
        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean { finish(); return true }
        })
        layout.setOnTouchListener { _, e -> gd.onTouchEvent(e); true }
    }

    private fun applyWindow() {
        window.attributes = window.attributes.apply { screenBrightness = prefs.f("sb_bright", 0.12f).coerceIn(0.01f, 1f) }
        handler.removeCallbacks(timeout)
        val mins = prefs.f("sb_timeout", 30f)
        if (mins < 120f) handler.postDelayed(timeout, (mins * 60_000).toLong())
    }

    override fun onResume() {
        super.onResume()
        VisualizerService.setStandby(true)
        prefs.listen(prefListener)
        silentSince = 0L
        handler.post(watchdog)
    }

    override fun onPause() {
        prefs.unlisten(prefListener)
        handler.removeCallbacks(watchdog)
        VisualizerService.setStandby(false)
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        // The power button turned the screen off while standby was showing: the user wants it off.
        if (!getSystemService(PowerManager::class.java).isInteractive) {
            VisualizerService.standbyDismissedAt = SystemClock.elapsedRealtime()
            finish()
        }
    }

    override fun onDestroy() { handler.removeCallbacksAndMessages(null); super.onDestroy() }
}
