package com.pulse.overlay

/** Applies every visual setting to a visualiser view (shared by the overlay, standby screen and screensaver). */
fun OverlayView.configureFrom(prefs: Prefs) {
    vizAlpha = prefs.opacity / Prefs.MAX_OPACITY
    snowAlpha = prefs.f("snow_vis", 1f)
    fallPerSec = prefs.f("decay_fall", 0f)
        style = prefs.style
        sizeFraction = prefs.size
        monochrome = prefs.colorMode == ColorMode.WHITE
        diagnostics = prefs.diagnostics
        stereo = prefs.stereo
        springiness = prefs.springiness
        barCount = prefs.barCount
        barThickness = prefs.barThickness
        edgeWidthDp = prefs.edgeWidthDp
        edgeSoftDp = prefs.edgeSoftDp
        edgeBase = prefs.edgeBase
        edgeSpin = prefs.edgeSpin
        edgeTrigger = prefs.edgeTrigger
        terrain.detail = prefs.terrainDetail
        terrain.hud = prefs.terrainHud
        applyThemeKnobs(prefs)
        glow = prefs.glow
        edgeGlow = prefs.edgeGlow
        sparkles = prefs.sparkles
        bottomFade = prefs.bottomFade
        response = prefs.response
        syncDelayMs = prefs.syncDelayMs
        obsidianSettings.apply {
            height = prefs.obs("height", 1f)
            saturation = prefs.obs("sat", 1.1f)
            gloss = prefs.obs("gloss", 1f)
            rimWidth = prefs.obs("rim", 1f)
            droplets = prefs.obs("drops", 1f)
            nebula = prefs.obs("neb", 1f)
        }
        salt.apply {
            grainPx = prefs.grainPx
            targetCount = prefs.grainCount
            bounciness = prefs.bounciness
            heaviness = prefs.heaviness
            sensitivity = prefs.sensitivity
        }
}
