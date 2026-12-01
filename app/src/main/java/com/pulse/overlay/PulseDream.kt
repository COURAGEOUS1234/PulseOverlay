package com.pulse.overlay

import android.service.dreams.DreamService

/** Pulse as an Android screensaver (Settings → Display → Screen saver), e.g. while charging. */
class PulseDream : DreamService() {
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        isScreenBright = false
        setContentView(StandbyLayout(this, Prefs(this)))
    }
    override fun onDreamingStarted() { super.onDreamingStarted(); VisualizerService.setStandby(true) }
    override fun onDreamingStopped() { VisualizerService.setStandby(false); super.onDreamingStopped() }
}
