package fr.lillite.partage

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.launch

/**
 * Quick settings tiles (CF-73), in addition to the pause tile: reduced rates, eMule on or off,
 * BitTorrent on or off, and the link copied in the clipboard. Each one only changes what its
 * name says, exactly as the matching switch in the app.
 */
abstract class SettingTile : TileService() {
    protected val app get() = application as PartageApp
    abstract fun isOn(s: UserSettings): Boolean
    abstract fun toggle(s: UserSettings): UserSettings
    abstract val name: String

    override fun onStartListening() = render()

    override fun onClick() {
        if (Rescue.active(this)) return
        app.prefs.update(::toggle)
        fr.lillite.partage.core.Journal.action("tuile $name")
        app.io.launch {
            runCatching { app.engines.applySettings() }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { runCatching { render() } }
        }
        if (!app.engines.started && isOn(app.prefs.settings.value)) TransferService.start(this)
    }

    protected fun render() {
        val tile = qsTile ?: return
        tile.state = if (isOn(app.prefs.settings.value)) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = name
        tile.updateTile()
    }
}

/** eMule's reduced rates (the same switch as the service notification's button). */
class AltRatesTile : SettingTile() {
    override val name get() = appText(R.string.sv_debits_reduits)
    override fun isOn(s: UserSettings) = s.emule.altRates
    override fun toggle(s: UserSettings) = s.copy(emule = s.emule.copy(altRates = !s.emule.altRates))
}

class EmuleTile : SettingTile() {
    override val name = "eMule"
    override fun isOn(s: UserSettings) = s.ed2k
    override fun toggle(s: UserSettings) = s.copy(ed2k = !s.ed2k)
}

class BittorrentTile : SettingTile() {
    override val name = "BitTorrent"
    override fun isOn(s: UserSettings) = s.bittorrent
    override fun toggle(s: UserSettings) = s.copy(bittorrent = !s.bittorrent)
}

/**
 * Opens the app, which reads the clipboard when it gets the focus (Android allows it only
 * then) and offers the magnet or ed2k link it holds (CF-31): nothing is added without « Ajouter ».
 */
class ClipboardTile : TileService() {
    override fun onStartListening() {
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            label = appText(R.string.sv_ajouter_lien_copie)
            updateTile()
        }
    }

    // The Intent form is the only one before Android 14; the PendingIntent one is used from 14 on.
    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        val i = Intent(this, MainActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.EXTRA_CLIPBOARD, true)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 7700, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(i)
        }
    }
}
