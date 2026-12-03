package com.pulse.overlay

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.SystemClock
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.WindowManager
import android.widget.Toast

/**
 * Foreground service that owns the audio source and the system overlay window.
 * Started with projection data → playback capture; without → global Visualizer.
 */
class VisualizerService : Service() {

    private lateinit var prefs: Prefs
    private lateinit var windowManager: WindowManager
    private val processor = SpectrumProcessor(bandCount = 128)
    private var overlay: OverlayView? = null
    private var params: WindowManager.LayoutParams? = null
    private var source: AudioSource? = null
    private var projection: MediaProjection? = null
    private var backdrop: ScreenBackdrop? = null
    private var backdropFailed = false
    private var artWatcher: MediaArtWatcher? = null
    private var playWatcher: PlaybackStateWatcher? = null
    private var sound: SoundEngine? = null
    private val appHandler = Handler(Looper.getMainLooper())
    private var appWatchOn = false
    private val appTick = object : Runnable {
        override fun run() {
            val hidden = prefs.hiddenApps
            val fg = ForegroundApp.current(this@VisualizerService)
            overlay?.hiddenByApp = fg != null && fg in hidden
            appHandler.postDelayed(this, 700)
        }
    }

    /** Real audio EQ/effects on announced player sessions (runs while the service runs). */
    private fun updateSound() {
        val st = prefs.soundSettings()
        if (!st.enabled) { sound?.stop(); sound = null; return }
        val eng = sound ?: SoundEngine(this).also { sound = it }
        eng.settings = st
        eng.start()
        overlay?.soundStatus = { eng.status }
    }

