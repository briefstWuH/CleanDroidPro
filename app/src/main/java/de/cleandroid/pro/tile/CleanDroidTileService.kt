package de.cleandroid.pro.tile

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import de.cleandroid.pro.MainActivity
import de.cleandroid.pro.R
import de.cleandroid.pro.widget.WidgetSnapshotStore

class CleanDroidTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        val snapshot = WidgetSnapshotStore.load(this)
        tile.state = Tile.STATE_INACTIVE
        tile.label = getString(R.string.tile_scan_label)
        tile.subtitle = if (snapshot != null) {
            "Frei: ${WidgetSnapshotStore.formatGb(snapshot.availableBytes)}"
        } else {
            "Bereit"
        }
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        val pendingIntent = MainActivity.createAutoScanPendingIntent(this, REQUEST_CODE_TILE_SCAN)
        startActivityAndCollapse(pendingIntent)
    }

    private companion object {
        const val REQUEST_CODE_TILE_SCAN = 2002
    }
}
