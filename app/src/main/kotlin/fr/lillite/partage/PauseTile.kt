package fr.lillite.partage

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.launch

/** Quick settings tile: pause or resume every transfer from the notification shade. */
class PauseTile : TileService() {
    override fun onStartListening() = render()

    override fun onClick() {
        if (Rescue.active(this)) return
        val e = (application as PartageApp).engines
        if (!e.started) TransferService.start(this)
        val app = application as PartageApp
        app.io.launch {
            runCatching { if (e.torrent.isAllPaused) e.torrent.resumeAll() else e.torrent.pauseAll() }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { runCatching { render() } }
        }
    }

    private fun render() {
        if (Rescue.active(this)) return
        val e = (application as PartageApp).engines
        val tile = qsTile ?: return
        tile.state = when {
            !e.started -> Tile.STATE_INACTIVE
            e.torrent.isAllPaused -> Tile.STATE_INACTIVE
            else -> Tile.STATE_ACTIVE
        }
        tile.label = if (e.started && e.torrent.isAllPaused) "P2P en pause" else "Partage P2P"
        tile.updateTile()
    }
}
