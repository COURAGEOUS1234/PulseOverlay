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
    }

    override fun onPause() {
        demo.stop()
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
            SourceMode.CAPTURE -> {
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
        preview.glow = prefs.glow
        preview.edgeGlow = prefs.edgeGlow
        preview.sparkles = prefs.sparkles
        preview.bottomFade = prefs.bottomFade
        previewProcessor.balance = prefs.balance
        previewProcessor.decayPerSec = 1.2f + 5f * prefs.response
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

        // Behaviour & permissions
        root.addView(card("Behaviour") {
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
            textSize = 12f
            setTextColor(MUTED)
            setPadding(dp(4), dp(16), dp(4), 0)
            text = "Quick Settings: add the “Pulse” tile for one-tap start/stop. The notification has Next theme.\n\n" +
                "Touches pass through the overlay. Apps that block audio capture show nothing in Playback capture mode; " +
                "try Global Visualizer for those. Liquid glass blurs what's behind it only in Playback capture mode on " +
                "Android 12+ with the entire screen shared (a low-res live copy kept in memory, never saved)."
        })
        return ScrollView(this).apply { setBackgroundColor(BG); addView(root) }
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
