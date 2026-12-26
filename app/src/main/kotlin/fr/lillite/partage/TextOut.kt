package fr.lillite.partage

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import fr.lillite.partage.core.Journal
import fr.lillite.partage.i18n.appText
import java.io.File

/**
 * Copies and shares a text of any length. Android passes the clipboard and the share sheet through
 * one buffer of about 1 MB per process: a longer text (a whole log, the links of thousands of
 * files, a long conversation) throws and closes the app. Above [MAX_CHARS] the text goes to the
 * share sheet as a file, whole, and the user is told so.
 */
object TextOut {
    /** Two bytes per character, and the share sheet holds the text twice: 400 KB at most. */
    const val MAX_CHARS = 100_000

    private const val PREFIX = "texte-partage-p2p-"
    private const val KEEP_MS = 3_600_000L

    fun fits(text: String): Boolean = text.length <= MAX_CHARS

    /** Copies [text]. False when it was too long: it is then offered as a file, and nothing was copied. */
    fun copy(ctx: Context, label: String, text: String): Boolean {
        if (fits(text)) {
            ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(label, text))
            return true
        }
        shareAsFile(ctx, label, text)
        return false
    }

    /** Opens the share sheet on [text], or on a file that holds it when it is too long. */
    fun share(ctx: Context, title: String?, text: String, type: String = "text/plain", subject: String? = null) {
        if (!fits(text)) {
            shareAsFile(ctx, title ?: "Partage P2P", text)
            return
        }
        val i = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_TEXT, text)
        if (subject != null) i.putExtra(Intent.EXTRA_SUBJECT, subject)
        ctx.startActivity(Intent.createChooser(i, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun shareAsFile(ctx: Context, title: String, text: String) {
        val said = runCatching {
            val now = System.currentTimeMillis()
            // one file per share: the application chosen before may still be reading its own
            File(ctx.cacheDir, "partage").listFiles { f -> f.name.startsWith(PREFIX) && now - f.lastModified() > KEEP_MS }?.forEach { it.delete() }
            Diagnostic.shareText(ctx, text, "$PREFIX$now.txt", title)
        }
            .onFailure { Journal.w("Appli", "Texte trop long, fichier non partagé", it) }
            .fold({ R.string.texte_long_fichier }, { R.string.texte_long_echec })
        Toast.makeText(ctx, appText(said), Toast.LENGTH_LONG).show()
    }
}
