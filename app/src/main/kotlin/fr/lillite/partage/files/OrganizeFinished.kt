package fr.lillite.partage.files

import android.content.Context
import android.media.MediaScannerConnection
import fr.lillite.partage.bittorrent.BtOrganizeSettings
import fr.lillite.partage.bittorrent.ChecksumFiles
import fr.lillite.partage.core.Journal
import java.io.File

/**
 * Lot 3a at the end of a torrent: its files are announced to the gallery and music players
 * (LC-7), and its .sfv and .md5 files are checked against the data (LC-16).
 */
object OrganizeFinished {
    private const val TAG = "Organisation"

    /** The notifications to show (title, text): one per checksum list with wrong files. */
    fun run(context: Context, org: BtOrganizeSettings, name: String, files: List<File>): List<Pair<String, String>> {
        if (org.mediaScan && files.isNotEmpty()) {
            MediaScannerConnection.scanFile(context, files.take(2_000).map { it.absolutePath }.toTypedArray(), null, null)
        }
        return files.filter { it.extension.equals("sfv", true) || it.extension.equals("md5", true) }.mapNotNull { list ->
            val text = list.readText(Charsets.ISO_8859_1)
            val expected = if (list.extension.equals("sfv", true)) ChecksumFiles.parseSfv(text) else ChecksumFiles.parseMd5(text)
            val dir = list.parentFile
            if (expected.isEmpty() || dir == null) return@mapNotNull null
            val outcomes = ChecksumFiles.verify(dir, expected)
            val bad = outcomes.count { it.ok == false }
            Journal.i(TAG, "Contrôle ${Journal.hidden(list.name)} : ${outcomes.size - bad}/${outcomes.size} fichiers justes")
            if (bad == 0) null else "Fichiers abîmés" to "$name : $bad fichier(s) ne correspondent pas à ${list.name}"
        }
    }
}
