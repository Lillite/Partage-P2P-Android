package fr.lillite.partage

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** Requests sent to the torrent list from outside it (an icon shortcut, LA-20). */
object BtRequests {
    /** Open the « Ajouter des liens » window once the list is shown. */
    val paste = MutableStateFlow(false)
}

/**
 * Target of the BitTorrent shortcuts of the app icon (LA-20): « Ajouter un magnet » opens the
 * torrent list with the paste window; « Tout mettre en pause » and « Tout reprendre » act on the
 * BitTorrent engine without opening the app. Not exported: only the app's own shortcuts start it.
 */
class BtShortcutActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as PartageApp
        if (app.rescue) {
            startActivity(android.content.Intent(this, RescueActivity::class.java))
            finish()
            return
        }
        when (intent?.action) {
            ACTION_MAGNET -> {
                BtRequests.paste.value = true
                startActivity(openList(this).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }

            // AF-25: from here, so that no other app can ask for it without a confirmation
            ACTION_DISPLAY -> {
                Shortcuts.displayAsked()
                startActivity(
                    Intent(this, MainActivity::class.java).setAction(Intent.ACTION_VIEW)
                        .putExtra(Shortcuts.EXTRA_DEFAULT_DISPLAY, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }

            ACTION_PAUSE, ACTION_RESUME -> {
                val pause = intent.action == ACTION_PAUSE
                val e = app.engines
                val message = when {
                    // nothing runs: nothing to pause, and pausing must never start the engines
                    pause && !e.started -> appText(R.string.sv_bt_rien_a_arreter)

                    // resuming a stopped app starts it; its torrents start as usual
                    !pause && !e.started -> if (TransferService.start(this)) appText(R.string.sv_bt_demarrage) else appText(R.string.zf_mvm_impossible_demarrer_reseaux) + appText(R.string.zf_mvm_erreur)

                    else -> {
                        app.io.launch { runCatching { if (pause) e.torrent.pauseAll() else e.torrent.resumeAll() } }
                        if (pause) appText(R.string.sv_bt_en_pause) else appText(R.string.sv_bt_repris)
                    }
                }
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
            }
        }
        finish()
    }

    companion object {
        const val ACTION_MAGNET = "fr.lillite.partage.bt.MAGNET"
        const val ACTION_PAUSE = "fr.lillite.partage.bt.PAUSE"
        const val ACTION_DISPLAY = "fr.lillite.partage.AFFICHAGE"
        const val ACTION_RESUME = "fr.lillite.partage.bt.RESUME"

        /** Opens the app on the BitTorrent tab, where the list shows the paste window asked for. */
        fun openList(context: android.content.Context): Intent =
            Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW).putExtra(TransferNotifications.EXTRA_TAB, Tabs.TORRENTS)
    }
}
