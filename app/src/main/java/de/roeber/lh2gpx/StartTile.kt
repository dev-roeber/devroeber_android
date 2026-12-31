package de.roeber.lh2gpx

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Starts and stops the recording from the quick settings of the phone. */
class StartTile : TileService() {
    override fun onStartListening() {
        qsTile?.run {
            state = if (Recorder.active.value) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            label = if (Recorder.active.value) "Aufnahme läuft" else "LH2GPX Aufnahme"
            updateTile()
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        if (Recorder.active.value) {
            Recorder.stop(this)
            qsTile?.run { state = Tile.STATE_INACTIVE; label = "LH2GPX Aufnahme"; updateTile() }
            return
        }
        // Android gives GPS only to a recording that starts from a visible app.
        val open = Intent().setComponent(ComponentName(this, "$packageName.StartNow")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 2, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            @Suppress("DEPRECATION") startActivityAndCollapse(open)
        }
    }
}
