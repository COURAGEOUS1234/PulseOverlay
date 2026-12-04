package com.pulse.overlay

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast

/**
 * Settings + start/stop with a live preview driven by a synthetic groove ([DemoSignal]).
 * Built in code so the project needs no resources or libraries.
 */
class MainActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var status: TextView
    private lateinit var preview: OverlayView
    private lateinit var previewProcessor: SpectrumProcessor
    private lateinit var demo: DemoSignal
    private val styleChips = mutableListOf<TextView>()
    private lateinit var obsidianCard: View
    private lateinit var saltCard: View
    private lateinit var barsCard: View
    private lateinit var terrainCard: View
    private lateinit var barCountLabel: TextView
    private lateinit var matterCard: View
    private lateinit var streaksCard: View
    private lateinit var turingCard: View
    private lateinit var labyrinthCard: View
    private lateinit var doodleCard: View
    private lateinit var tikiCard: View
    private lateinit var crowdCard: View
    private lateinit var chromeCard: View
    private lateinit var contourCard: View
    private lateinit var melodyCard: View
    private lateinit var melodyLayerCard: View
    private lateinit var shapesCard: View
    private lateinit var snowCard: View
    private lateinit var eqView: EqCurveView
    private lateinit var eqStatus: TextView
    private val bandChips = mutableListOf<TextView>()
    private val tabChips = mutableListOf<TextView>()
    private val tabs = mutableListOf<View>()
    private val statusTick = object : Runnable {
        override fun run() {
            if (::eqStatus.isInitialized) eqStatus.text = "Status: " +
                (if (VisualizerService.running) SoundEngine.lastStatus else "start Pulse to apply the EQ")
            window.decorView.postDelayed(this, 1000)
        }
    }
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> applyPreview() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        window.statusBarColor = BG
        window.navigationBarColor = BG
        setContentView(buildUi())
        prefs.listen(prefListener)
        applyPreview()
        if (intent?.action == ACTION_QUICK_START) start()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == ACTION_QUICK_START) start()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        demo.start()
        window.decorView.post(statusTick)
    }

    override fun onPause() {
        demo.stop()
        window.decorView.removeCallbacks(statusTick)
        super.onPause()
    }

    override fun onDestroy() {
        prefs.unlisten(prefListener)
        super.onDestroy()
    }

    private fun refreshStatus() {
        status.text = if (VisualizerService.running) "● Running" else "○ Stopped"
        status.setTextColor(if (VisualizerService.running) ACCENT else MUTED)
    }

    // ---- Start flow: overlay permission → RECORD_AUDIO → (capture consent) → service ----

    private fun start() {
        if (!Settings.canDrawOverlays(this)) {
            toast("Allow \"Display over other apps\", then come back and tap Start")
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            val perms = buildList {
                add(Manifest.permission.RECORD_AUDIO)
                if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            }
            requestPermissions(perms.toTypedArray(), REQ_PERMS)
            return
        }
        launchSource()
    }

    private fun launchSource() {
        when (prefs.mode) {
            SourceMode.AUTO, SourceMode.CAPTURE -> {
                val mpm = getSystemService(MediaProjectionManager::class.java)
                startActivityForResult(mpm.createScreenCaptureIntent(), REQ_PROJECTION)
            }
            SourceMode.GLOBAL_VISUALIZER -> {
                VisualizerService.startVisualizer(this)
                onStarted()
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_PERMS) return
        val idx = permissions.indexOf(Manifest.permission.RECORD_AUDIO)
        if (idx >= 0 && grantResults.getOrNull(idx) == PackageManager.PERMISSION_GRANTED) launchSource()
        else toast("Audio permission is required to read the music signal")
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PROJECTION) return
        if (resultCode == RESULT_OK && data != null) {
            VisualizerService.startCapture(this, resultCode, data)
            onStarted()
        } else {
            toast("Capture was declined")
        }
    }

    private fun onStarted() {
        status.text = "● Running"
        status.setTextColor(ACCENT)
        // Step aside so the overlay shows over other apps; delayed so the service reaches
        // startForeground() while we're still visible.
        window.decorView.postDelayed({ moveTaskToBack(true) }, 800)
    }

    // ---- preview ----

    private fun applyPreview() {
        preview.style = prefs.style
        preview.sizeFraction = (prefs.size * 1.6f).coerceAtMost(0.9f) // preview box is short
        preview.monochrome = prefs.colorMode == ColorMode.WHITE
        preview.albumPalette = if (prefs.colorMode == ColorMode.ALBUM_ART) DEMO_PALETTE else null
        preview.response = prefs.response
        preview.stereo = prefs.stereo
        preview.springiness = prefs.springiness
        preview.barCount = prefs.barCount
        preview.barThickness = prefs.barThickness
        preview.edgeWidthDp = prefs.edgeWidthDp
        preview.edgeSoftDp = prefs.edgeSoftDp
        preview.edgeBase = prefs.edgeBase
        preview.edgeSpin = prefs.edgeSpin
        preview.edgeTrigger = prefs.edgeTrigger
        preview.terrain.detail = prefs.terrainDetail
        preview.terrain.hud = prefs.terrainHud
        preview.applyThemeKnobs(prefs)
        preview.vizAlpha = prefs.opacity / Prefs.MAX_OPACITY; preview.snowAlpha = prefs.f("snow_vis", 1f); preview.fallPerSec = prefs.f("decay_fall", 0f)
        preview.glow = prefs.glow
        preview.edgeGlow = prefs.edgeGlow
        preview.sparkles = prefs.sparkles
        preview.bottomFade = prefs.bottomFade
        previewProcessor.balance = prefs.balance
        previewProcessor.decayPerSec = kotlin.math.max(1.2f + 5f * prefs.response, prefs.f("decay_fall", 0f))
        preview.salt.apply {
            grainPx = prefs.grainPx
            targetCount = (prefs.grainCount / 3).coerceAtLeast(SaltSim.MIN_GRAINS)
            bounciness = prefs.bounciness
            heaviness = prefs.heaviness
            sensitivity = prefs.sensitivity
        }
        preview.obsidianSettings.apply {
            height = prefs.obs("height", 1f); saturation = prefs.obs("sat", 1.1f); gloss = prefs.obs("gloss", 1f)
            rimWidth = prefs.obs("rim", 1f); droplets = prefs.obs("drops", 1f); nebula = prefs.obs("neb", 1f)
        }
        styleChips.forEachIndexed { i, chip -> styleChip(chip, VizStyle.entries[i] == prefs.style) }
        obsidianCard.visibility = if (prefs.style == VizStyle.OBSIDIAN) View.VISIBLE else View.GONE
        saltCard.visibility = if (prefs.style == VizStyle.SALT) View.VISIBLE else View.GONE
        barsCard.visibility = if (prefs.style in setOf(VizStyle.BARS, VizStyle.MIRROR, VizStyle.RING)) View.VISIBLE else View.GONE
        terrainCard.visibility = if (prefs.style == VizStyle.TERRAIN) View.VISIBLE else View.GONE
        matterCard.visibility = if (prefs.style == VizStyle.MATTER) View.VISIBLE else View.GONE
        streaksCard.visibility = if (prefs.style == VizStyle.STREAKS) View.VISIBLE else View.GONE
        shapesCard.visibility = if (prefs.style == VizStyle.SHAPES) View.VISIBLE else View.GONE
        turingCard.visibility = if (prefs.style == VizStyle.TURING) View.VISIBLE else View.GONE
        labyrinthCard.visibility = if (prefs.style == VizStyle.LABYRINTH) View.VISIBLE else View.GONE
        doodleCard.visibility = if (prefs.style == VizStyle.DOODLE) View.VISIBLE else View.GONE
        tikiCard.visibility = if (prefs.style == VizStyle.TIKI) View.VISIBLE else View.GONE
        crowdCard.visibility = if (prefs.style == VizStyle.CROWD) View.VISIBLE else View.GONE
        chromeCard.visibility = if (prefs.style == VizStyle.CHROME) View.VISIBLE else View.GONE
        contourCard.visibility = if (prefs.style == VizStyle.CONTOUR) View.VISIBLE else View.GONE
        melodyCard.visibility = if (prefs.style == VizStyle.MELODY) View.VISIBLE else View.GONE
        melodyLayerCard.visibility = if (prefs.style == VizStyle.MELODY) View.GONE else View.VISIBLE
        snowCard.visibility = View.VISIBLE
        barCountLabel.text = "Number of bars: ${prefs.barCount}"
    }

    // ---- UI ----

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(28), dp(16), dp(24))
            setBackgroundColor(BG)
        }

        // Title row
        val titleRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        titleRow.addView(TextView(this).apply {
            text = "Pulse"
            textSize = 30f
            setTextColor(Color.WHITE)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        })
        titleRow.addView(TextView(this).apply {
            text = "  v${BuildInfo.version(this@MainActivity)}"
            textSize = 13f
            setTextColor(MUTED)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        status = TextView(this).apply { textSize = 13f }
        titleRow.addView(status)
        root.addView(titleRow)

        // Live preview
        previewProcessor = SpectrumProcessor(bandCount = 128)
        preview = OverlayView(this, previewProcessor).apply { this.preview = true }
        demo = DemoSignal(previewProcessor)
        val previewBox = FrameLayout(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xFF1B1C24.toInt(), 0xFF0B0B0F.toInt()))
                .apply { cornerRadius = dp(20).toFloat() }
            clipToOutline = true
            addView(preview, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(TextView(this@MainActivity).apply {
                text = "Preview · demo beat"
                textSize = 11f
                setTextColor(MUTED)
                setPadding(dp(14), dp(10), 0, 0)
            })
        }
        root.addView(previewBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(230)).apply { topMargin = dp(14) })

        // Start / stop
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(14), 0, dp(4)) }
        buttons.addView(pill("Start", primary = true) { start() }, LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginEnd = dp(10) })
        buttons.addView(pill("Stop", primary = false) {
            VisualizerService.stop(this@MainActivity)
            refreshStatus()
        }, LinearLayout.LayoutParams(0, dp(52), 1f))
        root.addView(buttons)

        // Theme chips
        root.addView(sectionTitle("Theme"))
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        VizStyle.entries.forEach { st ->
            val chip = TextView(this).apply {
                text = st.label.substringBefore(" (")
                textSize = 14f
                setPadding(dp(16), dp(10), dp(16), dp(10))
                setOnClickListener { prefs.style = st }
            }
            styleChips += chip
            chips.addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) })
        }
        root.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) })

        // Colour
        root.addView(card("Colour") {
            addView(radioGroup(ColorMode.entries.map { it.label }, prefs.colorMode.ordinal) {
                prefs.colorMode = ColorMode.entries[it]
                if (ColorMode.entries[it] == ColorMode.ALBUM_ART) ensureNotificationAccess()
            })
        })

        // Look
        root.addView(card("Look") {
            addView(label("Visibility (0 = invisible)"))
            addView(slider(Prefs.MIN_OPACITY, Prefs.MAX_OPACITY, prefs.opacity) { prefs.opacity = it })
            addView(label("Ambient glow"))
            addView(slider(0f, 1.2f, prefs.glow) { prefs.glow = it })
            addView(label("Size"))
            addView(slider(0.1f, 0.7f, prefs.size) { prefs.size = it })
            fSlider(this, "Visualisation decay: how fast bars fall after a hit (0 = natural)", "decay_fall", 0f, 10f, 0f)
            addView(check("Stereo layout (bass centre, left/right channels to each side)", prefs.stereo) { prefs.stereo = it })
            addView(check("Hi-hat sparkles", prefs.sparkles) { prefs.sparkles = it })
            addView(check("Soft bottom edge", prefs.bottomFade) { prefs.bottomFade = it })
        })

        // Edge lighting
        root.addView(card("Edge lighting") {
            addView(label("Intensity (0 = off)"))
            addView(slider(0f, 1f, prefs.edgeGlow) { prefs.edgeGlow = it })
            addView(label("Thickness"))
            addView(slider(1f, 24f, prefs.edgeWidthDp) { prefs.edgeWidthDp = it })
            addView(label("Softness"))
            addView(slider(0f, 40f, prefs.edgeSoftDp) { prefs.edgeSoftDp = it })
            addView(label("Always-on glow while music plays"))
            addView(slider(0f, 1f, prefs.edgeBase) { prefs.edgeBase = it })
            addView(label("Colour spin around the border"))
            addView(slider(0f, 1f, prefs.edgeSpin) { prefs.edgeSpin = it })
            addView(label("Pulses on"))
            addView(radioGroup(EdgeTrigger.entries.map { it.label }, prefs.edgeTrigger.ordinal) { prefs.edgeTrigger = EdgeTrigger.entries[it] })
        })

        // Motion
        root.addView(card("Motion") {
            addView(label("Spring bounce: none ← → full"))
            addView(slider(0f, 1f, prefs.springiness) { prefs.springiness = it })
            addView(label("Response: smooth ← → tight to the beat"))
            addView(slider(0f, 1f, prefs.response) { prefs.response = it })
            addView(label("Frequency balance: natural ← → even"))
            addView(slider(0f, 1f, prefs.balance) { prefs.balance = it })
            addView(label("Sync delay 0–500 ms (raise if visuals run ahead of the sound)"))
            addView(slider(0f, 500f, prefs.syncDelayMs.toFloat()) { prefs.syncDelayMs = it.toInt() })
        })

        // Theme-specific
        obsidianCard = card("Liquid obsidian") {
            obsSlider(this, "Height", "height", 0.3f, 3f, 1f)
            obsSlider(this, "Colour saturation", "sat", 0f, 2f, 1.1f)
            obsSlider(this, "Gloss / reflections", "gloss", 0f, 2f, 1f)
            obsSlider(this, "Rim width", "rim", 0.4f, 2.5f, 1f)
            obsSlider(this, "Droplets", "drops", 0f, 2f, 1f)
            obsSlider(this, "Nebula inside the liquid", "neb", 0f, 2f, 1f)
            obsSlider(this, "Viscosity (runny ← → thick)", "visc", 0.5f, 2f, 1f)
            obsSlider(this, "Pool thickness", "thick", 0.3f, 3f, 1f)
            obsSlider(this, "Wobble", "wob", 0f, 3f, 1f)
            obsSlider(this, "Droplet size", "dsize", 0.6f, 2.5f, 1f)
            obsSlider(this, "Gravity", "grav", 0.3f, 2.5f, 1f)
            obsSlider(this, "Teardrop stretch", "str", 0f, 3f, 1f)
            obsSlider(this, "Flow speed", "flow", 0f, 3f, 1f)
            obsSlider(this, "Bulges across the pool", "blobs", 8f, 40f, 16f)
        }
        root.addView(obsidianCard)
        saltCard = card("Salt on a speaker") {
            addView(label("Grain size (1–8 px)"))
            addView(slider(1f, 8f, prefs.grainPx) { prefs.grainPx = it })
            addView(label("Grain count (4k–30k)"))
            addView(slider(SaltSim.MIN_GRAINS.toFloat(), SaltSim.MAX_GRAINS.toFloat(), prefs.grainCount.toFloat()) { prefs.grainCount = it.toInt() })
            addView(label("Bounciness"))
            addView(slider(0.1f, 0.8f, prefs.bounciness) { prefs.bounciness = it })
            addView(label("Heaviness"))
            addView(slider(0.4f, 2f, prefs.heaviness) { prefs.heaviness = it })
            addView(label("Sensitivity"))
            addView(slider(0.3f, 3f, prefs.sensitivity) { prefs.sensitivity = it })
        }
        root.addView(saltCard)
        barsCard = card("Bars") {
            barCountLabel = label("Number of bars: ${prefs.barCount}")
            addView(barCountLabel)
            addView(logSlider(10f, 5000f, prefs.barCount.toFloat()) { prefs.barCount = it.toInt() })
            addView(label("Bar thickness (share of each slot)"))
            addView(slider(0.05f, 1f, prefs.barThickness) { prefs.barThickness = it })
        }
        root.addView(barsCard)
        terrainCard = card("Spectral terrain") {
            addView(label("Detail (points)"))
            addView(slider(0.5f, 1.8f, prefs.terrainDetail) { prefs.terrainDetail = it })
            addView(check("HUD readouts (level, peak Hz, BPM, charts)", prefs.terrainHud) { prefs.terrainHud = it })
        }
        root.addView(terrainCard)
        matterCard = card("Morphing matter") {
            fSlider(this, "Blob count", "m_blobs", 6f, 40f, 18f)
            fSlider(this, "Blob size", "m_size", 0.4f, 2.5f, 1f)
            fSlider(this, "Gooeyness (how readily blobs fuse)", "m_goo", 0.5f, 2f, 1f)
            fSlider(this, "Flow speed", "m_flow", 0f, 3f, 1f)
            fSlider(this, "Wobble", "m_wob", 0f, 3f, 1f)
            fSlider(this, "Holes (amount)", "m_pores", 0f, 60f, 28f)
            fSlider(this, "Hole size", "m_psize", 0.4f, 2.5f, 1f)
            fSlider(this, "Rim paleness", "m_rim", 0f, 1f, 0.6f)
            fSlider(this, "Base height", "m_floor", 0f, 3f, 1f)
        }
        root.addView(matterCard)
        streaksCard = card("Streaks") {
            fSlider(this, "Number of strands", "st_count2", 3f, 120f, 60f)
            fSlider(this, "Strand thickness", "st_thick2", 0.3f, 12f, 0.8f)
            fSlider(this, "Strand separation: none ← → high", "st_sep", 0f, 4f, 1.6f)
            fSlider(this, "Separation gradient: even ← → concentrated at the back", "st_curve", 0.3f, 3f, 1f)
            fSlider(this, "Peak strand height", "st_peak", 0.05f, 0.9f, 0.35f)
            fSlider(this, "Height response to the sound", "st_amp", 0.2f, 2.5f, 1f)
            fSlider(this, "Responsiveness", "st_resp", 0f, 1f, 0.7f)
            fSlider(this, "Flow / pulse speed", "st_flow", 0f, 3f, 1f)
            fSlider(this, "Glow threshold", "st_thr2", 0f, 0.9f, 0.2f)
            fSlider(this, "Glow when quiet", "st_base2", 0f, 1f, 0.18f)
            fSlider(this, "Running highlights", "st_hl", 0f, 2f, 1f)
            fSlider(this, "Lift off the bottom", "st_lift", 0f, 0.6f, 0.15f)
            fSlider(this, "Floor reflection", "st_refl", 0f, 1f, 0.5f)
            fSlider(this, "Depth skew (3D ribbon)", "st_skew", 0f, 2f, 0.5f)
        }
        root.addView(streaksCard)
        shapesCard = card("Shapes") {
            fSlider(this, "Pattern density", "sh_density", 0.5f, 2.5f, 1f)
            fSlider(this, "Shape size", "sh_size2", 16f, 120f, 40f)
            fSlider(this, "Line thickness", "sh_stroke", 1f, 18f, 6f)
            fSlider(this, "Pattern area (share of screen height)", "sh_area2", 0.15f, 1f, 0.5f)
            fSlider(this, "How high the sound reaches", "sh_height", 0.3f, 2.5f, 1f)
            fSlider(this, "Draw-on speed as the wave arrives", "sh_draw", 0.2f, 3f, 1f)
            fSlider(this, "Undraw speed as the wave recedes", "sh_fade", 0.2f, 3f, 1f)
            fSlider(this, "Throb on kicks", "sh_pulse", 0f, 2f, 0.4f)
            addView(pill("New pattern layout", primary = false) { prefs.setF("sh_seed", (prefs.f("sh_seed", 21f) + 1f)) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)).apply { topMargin = dp(10) })
        }
        root.addView(shapesCard)
        turingCard = reactionCard("Turing pattern", "tu", ReactionSettings.turing(), "Orange & black (the theme's own colours)")
        root.addView(turingCard)
        labyrinthCard = reactionCard("Labyrinth", "lb", ReactionSettings.labyrinth(), "Black & white (the theme's own colours)")
        root.addView(labyrinthCard)
        doodleCard = card("Doodle monsters") {
            val d = DoodleSettings()
            addView(check("Electric blue & greys (the theme's own colours)", prefs.b("dm_own", true)) { prefs.setB("dm_own", it) })
            fSlider(this, "Creature size", "dm_size", 28f, 140f, d.sizeDp)
            fSlider(this, "Crowding (loose … piled up)", "dm_crowd", 0.6f, 1.6f, d.crowding)
            fSlider(this, "Rows", "dm_rows", 1f, 3f, 2f)
            fSlider(this, "How high they pop with their band", "dm_rise", 0f, 2f, d.rise)
            fSlider(this, "Peek as soon as there's sound", "dm_peek", 0f, 1f, d.peek)
            fSlider(this, "Outline thickness", "dm_ink", 1f, 9f, d.inkDp)
            fSlider(this, "Squash & stretch", "dm_squash", 0f, 2.5f, d.squash)
            fSlider(this, "Jiggle on kicks", "dm_jig", 0f, 2f, d.jiggle)
            fSlider(this, "Hand-drawn line boil", "dm_boil", 0f, 2f, d.boil)
            fSlider(this, "Blink on hi-hats", "dm_blink", 0f, 3f, d.blink)
            fSlider(this, "Eyes follow the loudest part", "dm_eyes", 0f, 1f, d.eyes)
            fSlider(this, "Mouths sing along", "dm_sing", 0f, 2f, d.sing)
            fSlider(this, "Share of accent-coloured creatures", "dm_blue", 0f, 1f, d.blueAmount)
            fSlider(this, "Detail (drips, hatching, spots, shine)", "dm_detail", 0f, 1.5f, d.detail)
            fSlider(this, "Back-row brightness", "dm_back", 0.2f, 1f, d.backShade)
            fSlider(this, "Bass creatures: extra size", "dm_bboost", 0f, 1.5f, d.bassBoost)
            fSlider(this, "Bass creatures: how wide the bass zone is", "dm_bzone", 0.05f, 0.6f, d.bassZone)
            fSlider(this, "Bass creatures: meanness (horns, glare, fangs)", "dm_mean", 0f, 1.5f, d.mean)
            addView(pill("New monsters", primary = false) { prefs.setF("dm_seed", prefs.f("dm_seed", 5f) + 1f) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)).apply { topMargin = dp(10) })
        }
        root.addView(doodleCard)
        tikiCard = card("Tiki modern") {
            val d = TikiSettings()
            addView(check("Own colours (teak, jade, cream). Off = follow the colour mode, e.g. album art", prefs.b("tk_own", d.ownColours)) { prefs.setB("tk_own", it) })
            fSlider(this, "Number of totems", "tk_n", 2f, 8f, d.totems)
            fSlider(this, "Motifs per totem", "tk_stack", 3f, 7f, d.stack)
            fSlider(this, "Totem height (share of screen)", "tk_h", 0.2f, 0.95f, d.heightFrac)
            fSlider(this, "How far totems climb with their band", "tk_rise", 0f, 2f, d.rise)
            fSlider(this, "Peek as soon as there's sound", "tk_peek", 0f, 1f, d.peek)
            fSlider(this, "Cream wood panel behind totems", "tk_panel", 0f, 1f, d.panel)
            fSlider(this, "Wood grain", "tk_grain", 0f, 2f, d.grain)
            fSlider(this, "Colour slabs spilling out (amount)", "tk_slabs", 0f, 3f, d.slabs)
            fSlider(this, "Slabs stretch with the bass", "tk_reach", 0f, 2f, d.slabReach)
            fSlider(this, "Dot-on-stick rods", "tk_rods", 0f, 3f, d.rods)
            fSlider(this, "Mask mouths sing along", "tk_sing", 0f, 2f, d.sing)
            fSlider(this, "Mask eyes blink on hi-hats", "tk_blink", 0f, 1f, d.blink)
            fSlider(this, "Crescent columns light up with the band", "tk_meter", 0f, 2f, d.meters)
            fSlider(this, "Suns swell on kicks", "tk_sun", 0f, 2f, d.sunPulse)
            fSlider(this, "Suns turn, diamonds flip", "tk_spin", 0f, 2f, d.spin)
            fSlider(this, "Fish swim and wag", "tk_swim", 0f, 2f, d.swim)
            fSlider(this, "Checkers shuffle on hi-hats", "tk_check", 0f, 1f, d.checkers)
            fSlider(this, "Birds bob, totems bump on kicks", "tk_bob", 0f, 2f, d.bob)
            fSlider(this, "Hand-cut wobble", "tk_tilt", 0f, 2f, d.tilt)
            addView(check("Arrow on top", prefs.b("tk_arrow", d.arrows)) { prefs.setB("tk_arrow", it) })
            addView(pill("New arrangement", primary = false) { prefs.setF("tk_seed", prefs.f("tk_seed", 7f) + 1f) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)).apply { topMargin = dp(10) })
        }
        root.addView(tikiCard)
        crowdCard = card("Ink crowd") {
            val d = CrowdSettings()
            fSlider(this, "Face size (front row)", "cr_size", 28f, 140f, d.sizeDp)
            fSlider(this, "Crowd height (share of screen)", "cr_area", 0.1f, 1f, d.area)
            fSlider(this, "Depth (smaller toward the back)", "cr_depth", 0.75f, 1f, d.depth)
            fSlider(this, "Packing", "cr_pack", 0.6f, 1.8f, d.packing)
            fSlider(this, "Outline thickness", "cr_ink", 1f, 7f, d.inkDp)
            fSlider(this, "Darkness where it's quiet (0 = black)", "cr_dim", 0f, 1f, d.dim)
            fSlider(this, "Music spotlight strength", "cr_spot", 0f, 2f, d.spotlight)
            fSlider(this, "Faces lift with their band", "cr_bob", 0f, 0.6f, d.bob)
            fSlider(this, "Nod on kicks", "cr_nod", 0f, 2f, d.nod)
            fSlider(this, "Mouths sing along", "cr_sing", 0f, 2f, d.sing)
            fSlider(this, "Eyes follow the loudest part", "cr_eyes", 0f, 1f, d.eyes)
            fSlider(this, "Blink on hi-hats", "cr_blink", 0f, 3f, d.blink)
            fSlider(this, "Hats, hair & shades", "cr_acc", 0f, 1f, d.accessories)
            fSlider(this, "Colour tint (Rainbow / Album modes)", "cr_tint", 0f, 1f, d.tint)
            fSlider(this, "Bass faces: extra size", "cr_bboost", 0f, 1.2f, d.bassBoost)
            fSlider(this, "Bass faces: how wide the bass zone is", "cr_bzone", 0.05f, 0.6f, d.bassZone)
            fSlider(this, "Bass faces scowl (0 = off)", "cr_mean", 0f, 1f, d.mean)
            addView(pill("New crowd", primary = false) { prefs.setF("cr_seed", prefs.f("cr_seed", 11f) + 1f) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)).apply { topMargin = dp(10) })
        }
        root.addView(crowdCard)
        chromeCard = card("Liquid chrome") {
            val d = ChromeSettings()
            addView(check("Pink & orange film (the theme's own colours)", prefs.b("ch_own", true)) { prefs.setB("ch_own", it) })
            addView(check("Along the bottom (drips rise) — off = hangs from the top", prefs.b("ch_bottom", true)) { prefs.setB("ch_bottom", it) })
            fSlider(this, "Shimmer (fine moving ripples)", "ch_shim", 0f, 2f, d.shimmer)
            fSlider(this, "Shimmer size (fine glitter … slow swells)", "ch_shimsz", 0.3f, 4f, d.shimmerScale)
            fSlider(this, "Shimmer speed", "ch_shimsp", 0f, 3f, d.shimmerSpeed)
            fSlider(this, "Highlight sharpness", "ch_sharp", 0.3f, 3f, d.sharpness)
            fSlider(this, "Reflection detail (extra window strips)", "ch_detail", 0f, 2f, d.detail)
            fSlider(this, "Light direction (degrees)", "ch_light", -180f, 180f, d.lightDeg)
            fSlider(this, "Glass roundness / thickness", "ch_round", 0.4f, 2f, d.roundness)
            fSlider(this, "Number of drips", "ch_drips", 4f, 30f, 12f)
            fSlider(this, "Drip thickness", "ch_width", 0.5f, 2f, d.dripWidth)
            fSlider(this, "How far drips run with their band", "ch_reach", 0.2f, 2.5f, d.reach)
            fSlider(this, "Sheet thickness along the top", "ch_mass", 0.2f, 3f, d.mass)
            fSlider(this, "Sheet sags over loud bands", "ch_sag", 0f, 2.5f, d.sag)
            fSlider(this, "Viscosity (runny … syrupy)", "ch_visc", 0.3f, 2.5f, d.viscosity)
            fSlider(this, "Drops breaking off on kicks", "ch_drops", 0f, 3f, d.drops)
            fSlider(this, "Gravity", "ch_grav", 0.2f, 3f, d.gravity)
            fSlider(this, "Body (crystal clear … liquid metal)", "ch_clar", 0f, 1f, d.clarity)
            fSlider(this, "Studio reflections", "ch_refl", 0f, 2f, d.reflections)
            fSlider(this, "Sharp highlights", "ch_spec", 0f, 2f, d.highlights)
            fSlider(this, "Iridescent film", "ch_irid", 0f, 2f, d.iridescence)
            fSlider(this, "Film colour shift", "ch_ishift", 0f, 1f, d.iridShift)
            fSlider(this, "Sheet undulation", "ch_roll", 0f, 2f, d.roll)
            fSlider(this, "Dark glass edges", "ch_edge", 0f, 1.5f, d.edgeDark)
            fSlider(this, "Shadow on the screen behind", "ch_shadow", 0f, 1.5f, d.shadow)
        }
        root.addView(chromeCard)
        contourCard = card("Contour lines") {
            val d = ContourSettings()
            addView(check("Grey, blue & black (the theme's own colours)", prefs.b("ct_own", true)) { prefs.setB("ct_own", it) })
            fSlider(this, "Line density", "ct_lines", 30f, 260f, d.lines)
            fSlider(this, "Line thickness", "ct_lw", 0.4f, 3f, d.lineWeight)
            fSlider(this, "Feature size (fine … broad)", "ct_scale", 0.4f, 3f, d.scale)
            fSlider(this, "Marbling (how much it swirls)", "ct_warp", 0f, 4f, d.warp)
            fSlider(this, "Drift speed while music plays", "ct_flow", 0f, 3f, d.flow)
            fSlider(this, "Loud bands sink into blue, then black", "ct_depth", 0f, 2f, d.depth)
            fSlider(this, "Area (share of screen height)", "ct_area", 0.1f, 1f, d.area)
            fSlider(this, "How high the music lifts it", "ct_reach", 0.2f, 2.5f, d.reach)
            fSlider(this, "Organic top edge", "ct_edge", 0f, 2f, d.edge)
            fSlider(this, "Terraced shading", "ct_terr", 0f, 2f, d.terrace)
            fSlider(this, "Glowing zone edges", "ct_glow", 0f, 1.5f, d.glow)
            fSlider(this, "Detail (finer = heavier on the phone)", "ct_cell", 2f, 6f, d.cellDp)
        }
        root.addView(contourCard)
        melodyCard = card("Melody line") {
            val d = MelodySettings()
            addView(label("Follows the melody in the full mix: a lead line (clear in vocal-led music), a bass line, and a 12-note strip that keeps working in dense music where no single line stands out."))
            addView(label("Which part of the music to follow"))
            addView(choiceRow("ml_range", 0, listOf("Vocals & lead", "High lead / synths", "Low (baritone, guitar)")))
            fSlider(this, "Sensitivity (only clear notes … uncertain ones too)", "ml_sens", 0f, 1f, d.sensitivity)
            fSlider(this, "Glide (jump between notes … slow glide)", "ml_glide", 0f, 1f, d.glide)
            addView(check("Snap to exact notes", prefs.b("ml_snap", false)) { prefs.setB("ml_snap", it) })
            fSlider(this, "Trail length (seconds)", "ml_trail", 1f, 12f, d.trail)
            addView(check("Fit height to the melody's range (off = fixed C3…C6)", prefs.b("ml_auto", true)) { prefs.setB("ml_auto", it) })
            fSlider(this, "Line thickness", "ml_thick", 1f, 10f, d.thicknessDp)
            fSlider(this, "Glow", "ml_glow", 0f, 2f, d.glow)
            addView(label("Colours"))
            addView(choiceRow("ml_col", 0, listOf("Each note its own colour", "Palette / album art", "White")))
            addView(check("Bass line", prefs.b("ml_bass", true)) { prefs.setB("ml_bass", it) })
            addView(check("Note names", prefs.b("ml_names", true)) { prefs.setB("ml_names", it) })
            addView(check("12-note strip", prefs.b("ml_chroma", true)) { prefs.setB("ml_chroma", it) })
            addView(check("Stave guide lines", prefs.b("ml_guides", true)) { prefs.setB("ml_guides", it) })
            fSlider(this, "Area (share of screen height)", "ml_area", 0.1f, 1f, d.area)
        }
        root.addView(melodyCard)
        melodyLayerCard = card("Melody over any theme") {
            val d = MelodySettings()
            addView(check("Show the melody line over the current theme", prefs.b("ml_layer", false)) { prefs.setB("ml_layer", it) })
            addView(label("Position"))
            addView(choiceRow("ml_lpos", 0, listOf("Bottom", "Middle", "Top")))
            fSlider(this, "Layer height", "ml_lh", 0.1f, 0.8f, d.layerHeight)
            fSlider(this, "Layer opacity", "ml_lop", 0.1f, 1f, d.layerOpacity)
            fSlider(this, "Theme colours follow the melody (0 = off)", "ml_tint", 0f, 1f, d.tint)
            addView(label("The line's look (thickness, colours, names…) comes from the Melody line settings, shown when that theme is selected."))
        }
        root.addView(melodyLayerCard)
        snowCard = card("Snow off the peaks") {
            addView(check("Snow particles", prefs.b("snow_on", true)) { prefs.setB("snow_on", it) })
            fSlider(this, "Snow visibility (independent of the theme's)", "snow_vis", 0f, 1f, 1f)
            fSlider(this, "Amount", "snow_amt", 0f, 4f, 1f)
            fSlider(this, "Flake size", "snow_size", 0.5f, 4f, 1.3f)
            fSlider(this, "Rise speed", "snow_rise", 0.2f, 3f, 1f)
            fSlider(this, "Sway (grows with intensity)", "snow_sway", 0f, 3f, 1f)
            fSlider(this, "Fade height", "snow_fade", 40f, 600f, 160f)
        }
        root.addView(snowCard)

        // Behaviour & permissions
        root.addView(card("Behaviour") {
            tag = "behaviour"
            addView(label("Audio source"))
            addView(radioGroup(SourceMode.entries.map { it.label }, prefs.mode.ordinal) {
                prefs.mode = SourceMode.entries[it]
                if (VisualizerService.running) toast("Stop and Start to switch source")
            })
            addView(pill("Hide over apps… (${prefs.hiddenApps.size})", primary = false) { pickHiddenApps() },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)).apply { topMargin = dp(12) })
            addView(pill("Instant pause detection & album colours", primary = false) { ensureNotificationAccess() },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)).apply { topMargin = dp(8) })
            addView(check("Show diagnostics on the overlay", prefs.diagnostics) { prefs.diagnostics = it })
        })

        root.addView(TextView(this).apply {
            tag = "footer"
            textSize = 12f
            setTextColor(MUTED)
            setPadding(dp(4), dp(16), dp(4), 0)
            text = "Quick Settings: add the “Pulse” tile for one-tap start/stop. The notification has Next theme.\n\n" +
                "Touches pass through the overlay. Apps that block audio capture show nothing in Playback capture mode; " +
                "try Global Visualizer for those. Liquid glass blurs what's behind it only in Playback capture mode on " +
                "Android 12+ with the entire screen shared (a low-res live copy kept in memory, never saved)."
        })
        val startIdx = root.indexOfChild(buttons) + 1
        val moving = (startIdx until root.childCount).map { root.getChildAt(it) }
        moving.forEach { root.removeView(it) }
        val visualsTab = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val behaviourTab = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        moving.forEach { v -> if (v.tag == "behaviour" || v.tag == "footer") behaviourTab.addView(v) else visualsTab.addView(v) }
        val soundTab = buildSoundTab()
        tabs += listOf(visualsTab, soundTab, behaviourTab, buildStandbyTab())
        val tabBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(10), 0, 0) }
        listOf("Visuals", "Sound EQ", "Behaviour", "Always-on").forEachIndexed { i, t ->
            val chip = TextView(this).apply {
                text = t; textSize = 15f; gravity = Gravity.CENTER
                setPadding(dp(12), dp(10), dp(12), dp(10))
                setOnClickListener { selectTab(i) }
            }
            tabChips += chip
            tabBar.addView(chip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = if (i < 3) dp(6) else 0 })
        }
        root.addView(tabBar)
        tabs.forEach { root.addView(it) }
        selectTab(0)
        return ScrollView(this).apply { setBackgroundColor(BG); addView(root) }
    }

    private fun selectTab(i: Int) {
        tabs.forEachIndexed { k, v -> v.visibility = if (k == i) View.VISIBLE else View.GONE }
        tabChips.forEachIndexed { k, c -> styleChip(c, k == i) }
    }

    // ---- Always-on (standby) tab ----

    /** A horizontally scrolling row of choice chips bound to a float pref holding the chosen index. */
    private fun choiceRow(key: String, def: Int, options: List<String>, offset: Int = 0): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, dp(10)) }
        val chips = ArrayList<TextView>()
        fun refresh() { val cur = prefs.f(key, def.toFloat()).toInt() + offset; chips.forEachIndexed { k, c -> styleChip(c, k == cur) } }
        options.forEachIndexed { i, t ->
            val chip = TextView(this).apply {
                text = t; textSize = 13f; gravity = Gravity.CENTER; setPadding(dp(14), dp(8), dp(14), dp(8))
                setOnClickListener { prefs.setF(key, (i - offset).toFloat()); refresh() }
            }
            chips += chip
            row.addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) })
        }
        refresh()
        return HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }
    }

    private fun buildStandbyTab(): LinearLayout {
        val tab = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        tab.addView(card("Always-on display") {
            addView(label("Android doesn't let apps draw while the screen is truly off. Pulse wakes it into a black, " +
                "very dim standby screen over the lock screen. On your OLED display black pixels stay off, so it " +
                "looks like an always-on display, but it uses more battery than Samsung's own AOD. " +
                "Double-tap or press power to close it. Pulse must be running to show live audio."))
            addView(pill("Preview standby now", primary = true) {
                startActivity(Intent(this@MainActivity, StandbyActivity::class.java))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(12) })
            addView(label("Show standby when the screen turns off"))
            addView(choiceRow("sb_auto", 0, listOf("Never", "While music plays", "While charging", "Always")))
            fSlider(this, "Close standby after (minutes, far right = never)", "sb_timeout", 1f, 120f, 30f)
            addView(check("Close when the music has stopped for 90 s", prefs.b("sb_close_silent", true)) { prefs.setB("sb_close_silent", it) })
            fSlider(this, "Brightness", "sb_bright", 0.01f, 1f, 0.12f)
            addView(check("Burn-in protection (shift a few pixels every minute)", prefs.b("sb_shift", true)) { prefs.setB("sb_shift", it) })
            addView(pill("Also use as screensaver while charging…", primary = false) {
                try { startActivity(Intent(Settings.ACTION_DREAM_SETTINGS)) } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "Open Settings → Display → Screen saver and pick Pulse standby", Toast.LENGTH_LONG).show()
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)).apply { topMargin = dp(10) })
        })
        tab.addView(card("Lock screen") {
            addView(label("Android hides overlays while the phone is locked. With this on, waking a locked phone " +
                "opens Pulse's own lock screen: your wallpaper, the clock below, and the visualiser on top. " +
                "Swipe up or double-tap to bring up your PIN / fingerprint."))
            addView(check("Show Pulse on the lock screen", prefs.b("ls_on", false)) { prefs.setB("ls_on", it) })
            addView(check("Only while music is playing", prefs.b("ls_music", true)) { prefs.setB("ls_music", it) })
        })
        tab.addView(card("Standby visualiser") {
            addView(label("Theme"))
            addView(choiceRow("sb_theme", -1, listOf("Same as overlay") + VizStyle.entries.map { it.label }, offset = 1))
            fSlider(this, "Visualiser size", "sb_size", 0.1f, 0.8f, 0.35f)
            addView(check("Edge lighting on standby", prefs.b("sb_edge", false)) { prefs.setB("sb_edge", it) })
        })
        tab.addView(card("Clock") {
            addView(check("Show clock", prefs.b("sb_clock", true)) { prefs.setB("sb_clock", it) })
            addView(label("Clock style"))
            addView(choiceRow("sb_look", ClockLook.CRYSTAL.ordinal, listOf("Match the theme") + ClockLook.entries.map { it.label }, offset = 1))
            addView(label("Position"))
            addView(choiceRow("sb_pos", 0, listOf("Top", "Centre", "Upper third")))
            fSlider(this, "Clock size", "sb_csize", 40f, 160f, 84f)
            fSlider(this, "Clock breathes with the beat", "sb_pulse", 0f, 3f, 1f)
            addView(check("24-hour", prefs.b("sb_24h", android.text.format.DateFormat.is24HourFormat(this@MainActivity))) { prefs.setB("sb_24h", it) })
            addView(check("Seconds", prefs.b("sb_sec", false)) { prefs.setB("sb_sec", it) })
            addView(check("Date", prefs.b("sb_date", true)) { prefs.setB("sb_date", it) })
        })
        return tab
    }

    // ---- Sound EQ tab ----

    private fun buildSoundTab(): LinearLayout {
        val tab = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val st = prefs.soundSettings()
        tab.addView(card("Equaliser") {
            addView(check("EQ & effects on (applied while Pulse is running)", st.enabled) { on -> prefs.putSound { putBoolean("eq_on", on) } })
            eqStatus = label("Status: …")
            addView(eqStatus)
            val row = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(10), 0, dp(6)) }
            listOf(8, 16, 32, 64).forEach { n ->
                val chip = TextView(this@MainActivity).apply {
                    text = "$n"; textSize = 14f; gravity = Gravity.CENTER
                    setPadding(dp(14), dp(8), dp(14), dp(8))
                    setOnClickListener { setBands(n) }
                }
                bandChips += chip
                row.addView(chip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
            }
            addView(TextView(this@MainActivity).apply { text = "Bands"; textSize = 13f; setTextColor(MUTED) })
            addView(row)
            eqView = EqCurveView(this@MainActivity, ACCENT) { g -> prefs.setGains(eqView.bands, g); selectBand(eqView.selected) }
            addView(eqView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(220)))
            val presets = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
            SoundEngine.PRESETS.forEach { (name, fn) ->
                presets.addView(TextView(this@MainActivity).apply {
                    text = name; textSize = 13f; setTextColor(Color.WHITE)
                    setPadding(dp(14), dp(8), dp(14), dp(8))
                    background = GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(CARD_2) }
                    setOnClickListener {
                        val n = eqView.bands
                        for (b in 0 until n) eqView.gains[b] = fn(b / (n - 1f)).coerceIn(-12f, 12f)
                        eqView.invalidate()
                        prefs.setGains(n, eqView.gains)
                    }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) })
            }
            addView(HorizontalScrollView(this@MainActivity).apply { isHorizontalScrollBarEnabled = false; setPadding(0, dp(10), 0, 0); addView(presets) })
            // Individual band: pick with ◀ ▶ (or tap the curve), then set it exactly.
            val bandRow = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(12), 0, 0) }
            bandRow.addView(pill("◀", primary = false) { selectBand(selBand - 1) }, LinearLayout.LayoutParams(dp(52), dp(40)))
            bandLabel = TextView(this@MainActivity).apply { textSize = 14f; setTextColor(Color.WHITE); gravity = Gravity.CENTER }
            bandRow.addView(bandLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            bandRow.addView(pill("▶", primary = false) { selectBand(selBand + 1) }, LinearLayout.LayoutParams(dp(52), dp(40)))
            addView(bandRow)
            bandSlider = slider(-12f, 12f, 0f) { v -> setBandGain(v) }
            addView(bandSlider)
            val fine = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
            fine.addView(pill("−0.5 dB", primary = false) { setBandGain(eqView.gains[selBand] - 0.5f, moveSlider = true) }, LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(8) })
            fine.addView(pill("0 dB", primary = false) { setBandGain(0f, moveSlider = true) }, LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(8) })
            fine.addView(pill("+0.5 dB", primary = false) { setBandGain(eqView.gains[selBand] + 0.5f, moveSlider = true) }, LinearLayout.LayoutParams(0, dp(40), 1f))
            addView(fine)
            addView(pill("Reset EQ (all bands + preamp to 0)", primary = false) {
                eqView.gains.fill(0f); eqView.invalidate()
                prefs.setGains(eqView.bands, eqView.gains)
                prefs.putSound { putFloat("eq_preamp", 0f) }
                preampSlider.progress = 50
                selectBand(selBand)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)).apply { topMargin = dp(10) })
            addView(label("Preamp (dB)"))
            preampSlider = slider(-12f, 12f, st.preamp) { v -> prefs.putSound { putFloat("eq_preamp", v) } }
            addView(preampSlider)
        })
        tab.addView(card("Effects") {
            addView(label("Bass boost"))
            addView(slider(0f, 1f, st.bass) { v -> prefs.putSound { putFloat("eq_bass", v) } })
            addView(label("Stereo width (virtualizer)"))
            addView(slider(0f, 1f, st.width) { v -> prefs.putSound { putFloat("eq_width", v) } })
            addView(label("Loudness enhancer (dB)"))
            addView(slider(0f, 12f, st.loudness) { v -> prefs.putSound { putFloat("eq_loud", v) } })
            addView(label("Reverb"))
            addView(radioGroup(listOf("Off", "Small room", "Medium room", "Large room", "Medium hall", "Large hall", "Plate"), st.reverb) { i ->
                prefs.putSound { putInt("eq_reverb", i) }
            })
        })
        tab.addView(card("Compressor") {
            addView(check("Compressor on", st.compEnabled) { on -> prefs.putSound { putBoolean("eq_comp", on) } })
            addView(label("Threshold (dBFS)")); addView(slider(-60f, 0f, st.compThreshold) { v -> prefs.putSound { putFloat("eq_comp_thr", v) } })
            addView(label("Ratio (1:1 … 20:1)")); addView(slider(1f, 20f, st.compRatio) { v -> prefs.putSound { putFloat("eq_comp_ratio", v) } })
            addView(label("Attack (ms)")); addView(slider(0.1f, 200f, st.compAttack) { v -> prefs.putSound { putFloat("eq_comp_att", v) } })
            addView(label("Release (ms)")); addView(slider(10f, 1000f, st.compRelease) { v -> prefs.putSound { putFloat("eq_comp_rel", v) } })
            addView(label("Knee (dB)")); addView(slider(0f, 24f, st.compKnee) { v -> prefs.putSound { putFloat("eq_comp_knee", v) } })
            addView(label("Make-up gain (dB)")); addView(slider(0f, 24f, st.compMakeup) { v -> prefs.putSound { putFloat("eq_comp_makeup", v) } })
        })
        tab.addView(card("Limiter") {
            addView(check("Limiter on (protects against clipping)", st.limiterEnabled) { on -> prefs.putSound { putBoolean("eq_lim", on) } })
            addView(label("Ceiling (dBFS)")); addView(slider(-24f, 0f, st.limiterThreshold) { v -> prefs.putSound { putFloat("eq_lim_thr", v) } })
            addView(check("Also try system-wide (session 0): many phones refuse this", st.global) { on -> prefs.putSound { putBoolean("eq_global", on) } })
        })
        tab.addView(TextView(this).apply {
            textSize = 12f; setTextColor(MUTED); setPadding(dp(4), dp(16), dp(4), 0)
            text = "The EQ changes the real sound of apps that announce their audio to equaliser apps: YouTube Music, " +
                "Samsung Music, Amazon Music, most built-in players, and usually Spotify. If an app doesn't show up in " +
                "Status, open that app's own Equaliser setting once, or restart playback. Pulse must be running."
        })
        val bands = st.bands
        st.gains.copyInto(eqView.gains)
        eqView.bands = bands
        bandChips.forEachIndexed { i, c -> styleChip(c, listOf(8, 16, 32, 64)[i] == bands) }
        selectBand(0)
        return tab
    }

    private var selBand = 0
    private lateinit var bandLabel: TextView
    private lateinit var bandSlider: SeekBar
    private lateinit var preampSlider: SeekBar

    private fun bandHz(i: Int, n: Int) = 32f * Math.pow(16000.0 / 32.0, ((i + 0.5) / n)).toFloat()

    private fun selectBand(i: Int) {
        val n = eqView.bands
        selBand = (i + n) % n
        eqView.selected = selBand
        val hz = bandHz(selBand, n)
        val g = eqView.gains[selBand]
        bandLabel.text = "Band ${selBand + 1}/$n · ${if (hz >= 1000) "%.1f kHz".format(hz / 1000) else "%.0f Hz".format(hz)} · ${"%+.1f".format(g)} dB"
        bandSlider.progress = (((g + 12f) / 24f) * 100).toInt()
    }

    private fun setBandGain(v: Float, moveSlider: Boolean = false) {
        eqView.gains[selBand] = v.coerceIn(-12f, 12f)
        eqView.invalidate()
        prefs.setGains(eqView.bands, eqView.gains)
        if (moveSlider) selectBand(selBand) else {
            val n = eqView.bands; val hz = bandHz(selBand, n)
            bandLabel.text = "Band ${selBand + 1}/$n · ${if (hz >= 1000) "%.1f kHz".format(hz / 1000) else "%.0f Hz".format(hz)} · ${"%+.1f".format(eqView.gains[selBand])} dB"
        }
    }

    private fun setBands(n: Int) {
        prefs.putSound { putInt("eq_bands", n) }
        val st = prefs.soundSettings()
        eqView.gains.fill(0f)
        st.gains.copyInto(eqView.gains)
        eqView.bands = n
        bandChips.forEachIndexed { i, c -> styleChip(c, listOf(8, 16, 32, 64)[i] == n) }
        selectBand(0)
    }

    // ---- per-app rules ----

    private fun pickHiddenApps() {
        if (!ForegroundApp.hasAccess(this)) {
            toast("Allow Usage access for Pulse Overlay so it can tell which app is on screen")
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            return
        }
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = packageManager.queryIntentActivities(launcher, 0)
            .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
            .filter { it.first != packageName }
            .distinctBy { it.first }
            .sortedBy { it.second.lowercase() }
        val chosen = prefs.hiddenApps.toMutableSet()
        AlertDialog.Builder(this)
            .setTitle("Hide the visualiser over…")
            .setMultiChoiceItems(apps.map { it.second }.toTypedArray(), apps.map { it.first in chosen }.toBooleanArray()) { _, i, on ->
                if (on) chosen += apps[i].first else chosen -= apps[i].first
            }
            .setPositiveButton("Save") { _, _ ->
                prefs.hiddenApps = chosen
                toast("Hidden over ${chosen.size} app(s). Applies within a second.")
                recreate()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun ensureNotificationAccess() {
        if (MediaArtWatcher.isAccessGranted(this)) { toast("Already enabled"); return }
        toast("Turn on Pulse Overlay in the list. If it's greyed out: Settings → Apps → Pulse Overlay → ⋮ → Allow restricted settings, then try again.")
        startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }

    // ---- widgets ----

    /** Settings for the two reaction-diffusion themes (same engine, different defaults). */
    private fun reactionCard(title: String, k: String, d: ReactionSettings, ownLabel: String) = card(title) {
        addView(check(ownLabel, prefs.b("${k}_own", d.ownColours)) { prefs.setB("${k}_own", it) })
        addView(check("Swap pattern and ground colours", prefs.b("${k}_inv", d.invert)) { prefs.setB("${k}_inv", it) })
        fSlider(this, "Pattern scale (ultra fine … chunky; finer = heavier)", "${k}_cell", 1.2f, 8f, d.cellDp)
        fSlider(this, "Pattern density (sparse … ultra packed)", "${k}_dens", 0.5f, 10f, d.density)
        fSlider(this, "Character (dots … worms … maze)", "${k}_char", 0f, 1f, d.character)
        fSlider(this, "Line direction (vertical … free … horizontal)", "${k}_align", -1f, 1f, d.align)
        fSlider(this, "Line warp (bend & ripple with the music)", "${k}_warp", 0f, 2f, d.warp)
        fSlider(this, "Warp size (tight wobble … broad sway)", "${k}_wsize", 0.2f, 4f, d.warpSize)
        fSlider(this, "Warp speed", "${k}_wspeed", 0f, 3f, d.warpSpeed)
        fSlider(this, "Line weight", "${k}_line", 0f, 1f, d.lineWeight)
        fSlider(this, "Loud bands morph the pattern", "${k}_morph", 0f, 1f, d.morph)
        fSlider(this, "Growth speed while music plays", "${k}_evolve", 0f, 3f, d.evolve)
        fSlider(this, "Pattern area (share of screen height)", "${k}_area", 0.1f, 1f, d.area)
        fSlider(this, "How high the sound lifts it", "${k}_reach", 0.2f, 2.5f, d.reach)
        fSlider(this, "Organic top edge (follows the pattern)", "${k}_edge", 0f, 2f, d.edge)
        fSlider(this, "Edge sharpness (soft … printed)", "${k}_sharp", 0f, 1f, d.sharpness)
        fSlider(this, "Wet gloss", "${k}_gloss", 0f, 2f, d.gloss)
        fSlider(this, "Light direction (degrees)", "${k}_light", 0f, 360f, d.lightDeg)
        fSlider(this, "Shadow along the lines", "${k}_rim", 0f, 1f, d.rimShade)
        fSlider(this, "Foam cells on kicks", "${k}_bub", 0f, 3f, d.bubbles)
        fSlider(this, "Ground opacity (0 = lines only)", "${k}_ground", 0f, 1f, d.groundOpacity)
        fSlider(this, "Pattern opacity", "${k}_patop", 0f, 1f, d.patternOpacity)
    }

    private fun card(title: String, content: LinearLayout.() -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { setColor(CARD); cornerRadius = dp(18).toFloat() }
            setPadding(dp(16), dp(14), dp(16), dp(14))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(14) }
            addView(TextView(this@MainActivity).apply {
                text = title
                textSize = 16f
                setTextColor(Color.WHITE)
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setPadding(0, 0, 0, dp(4))
            })
            content()
        }

    private fun sectionTitle(t: String) = TextView(this).apply {
        text = t
        textSize = 16f
        setTextColor(Color.WHITE)
        setPadding(dp(4), dp(18), 0, dp(8))
    }

    private fun styleChip(chip: TextView, selected: Boolean) {
        chip.background = GradientDrawable().apply {
            cornerRadius = dp(22).toFloat()
            if (selected) setColor(ACCENT) else { setColor(CARD); setStroke(dp(1), 0x33FFFFFF) }
        }
        chip.setTextColor(if (selected) Color.BLACK else Color.WHITE)
    }

    private fun pill(text: String, primary: Boolean, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        textSize = 15f
        stateListAnimator = null
        setTextColor(if (primary) Color.BLACK else Color.WHITE)
        background = GradientDrawable().apply {
            cornerRadius = dp(26).toFloat()
            if (primary) setColor(ACCENT) else { setColor(CARD_2); setStroke(dp(1), 0x22FFFFFF) }
        }
        setOnClickListener { onClick() }
    }

    private fun fSlider(into: LinearLayout, title: String, key: String, min: Float, max: Float, def: Float) {
        into.addView(label(title))
        into.addView(slider(min, max, prefs.f(key, def)) { prefs.setF(key, it) })
    }

    private fun obsSlider(into: LinearLayout, title: String, key: String, min: Float, max: Float, def: Float) {
        into.addView(label(title))
        into.addView(slider(min, max, prefs.obs(key, def)) { prefs.setObs(key, it) })
    }

    private fun label(t: String) = TextView(this).apply {
        text = t
        textSize = 13f
        setTextColor(MUTED)
        setPadding(0, dp(10), 0, 0)
    }

    private fun check(t: String, value: Boolean, onChange: (Boolean) -> Unit) = CheckBox(this).apply {
        text = t
        isChecked = value
        setTextColor(Color.WHITE)
        buttonTintList = ColorStateList.valueOf(ACCENT)
        setPadding(dp(4), dp(8), 0, dp(8))
        setOnCheckedChangeListener { _, on -> onChange(on) }
    }

    private fun radioGroup(labels: List<String>, checked: Int, onPick: (Int) -> Unit) =
        RadioGroup(this).apply {
            labels.forEachIndexed { i, label ->
                addView(RadioButton(this@MainActivity).apply {
                    id = View.generateViewId(); text = label; tag = i
                    setTextColor(Color.WHITE)
                    buttonTintList = ColorStateList.valueOf(ACCENT)
                })
            }
            check(getChildAt(checked).id)
            setOnCheckedChangeListener { group, id -> (group.findViewById<View>(id).tag as? Int)?.let(onPick) }
        }

    private fun slider(min: Float, max: Float, value: Float, onChange: (Float) -> Unit) =
        SeekBar(this).apply {
            this.max = 100
            progress = (((value - min) / (max - min)) * 100).toInt().coerceIn(0, 100)
            progressTintList = ColorStateList.valueOf(ACCENT)
            thumbTintList = ColorStateList.valueOf(ACCENT)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                    if (fromUser) onChange(min + (max - min) * p / 100f)
                }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) {}
            })
        }

    /** Logarithmic slider: even feel from 10 to 5000. */
    private fun logSlider(min: Float, max: Float, value: Float, onChange: (Float) -> Unit) =
        SeekBar(this).apply {
            this.max = 1000
            val lmin = kotlin.math.ln(min); val lmax = kotlin.math.ln(max)
            progress = (((kotlin.math.ln(value.coerceIn(min, max)) - lmin) / (lmax - lmin)) * 1000).toInt()
            progressTintList = ColorStateList.valueOf(ACCENT)
            thumbTintList = ColorStateList.valueOf(ACCENT)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                    if (fromUser) onChange(kotlin.math.exp(lmin + (lmax - lmin) * p / 1000f))
                }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) {}
            })
        }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    companion object {
        const val ACTION_QUICK_START = "com.pulse.overlay.QUICK_START"
        private const val REQ_PERMS = 1
        private const val REQ_PROJECTION = 2
        private const val BG = 0xFF0B0B0F.toInt()
        private const val CARD = 0xFF16171D.toInt()
        private const val CARD_2 = 0xFF1E1F27.toInt()
        private const val ACCENT = 0xFF7CE0C3.toInt()
        private const val MUTED = 0xFF9A9BA6.toInt()
        // Demo album palette for the preview: six accents like a real cover would give.
        private val DEMO_PALETTE = intArrayOf(
            0xFFFF4D6D.toInt(), 0xFFFF8A3D.toInt(), 0xFFFFD166.toInt(),
            0xFF3DDC97.toInt(), 0xFF3AB0FF.toInt(), 0xFF9B5CFF.toInt(),
        )
    }
}
