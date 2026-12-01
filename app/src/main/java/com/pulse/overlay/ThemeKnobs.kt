package com.pulse.overlay

/** Applies the per-theme knobs from [Prefs] to a view (used by the service and the preview). */
fun OverlayView.applyThemeKnobs(p: Prefs) {
    obsidianSettings.apply {
        viscosity = p.obs("visc", 1f); thickness = p.obs("thick", 1f); wobble = p.obs("wob", 1f)
        dropSize = p.obs("dsize", 1f); gravity = p.obs("grav", 1f); stretch = p.obs("str", 1f)
        flow = p.obs("flow", 1f); blobs = p.obs("blobs", 16f).toInt()
    }
    matterSettings.apply {
        blobs = p.f("m_blobs", 18f).toInt(); blobSize = p.f("m_size", 1f); gooeyness = p.f("m_goo", 1f)
        flow = p.f("m_flow", 1f); wobble = p.f("m_wob", 1f); pores = p.f("m_pores", 28f).toInt()
        poreSize = p.f("m_psize", 1f); rim = p.f("m_rim", 0.6f); floor = p.f("m_floor", 1f)
    }
    snow.apply {
        enabled = p.b("snow_on", true); amount = p.f("snow_amt", 1f); sizeDp = p.f("snow_size", 1.3f)
        rise = p.f("snow_rise", 1f); sway = p.f("snow_sway", 1f); fadeDp = p.f("snow_fade", 160f)
    }
    streaks.set.apply {
        count = p.f("st_count", 28f).toInt(); thicknessDp = p.f("st_thick", 2f); spacing = p.f("st_space", 1.6f)
        amplitude = p.f("st_amp", 1f); response = p.f("st_resp", 0.7f); flow = p.f("st_flow", 1f)
        threshold = p.f("st_thr", 0.25f); baseLines = p.f("st_base", 0.35f); highlights = p.f("st_hl", 1f)
    }
    shapes.set.apply {
        density = p.f("sh_density", 1f); sizeDp = p.f("sh_size2", 40f); strokeDp = p.f("sh_stroke", 6f)
        area = p.f("sh_area2", 0.5f); height = p.f("sh_height", 1f); fade = p.f("sh_fade", 1f)
        pulse = p.f("sh_pulse", 0.4f); seed = p.f("sh_seed", 21f).toInt()
    }
}
