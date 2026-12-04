package com.pulse.overlay

import android.content.Context
import android.content.SharedPreferences

enum class SourceMode(val label: String) {
    AUTO("Auto (capture, falls back to the player's own stream, e.g. Spotify)"),
    CAPTURE("Playback capture only"),
    GLOBAL_VISUALIZER("Global Visualizer (no consent prompt, device-dependent)"),
}

enum class VizStyle(val label: String) {
    BARS("Bars – bottom"),
    MIRROR("Bars – top + bottom"),
    WAVE("Waveform"),
    RING("Ring – centre"),
    GLASS("Liquid glass bars"),
    MATTER("Morphing matter"),
    OBSIDIAN("Liquid obsidian (Android 13+)"),
    SALT("Salt on a speaker"),
    TERRAIN("Spectral terrain"),
    STREAKS("Streaks"),
    SHAPES("Shapes"),
    TURING("Turing pattern"),
    DOODLE("Doodle monsters"),
    CROWD("Ink crowd"),
    LABYRINTH("Labyrinth"),
    CHROME("Liquid chrome (Android 13+)"),
    CONTOUR("Contour lines (Android 13+)"),
    TIKI("Tiki modern"),
    MELODY("Melody line"),
}

enum class EdgeTrigger(val label: String) { KICK("Kick"), SNARE("Snare"), HATS("Hi-hats"), ALL("All drums"), LEVEL("Loudness") }

enum class ColorMode(val label: String) {
    RAINBOW("Shifting rainbow"),
    ALBUM_ART("From album art (needs notification access)"),
    WHITE("Plain white (salt)"),
}

class Prefs(context: Context) {
    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences("pulse", Context.MODE_PRIVATE)

    var mode: SourceMode
        get() = sp.getString(K_MODE, null)
            ?.let { runCatching { SourceMode.valueOf(it) }.getOrNull() } ?: SourceMode.AUTO
        set(v) = sp.edit().putString(K_MODE, v.name).apply()

    var style: VizStyle
        get() = sp.getString(K_STYLE, null)
            ?.let { runCatching { VizStyle.valueOf(it) }.getOrNull() } ?: VizStyle.BARS
        set(v) = sp.edit().putString(K_STYLE, v.name).apply()

    var colorMode: ColorMode
        get() = sp.getString(K_COLOR, null)
            ?.let { runCatching { ColorMode.valueOf(it) }.getOrNull() } ?: ColorMode.RAINBOW
        set(v) = sp.edit().putString(K_COLOR, v.name).apply()

    /** Window alpha. Capped at 0.8: above that, Android 12+ blocks touches passing through the overlay. */
    var opacity: Float
        get() = sp.getFloat(K_OPACITY, 0.7f).coerceIn(MIN_OPACITY, MAX_OPACITY)
        set(v) = sp.edit().putFloat(K_OPACITY, v.coerceIn(MIN_OPACITY, MAX_OPACITY)).apply()

    /** Fraction of screen height the visual may occupy. */
    var size: Float
        get() = sp.getFloat(K_SIZE, 0.3f).coerceIn(0.1f, 0.7f)
        set(v) = sp.edit().putFloat(K_SIZE, v.coerceIn(0.1f, 0.7f)).apply()

    // ---- Salt theme
    var grainPx: Float
        get() = sp.getFloat("grain_px", 3f).coerceIn(1f, 8f)
        set(v) = sp.edit().putFloat("grain_px", v.coerceIn(1f, 8f)).apply()

    var grainCount: Int
        get() = sp.getInt("grain_count", 20_000).coerceIn(SaltSim.MIN_GRAINS, SaltSim.MAX_GRAINS)
        set(v) = sp.edit().putInt("grain_count", v.coerceIn(SaltSim.MIN_GRAINS, SaltSim.MAX_GRAINS)).apply()

    var bounciness: Float
        get() = sp.getFloat("bounce", 0.45f).coerceIn(0.1f, 0.8f)
        set(v) = sp.edit().putFloat("bounce", v.coerceIn(0.1f, 0.8f)).apply()

    var heaviness: Float
        get() = sp.getFloat("heavy", 1f).coerceIn(0.4f, 2f)
        set(v) = sp.edit().putFloat("heavy", v.coerceIn(0.4f, 2f)).apply()

    var sensitivity: Float
        get() = sp.getFloat("sens", 1f).coerceIn(0.3f, 3f)
        set(v) = sp.edit().putFloat("sens", v.coerceIn(0.3f, 3f)).apply()

    // ---- Motion (all themes)
    var response: Float
        get() = sp.getFloat("response", 0.8f).coerceIn(0f, 1f)
        set(v) = sp.edit().putFloat("response", v.coerceIn(0f, 1f)).apply()

    var syncDelayMs: Int
        get() = sp.getInt("sync_delay", 0).coerceIn(0, 500)
        set(v) = sp.edit().putInt("sync_delay", v.coerceIn(0, 500)).apply()

    // ---- Immersion
    var stereo: Boolean
        get() = sp.getBoolean("stereo", true)
        set(v) = sp.edit().putBoolean("stereo", v).apply()
    var glow: Float
        get() = sp.getFloat("glow", 0.6f)
        set(v) = sp.edit().putFloat("glow", v).apply()
    var edgeGlow: Float
        get() = sp.getFloat("edge_glow", 0.5f)
        set(v) = sp.edit().putFloat("edge_glow", v).apply()
    var sparkles: Boolean
        get() = sp.getBoolean("sparkles", true)
        set(v) = sp.edit().putBoolean("sparkles", v).apply()
    var bottomFade: Boolean
        get() = sp.getBoolean("bottom_fade", true)
        set(v) = sp.edit().putBoolean("bottom_fade", v).apply()
    var balance: Float
        get() = sp.getFloat("balance", 0.6f)
        set(v) = sp.edit().putFloat("balance", v).apply()
    var hiddenApps: Set<String>
        get() = sp.getStringSet("hidden_apps", emptySet()) ?: emptySet()
        set(v) = sp.edit().putStringSet("hidden_apps", v).apply()

