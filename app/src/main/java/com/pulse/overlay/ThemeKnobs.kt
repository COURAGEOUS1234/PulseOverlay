package com.pulse.overlay

/** Applies the per-theme knobs from [Prefs] to a view (used by the service and the preview). */
fun OverlayView.applyThemeKnobs(p: Prefs) {
    fun reaction(r: ReactionSettings, k: String, d: ReactionSettings) = r.apply {
        cellDp = p.f("${k}_cell", d.cellDp); character = p.f("${k}_char", d.character); lineWeight = p.f("${k}_line", d.lineWeight)
        morph = p.f("${k}_morph", d.morph); evolve = p.f("${k}_evolve", d.evolve); area = p.f("${k}_area", d.area)
        reach = p.f("${k}_reach", d.reach); edge = p.f("${k}_edge", d.edge); sharpness = p.f("${k}_sharp", d.sharpness)
        gloss = p.f("${k}_gloss", d.gloss); lightDeg = p.f("${k}_light", d.lightDeg); rimShade = p.f("${k}_rim", d.rimShade)
        bubbles = p.f("${k}_bub", d.bubbles); groundOpacity = p.f("${k}_ground", d.groundOpacity)
        patternOpacity = p.f("${k}_patop", d.patternOpacity); ownColours = p.b("${k}_own", d.ownColours); invert = p.b("${k}_inv", d.invert)
        density = p.f("${k}_dens", d.density); align = p.f("${k}_align", d.align); warp = p.f("${k}_warp", d.warp)
        warpSize = p.f("${k}_wsize", d.warpSize); warpSpeed = p.f("${k}_wspeed", d.warpSpeed)
    }
    reaction(turing.set, "tu", ReactionSettings.turing())
    reaction(labyrinth.set, "lb", ReactionSettings.labyrinth())
    tiki.set.apply {
        val d = TikiSettings()
        ownColours = p.b("tk_own", d.ownColours); totems = p.f("tk_n", d.totems); heightFrac = p.f("tk_h", d.heightFrac)
        stack = p.f("tk_stack", d.stack); rise = p.f("tk_rise", d.rise); peek = p.f("tk_peek", d.peek)
        panel = p.f("tk_panel", d.panel); grain = p.f("tk_grain", d.grain); slabs = p.f("tk_slabs", d.slabs)
        slabReach = p.f("tk_reach", d.slabReach); rods = p.f("tk_rods", d.rods); sing = p.f("tk_sing", d.sing)
        blink = p.f("tk_blink", d.blink); meters = p.f("tk_meter", d.meters); sunPulse = p.f("tk_sun", d.sunPulse)
        spin = p.f("tk_spin", d.spin); swim = p.f("tk_swim", d.swim); checkers = p.f("tk_check", d.checkers)
        bob = p.f("tk_bob", d.bob); tilt = p.f("tk_tilt", d.tilt); arrows = p.b("tk_arrow", d.arrows)
        seed = p.f("tk_seed", 7f).toInt()
    }
    doodle.set.apply {
        val d = DoodleSettings()
        sizeDp = p.f("dm_size", d.sizeDp); crowding = p.f("dm_crowd", d.crowding); rows = p.f("dm_rows", 2f).toInt()
        rise = p.f("dm_rise", d.rise); peek = p.f("dm_peek", d.peek); inkDp = p.f("dm_ink", d.inkDp); squash = p.f("dm_squash", d.squash)
        jiggle = p.f("dm_jig", d.jiggle); boil = p.f("dm_boil", d.boil); blink = p.f("dm_blink", d.blink); eyes = p.f("dm_eyes", d.eyes)
        sing = p.f("dm_sing", d.sing); blueAmount = p.f("dm_blue", d.blueAmount); detail = p.f("dm_detail", d.detail)
        backShade = p.f("dm_back", d.backShade); ownColours = p.b("dm_own", d.ownColours); seed = p.f("dm_seed", 5f).toInt()
        bassBoost = p.f("dm_bboost", d.bassBoost); bassZone = p.f("dm_bzone", d.bassZone); mean = p.f("dm_mean", d.mean)
    }
    melodySettings.apply {
        val d = MelodySettings()
        trail = p.f("ml_trail", d.trail); glide = p.f("ml_glide", d.glide); snap = p.b("ml_snap", d.snap); autoRange = p.b("ml_auto", d.autoRange)
        thicknessDp = p.f("ml_thick", d.thicknessDp); glow = p.f("ml_glow", d.glow); colourMode = p.f("ml_col", 0f).toInt()
        showBass = p.b("ml_bass", d.showBass); showNames = p.b("ml_names", d.showNames); showChroma = p.b("ml_chroma", d.showChroma)
        guides = p.b("ml_guides", d.guides); sensitivity = p.f("ml_sens", d.sensitivity); range = p.f("ml_range", 0f).toInt()
        area = p.f("ml_area", d.area); layer = p.b("ml_layer", d.layer); layerPos = p.f("ml_lpos", 0f).toInt()
        layerHeight = p.f("ml_lh", d.layerHeight); layerOpacity = p.f("ml_lop", d.layerOpacity); tint = p.f("ml_tint", d.tint)
    }
    contourSettings.apply {
        val d = ContourSettings()
        lines = p.f("ct_lines", d.lines); lineWeight = p.f("ct_lw", d.lineWeight); scale = p.f("ct_scale", d.scale); warp = p.f("ct_warp", d.warp)
        flow = p.f("ct_flow", d.flow); depth = p.f("ct_depth", d.depth); area = p.f("ct_area", d.area); reach = p.f("ct_reach", d.reach)
        edge = p.f("ct_edge", d.edge); terrace = p.f("ct_terr", d.terrace); glow = p.f("ct_glow", d.glow); cellDp = p.f("ct_cell", d.cellDp)
        ownColours = p.b("ct_own", d.ownColours)
    }
    chromeSettings.apply {
        val d = ChromeSettings()
        drips = p.f("ch_drips", 12f).toInt(); dripWidth = p.f("ch_width", d.dripWidth); reach = p.f("ch_reach", d.reach)
        mass = p.f("ch_mass", d.mass); sag = p.f("ch_sag", d.sag); viscosity = p.f("ch_visc", d.viscosity); drops = p.f("ch_drops", d.drops)
        gravity = p.f("ch_grav", d.gravity); clarity = p.f("ch_clar", d.clarity); reflections = p.f("ch_refl", d.reflections)
        highlights = p.f("ch_spec", d.highlights); iridescence = p.f("ch_irid", d.iridescence); iridShift = p.f("ch_ishift", d.iridShift)
        roll = p.f("ch_roll", d.roll); edgeDark = p.f("ch_edge", d.edgeDark); shadow = p.f("ch_shadow", d.shadow); ownColours = p.b("ch_own", d.ownColours)
        bottom = p.b("ch_bottom", d.bottom); shimmer = p.f("ch_shim", d.shimmer); shimmerScale = p.f("ch_shimsz", d.shimmerScale)
        shimmerSpeed = p.f("ch_shimsp", d.shimmerSpeed); sharpness = p.f("ch_sharp", d.sharpness); detail = p.f("ch_detail", d.detail)
        lightDeg = p.f("ch_light", d.lightDeg); roundness = p.f("ch_round", d.roundness)
    }
    crowd.set.apply {
        val d = CrowdSettings()
        sizeDp = p.f("cr_size", d.sizeDp); area = p.f("cr_area", d.area); depth = p.f("cr_depth", d.depth); packing = p.f("cr_pack", d.packing)
        inkDp = p.f("cr_ink", d.inkDp); dim = p.f("cr_dim", d.dim); spotlight = p.f("cr_spot", d.spotlight); bob = p.f("cr_bob", d.bob)
        nod = p.f("cr_nod", d.nod); sing = p.f("cr_sing", d.sing); eyes = p.f("cr_eyes", d.eyes); blink = p.f("cr_blink", d.blink)
        accessories = p.f("cr_acc", d.accessories); tint = p.f("cr_tint", d.tint); seed = p.f("cr_seed", 11f).toInt()
        bassBoost = p.f("cr_bboost", d.bassBoost); bassZone = p.f("cr_bzone", d.bassZone); mean = p.f("cr_mean", d.mean)
    }
    obsidianSettings.apply {
        viscosity = p.obs("visc", 1f); thickness = p.obs("thick", 1f); wobble = p.obs("wob", 1f)
        dropSize = p.obs("dsize", 1f); gravity = p.obs("grav", 1f); stretch = p.obs("str", 1f)
        flow = p.obs("flow", 1f); blobs = p.obs("blobs", 16f).toInt()
    }
    matterSettings.apply {
        blobs = p.f("m_blobs", 18f).toInt(); blobSize = p.f("m_size", 1f); gooeyness = p.f("m_goo", 1f)
        flow = p.f("m_flow", 1f); wobble = p.f("m_wob", 1f); pores = p.f("m_pores", 28f).toInt()
        poreSize = p.f("m_psize", 1f); rim = p.f("m_rim", 0.6f); floor = p.f("m_floor", 1f)
        shadow = p.f("m_shadow", 0.8f); gloss = p.f("m_gloss", 1f); tint = p.f("m_tint", 0.3f)
    }
    snow.apply {
        enabled = p.b("snow_on", true); amount = p.f("snow_amt", 1f); sizeDp = p.f("snow_size", 1.3f)
        rise = p.f("snow_rise", 1f); sway = p.f("snow_sway", 1f); fadeDp = p.f("snow_fade", 160f)
    }
    streaks.set.apply {
        count = p.f("st_count2", 60f).toInt(); thicknessDp = p.f("st_thick2", 0.8f); separation = p.f("st_sep", 1.6f)
        sepCurve = p.f("st_curve", 1f); peakFrac = p.f("st_peak", 0.35f); amplitude = p.f("st_amp", 1f)
        response = p.f("st_resp", 0.7f); flow = p.f("st_flow", 1f); threshold = p.f("st_thr2", 0.2f)
        baseLines = p.f("st_base2", 0.18f); highlights = p.f("st_hl", 1f); lift = p.f("st_lift", 0.15f)
        reflection = p.f("st_refl", 0.5f); skew = p.f("st_skew", 0.5f)
    }
    shapes.set.apply {
        density = p.f("sh_density", 1f); sizeDp = p.f("sh_size2", 40f); strokeDp = p.f("sh_stroke", 6f)
        area = p.f("sh_area2", 0.5f); height = p.f("sh_height", 1f); fade = p.f("sh_fade", 1f)
        pulse = p.f("sh_pulse", 0.4f); seed = p.f("sh_seed", 21f).toInt(); drawSpeed = p.f("sh_draw", 1f)
    }
}
