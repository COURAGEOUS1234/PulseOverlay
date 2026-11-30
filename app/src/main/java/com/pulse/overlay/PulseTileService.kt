package com.pulse.overlay

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Quick Settings tile: one tap to start (opens the consent flow) or stop the visualiser. */
class PulseTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = if (VisualizerService.running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            label = "Pulse"
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        if (VisualizerService.running) {
            VisualizerService.stop(this)
            qsTile?.apply { state = Tile.STATE_INACTIVE; updateTile() }
            return
        }
        // Capture consent must come from an activity, so open the app in "start now" mode.
        val i = Intent(this, MainActivity::class.java)
            .setAction(MainActivity.ACTION_QUICK_START)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION") startActivityAndCollapse(i)
        }
    }
}
