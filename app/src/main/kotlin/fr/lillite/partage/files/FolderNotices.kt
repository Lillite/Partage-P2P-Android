package fr.lillite.partage.files

import android.content.Context
import androidx.core.content.edit
import fr.lillite.partage.R
import fr.lillite.partage.automation.BackupNotices
import fr.lillite.partage.i18n.appText

/** PN-14: a download folder that worked and no longer does is told by a notification, once, taken back when the folder is there again. */
internal object FolderNotices {
    private const val ID_BITTORRENT = 7404
    private const val ID_EMULE = 7405

    /** Opens « Application, batterie et stockage », where the folders are chosen. */
    const val EXTRA_FOLDERS = "dossiers"
    private val KIND = BackupNotices.Kind("dossiers", R.string.panne_dossier_canal, EXTRA_FOLDERS)

    private fun id(network: String) = if (network == "BitTorrent") ID_BITTORRENT else ID_EMULE

    fun choice(context: Context): FolderChoice {
        val prefs = context.getSharedPreferences("dossiers", Context.MODE_PRIVATE)
        val memory = object : FolderChoice.Memory {
            override var good: Set<String>
                get() = prefs.getStringSet("bons", emptySet()).orEmpty().toSet()
                set(v) = prefs.edit { putStringSet("bons", v) }
            override var told: Set<String>
                get() = prefs.getStringSet("dits", emptySet()).orEmpty().toSet()
                set(v) = prefs.edit { putStringSet("dits", v) }
        }
        return FolderChoice(
            memory,
            tell = { p ->
                val text = appText(R.string.panne_dossier_texte, p.network, p.wanted) + ". " + appText(R.string.panne_dossier_aide)
                BackupNotices.notify(context, id(p.network), appText(R.string.panne_dossier), text, KIND)
            },
            back = { network -> context.getSystemService(android.app.NotificationManager::class.java)?.cancel(id(network)) },
        )
    }
}
