package com.pulse.overlay

/** Morphing matter physics/look (live). */
class MatterSettings {
    var blobs = 18          // blobs across the screen (6 … 40)
    var blobSize = 1f       // radius scale
    var gooeyness = 1f      // 0.5 … 2: how readily blobs fuse (field blur)
    var flow = 1f           // sideways flow speed
    var wobble = 1f         // bobbing of each blob
    var pores = 28          // morphing cells punched through (0 … 60)
    var poreSize = 1f
    var rim = 0.6f          // classic: outer-layer paleness · foam: hole rim thickness
    var floor = 1f          // height of the base the blobs grow from
    var shadow = 0.8f       // dark grey ring foam beside the mass (0 = none)
    var gloss = 1f          // porcelain shine
    var tint = 0.3f         // how strongly colour modes tint the porcelain
}

/** Snow off the bar peaks (live). */
class SnowSettings {
    var enabled = true
    var amount = 1f         // spawn rate
    var sizeDp = 1.3f       // flake radius
    var rise = 1f           // upward speed
    var sway = 1f           // oscillation width
    var fadeDp = 160f       // height over which flakes fade out
}
