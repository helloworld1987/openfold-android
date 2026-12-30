package dev.openfold.app.service

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.openfold.app.OpenFoldApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Quick Settings Tile for 1-tap sync from anywhere (e.g. right inside Obsidian).
 */
class SyncTileService : TileService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartListening() {
        super.onStartListening()
        val app = applicationContext as? OpenFoldApp ?: return
        val syncing = app.container.syncCoordinator.isAnySyncing.value
        updateTile(syncing)
    }

    override fun onClick() {
        super.onClick()
        val app = applicationContext as? OpenFoldApp ?: return
        updateTile(isSyncing = true)
        scope.launch {
            try {
                app.container.syncCoordinator.syncAllEnabled(reason = "quick-tile")
            } finally {
                updateTile(isSyncing = false)
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun updateTile(isSyncing: Boolean) {
        val tile = qsTile ?: return
        tile.state = if (isSyncing) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = if (isSyncing) "Sync läuft…" else "OpenFold Sync"
        tile.updateTile()
    }
}
