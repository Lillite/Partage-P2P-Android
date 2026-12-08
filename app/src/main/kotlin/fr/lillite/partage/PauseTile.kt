package fr.lillite.partage

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Quick settings tile: pause or resume every transfer from the notification shade. */
class PauseTile : TileService() {
    override fun onStartListening() = render()

    override fun onClick() {
        val e = (application as PartageApp).engines
        if (!e.started) TransferService.start(this)
        if (e.torrent.isAllPaused) e.torrent.resumeAll() else e.torrent.pauseAll()
        render()
    }

    private fun render() {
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