    /** Poll the foreground app (needs Usage access) only when there are hide rules. */
    private fun updateAppWatcher() {
        val want = prefs.hiddenApps.isNotEmpty() && ForegroundApp.hasAccess(this)
        if (want && !appWatchOn) { appWatchOn = true; appHandler.post(appTick) }
        if (!want && appWatchOn) { appWatchOn = false; appHandler.removeCallbacks(appTick); overlay?.hiddenByApp = false }
    }
    private var artHintShown = false
    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() = stopSelf() // user revoked capture from the system UI
    }

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> applyPrefs() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        windowManager = getSystemService(WindowManager::class.java)
        prefs.listen(prefListener)
        liveProcessor = processor
        standbyHook = { on -> overlay?.visibility = if (on) android.view.View.GONE else android.view.View.VISIBLE }
        val f = IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_USER_PRESENT) }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenReceiver, f, Context.RECEIVER_NOT_EXPORTED) else registerReceiver(screenReceiver, f)
    }

    private var standbyLaunchedAt = 0L

    /** Screen came on while locked: show Pulse's lock screen (if enabled) so the visualiser can draw over it. */
    private fun maybeShowLockScreen(ctx: Context) {
        if (!prefs.b("ls_on", false)) return
        if (SystemClock.elapsedRealtime() - standbyLaunchedAt < 3000) return   // that wake-up was our own standby
        val km = getSystemService(android.app.KeyguardManager::class.java)
        if (!km.isKeyguardLocked) return
        if (prefs.b("ls_music", true) && processor.level < 0.004f) return
        try {
            startActivity(Intent(ctx, LockScreenActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        } catch (e: RuntimeException) { android.util.Log.w("PulseOverlay", "lock screen launch blocked", e) }
    }

    /** Screen went off: open the standby display if the Always-on settings say so. */
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_USER_PRESENT -> { LockScreenActivity.instance?.finish(); return }
                Intent.ACTION_SCREEN_ON -> { maybeShowLockScreen(ctx); return }
                Intent.ACTION_SCREEN_OFF -> LockScreenActivity.instance?.finish()
                else -> return
            }
            // the user just switched standby itself off with the power button: leave the screen off
            if (SystemClock.elapsedRealtime() - standbyDismissedAt < 2500) return
            val mode = prefs.f("sb_auto", 0f).toInt()   // 0 off · 1 while music plays · 2 while charging · 3 always
            val charging = getSystemService(BatteryManager::class.java).isCharging
            val music = processor.level > 0.004f
            val go = when (mode) { 1 -> music; 2 -> charging; 3 -> true; else -> false }
            if (!go) return
            standbyLaunchedAt = SystemClock.elapsedRealtime()
            try {
                startActivity(Intent(ctx, StandbyActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
            } catch (e: RuntimeException) {
                android.util.Log.w("PulseOverlay", "standby launch blocked", e)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_NEXT_STYLE) {
            val all = VizStyle.entries
            prefs.style = all[(prefs.style.ordinal + 1) % all.size] // listener applies it live
            if (overlay == null) stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        teardownAudio() // restarting with a new mode or a fresh projection token

        val data: Intent? = intent?.let {
            if (Build.VERSION.SDK_INT >= 33) it.getParcelableExtra(EXTRA_DATA, Intent::class.java)
            else @Suppress("DEPRECATION") it.getParcelableExtra<Intent>(EXTRA_DATA)
        }
        val resultCode = intent?.getIntExtra(EXTRA_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val useCapture = data != null

        // Must be in the foreground with the right type BEFORE getMediaProjection() on Android 14+.
        val type = if (useCapture) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        else ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        try {
            startForeground(NOTIF_ID, buildNotification(useCapture), type)
        } catch (e: Exception) {
            fail("Couldn't start foreground service: ${e.message}")
            return START_NOT_STICKY
        }

        showOverlay()

        val src: AudioSource = try {
            if (useCapture && data != null) {
                val mpm = getSystemService(MediaProjectionManager::class.java)
                val mp = mpm.getMediaProjection(resultCode, data)
                    ?: throw IllegalStateException("Capture permission was not granted")
                mp.registerCallback(projectionCallback, Handler(Looper.getMainLooper()))
                projection = mp
                if (prefs.mode == SourceMode.AUTO) AutoSource(mp, processor) else PlaybackCaptureSource(mp)
            } else {
                GlobalVisualizerSource()
            }
        } catch (e: Exception) {
            fail(e.message ?: "Couldn't create audio source")
            return START_NOT_STICKY
        }

        // Capture is 16-bit (real silence ≈ −90 dB+); the Visualizer is 8-bit, so its rounding
        // noise alone reaches ≈ −42 dB and needs a higher gate.
        // Pause/silence comes from the player state now, so the capture gate only needs to reject
        // true digital silence (≈ −85 dBFS); quiet classical passages stay visible.
        // The Visualizer is 8-bit: its rounding noise alone reaches ≈ −42 dB.
        processor.gate = if (src is PlaybackCaptureSource || src is AutoSource) 0.000056f else 0.03f
        overlay?.diagSource = when (src) { is AutoSource -> "auto"; is PlaybackCaptureSource -> "capture"; else -> "visualizer" }
        overlay?.captureSource = (src as? AutoSource)?.capture ?: src as? PlaybackCaptureSource
        overlay?.autoSource = src as? AutoSource
        if (playWatcher == null) {
            val pw = PlaybackStateWatcher(this)
            if (pw.start()) { playWatcher = pw; overlay?.playState = pw }
        }
        try {
            src.start(processor)
            val cap = (src as? AutoSource)?.capture ?: src as? PlaybackCaptureSource
            if (cap != null && cap.routedToMic) {
                // Never visualise the room: this device handed us a microphone instead of the mix.
                src.stop()
                fail("This phone routed capture to the microphone (${cap.routeName}). Use Global Visualizer mode.")
                return START_NOT_STICKY
            }
            source = src
            running = true
            updateBackdrop()
        } catch (e: Exception) {
            val hint = if (useCapture) "" else " — try Playback capture mode instead"
            fail("Audio source failed: ${e.message}$hint")
        }
        return START_NOT_STICKY
    }

    private fun showOverlay() {
        if (overlay != null) return
        val view = OverlayView(this, processor)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED, // (deprecated flag still honoured for overlays over a show-when-locked window)
            PixelFormat.TRANSLUCENT,
        ).apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            if (Build.VERSION.SDK_INT >= 30) fitInsetsTypes = 0
            title = "PulseOverlay"
            // Ask for the panel's highest refresh rate (e.g. 120 Hz) so motion is as smooth as the screen.
            val disp = getSystemService(android.hardware.display.DisplayManager::class.java)
                .getDisplay(android.view.Display.DEFAULT_DISPLAY)
            val modes = disp?.supportedModes ?: emptyArray()
            preferredRefreshRate = modes.maxOfOrNull { it.refreshRate } ?: 60f
        }
        overlay = view
        params = lp
        applyPrefs(updateWindow = false)
        windowManager.addView(view, lp)
    }

    private fun applyPrefs(updateWindow: Boolean = true) {
        val view = overlay ?: return
        val lp = params ?: return
        view.configureFrom(prefs)
        processor.balance = prefs.balance
        updateAppWatcher()
        updateSound()
        processor.decayPerSec = kotlin.math.max(1.2f + 5f * prefs.response, prefs.f("decay_fall", 0f)) // smooth → tight; never slower than the chosen fall speed
        lp.alpha = Prefs.MAX_OPACITY // ≤ 0.8 keeps touch pass-through; visibility is applied per layer in the view
        if (updateWindow && view.isAttachedToWindow) windowManager.updateViewLayout(view, lp)
        updateBackdrop()
        updateArtWatcher()
    }

    /** Real glass blur needs a screen copy: only in playback-capture mode, Android 12+. */
    private fun updateBackdrop(forceRestart: Boolean = false) {
        val mp = projection
        val want = prefs.style == VizStyle.GLASS && mp != null && Build.VERSION.SDK_INT >= 31 && !backdropFailed
        if (want && mp != null) {
            val bd = backdrop ?: ScreenBackdrop(this, mp).also { backdrop = it }
            try {
                if (forceRestart || !bd.isActive) bd.start()
                overlay?.backdrop = bd
            } catch (e: Exception) {
                backdropFailed = true // e.g. user shared a single app, or the ROM refuses a second display
                overlay?.backdrop = null
                Toast.makeText(applicationContext, "Glass blur unavailable here (${e.javaClass.simpleName}); using frosted glass", Toast.LENGTH_LONG).show()
            }
        } else {
            overlay?.backdrop = null
            backdrop?.pause()
        }
    }

    private fun updateArtWatcher() {
        if (prefs.colorMode != ColorMode.ALBUM_ART) {
            artWatcher?.stop()
            artWatcher = null
            overlay?.albumPalette = null
            livePalette = null
            return
        }
        if (artWatcher != null) return
        val watcher = MediaArtWatcher(this) { palette -> overlay?.albumPalette = palette; livePalette = palette }
        if (watcher.start()) {
            artWatcher = watcher
        } else if (!artHintShown) {
            artHintShown = true
            Toast.makeText(applicationContext, "Album colours need notification access: open Pulse Overlay to grant it", Toast.LENGTH_LONG).show()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (overlay?.backdrop != null) updateBackdrop(forceRestart = true) // rotation: resize the screen copy
    }

    private fun buildNotification(capture: Boolean): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Visualiser", NotificationManager.IMPORTANCE_LOW)
        )
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val stopPi = PendingIntent.getService(
            this, 0, Intent(this, VisualizerService::class.java).setAction(ACTION_STOP), flags
        )
        val openPi = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), flags)
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_pulse)
            .setContentTitle("Visualiser running")
            .setContentText(if (capture) "Playback capture" else "Global Visualizer")
            .setOngoing(true)
            .setContentIntent(openPi)
            .addAction(Notification.Action.Builder(null, "Next theme", PendingIntent.getService(
                this, 2, Intent(this, VisualizerService::class.java).setAction(ACTION_NEXT_STYLE), flags)).build())
            .addAction(Notification.Action.Builder(null, "Stop", stopPi).build())
            .build()
    }

    private fun fail(message: String) {
        Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()
        stopSelf()
    }

    private fun teardownAudio() {
        source?.stop()
        source = null
        overlay?.backdrop = null
        backdrop?.release()
        backdrop = null
        backdropFailed = false
        projection?.let {
            it.unregisterCallback(projectionCallback) // else our own stop() would stopSelf() a restarted session
            it.stop()
        }
        projection = null
    }

    override fun onDestroy() {
        running = false
        try { unregisterReceiver(screenReceiver) } catch (_: IllegalArgumentException) {}
        if (liveProcessor === processor) liveProcessor = null
        standbyHook = null
        teardownAudio()
        prefs.unlisten(prefListener)
        appHandler.removeCallbacks(appTick)
        sound?.stop()
        sound = null
        playWatcher?.stop()
        playWatcher = null
        artWatcher?.stop()
        artWatcher = null
        overlay?.let { if (it.isAttachedToWindow) windowManager.removeView(it) }
        overlay = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "pulse"
        private const val NOTIF_ID = 1
        private const val ACTION_STOP = "com.pulse.overlay.STOP"
        private const val ACTION_NEXT_STYLE = "com.pulse.overlay.NEXT_STYLE"
        private const val EXTRA_CODE = "code"
        private const val EXTRA_DATA = "data"

        @Volatile var running = false
            private set

        /** Shared with the standby screen / screensaver so they show the same live audio. */
        @Volatile var liveProcessor: SpectrumProcessor? = null
        @Volatile var livePalette: IntArray? = null
        @Volatile var standbyDismissedAt = 0L
        private var standbyHook: ((Boolean) -> Unit)? = null

        /** Hide the overlay while the standby screen is up (otherwise it would draw twice). */
        fun setStandby(on: Boolean) { standbyHook?.invoke(on) }

        fun startCapture(ctx: Context, resultCode: Int, data: Intent) {
            ctx.startForegroundService(
                Intent(ctx, VisualizerService::class.java)
                    .putExtra(EXTRA_CODE, resultCode)
                    .putExtra(EXTRA_DATA, data)
            )
        }

        fun startVisualizer(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, VisualizerService::class.java))
        }

        fun nextStyle(ctx: Context) {
            ctx.startService(Intent(ctx, VisualizerService::class.java).setAction(ACTION_NEXT_STYLE))
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, VisualizerService::class.java))
        }
    }
}