    // ---- Motion / bars / edge / terrain
    var springiness: Float          // 0 = no spring (direct), 1 = full bounce
        get() = sp.getFloat("spring", 1f)
        set(v) = sp.edit().putFloat("spring", v).apply()
    var barCount: Int
        get() = sp.getInt("bar_count", 64).coerceIn(10, 5000)
        set(v) = sp.edit().putInt("bar_count", v.coerceIn(10, 5000)).apply()
    var barThickness: Float         // fraction of each bar's slot
        get() = sp.getFloat("bar_thick", 0.72f).coerceIn(0.05f, 1f)
        set(v) = sp.edit().putFloat("bar_thick", v.coerceIn(0.05f, 1f)).apply()
    var edgeWidthDp: Float
        get() = sp.getFloat("edge_w", 6f)
        set(v) = sp.edit().putFloat("edge_w", v).apply()
    var edgeSoftDp: Float
        get() = sp.getFloat("edge_soft", 14f)
        set(v) = sp.edit().putFloat("edge_soft", v).apply()
    var edgeBase: Float             // always-on glow while music plays
        get() = sp.getFloat("edge_base", 0.15f)
        set(v) = sp.edit().putFloat("edge_base", v).apply()
    var edgeSpin: Float             // colour rotation speed around the border
        get() = sp.getFloat("edge_spin", 0f)
        set(v) = sp.edit().putFloat("edge_spin", v).apply()
    var edgeTrigger: EdgeTrigger
        get() = sp.getString("edge_trig", null)?.let { runCatching { EdgeTrigger.valueOf(it) }.getOrNull() } ?: EdgeTrigger.KICK
        set(v) = sp.edit().putString("edge_trig", v.name).apply()
    var terrainDetail: Float
        get() = sp.getFloat("terrain_detail", 1f)
        set(v) = sp.edit().putFloat("terrain_detail", v).apply()
    var terrainHud: Boolean
        get() = sp.getBoolean("terrain_hud", true)
        set(v) = sp.edit().putBoolean("terrain_hud", v).apply()

    // ---- Sound (EQ + effects)
    fun soundSettings() = SoundSettings().also { t ->
        t.enabled = sp.getBoolean("eq_on", false)
        t.bands = sp.getInt("eq_bands", 16).let { if (it in setOf(8, 16, 32, 64)) it else 16 }
        sp.getString("eq_gains_${t.bands}", null)?.split(",")?.forEachIndexed { i, v -> if (i < 64) t.gains[i] = v.toFloatOrNull() ?: 0f }
        t.preamp = sp.getFloat("eq_preamp", 0f)
        t.compEnabled = sp.getBoolean("eq_comp", false)
        t.compThreshold = sp.getFloat("eq_comp_thr", -18f)
        t.compRatio = sp.getFloat("eq_comp_ratio", 3f)
        t.compAttack = sp.getFloat("eq_comp_att", 10f)
        t.compRelease = sp.getFloat("eq_comp_rel", 120f)
        t.compKnee = sp.getFloat("eq_comp_knee", 6f)
        t.compMakeup = sp.getFloat("eq_comp_makeup", 0f)
        t.limiterEnabled = sp.getBoolean("eq_lim", true)
        t.limiterThreshold = sp.getFloat("eq_lim_thr", -1f)
        t.bass = sp.getFloat("eq_bass", 0f)
        t.width = sp.getFloat("eq_width", 0f)
        t.loudness = sp.getFloat("eq_loud", 0f)
        t.reverb = sp.getInt("eq_reverb", 0)
        t.global = sp.getBoolean("eq_global", false)
    }
    fun putSound(edit: SharedPreferences.Editor.() -> Unit) = sp.edit().apply(edit).apply()
    fun setGains(bands: Int, gains: FloatArray) =
        sp.edit().putString("eq_gains_$bands", gains.take(bands).joinToString(",")).apply()

    // ---- generic float store for the many theme knobs
    fun f(key: String, def: Float) = sp.getFloat(key, def)
    fun setF(key: String, v: Float) = sp.edit().putFloat(key, v).apply()
    fun b(key: String, def: Boolean) = sp.getBoolean(key, def)
    fun setB(key: String, v: Boolean) = sp.edit().putBoolean(key, v).apply()

    var diagnostics: Boolean
        get() = sp.getBoolean("diag", false)
        set(v) = sp.edit().putBoolean("diag", v).apply()

    // ---- Liquid obsidian
    fun obs(key: String, def: Float) = sp.getFloat("obs_$key", def)
    fun setObs(key: String, v: Float) = sp.edit().putFloat("obs_$key", v).apply()

    fun listen(l: SharedPreferences.OnSharedPreferenceChangeListener) =
        sp.registerOnSharedPreferenceChangeListener(l)

    fun unlisten(l: SharedPreferences.OnSharedPreferenceChangeListener) =
        sp.unregisterOnSharedPreferenceChangeListener(l)

    companion object {
        const val MIN_OPACITY = 0f
        const val MAX_OPACITY = 0.8f
        private const val K_MODE = "mode"
        private const val K_STYLE = "style"
        private const val K_OPACITY = "opacity"
        private const val K_SIZE = "size"
        private const val K_COLOR = "color"
    }
}
