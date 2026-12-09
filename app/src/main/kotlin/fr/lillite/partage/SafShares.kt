package fr.lillite.partage

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import fr.lillite.partage.core.Journal
import fr.lillite.partage.ed2k.ShareScan
import fr.lillite.partage.ed2k.ShareSource
import java.nio.channels.FileChannel

/**
 * Folders the user shares through the Storage Access Framework (Réglages › eMule ›
 * Partage). Android gives no file paths for them: files are read through their
 * content:// URIs, with a FileChannel on the descriptor for random access.
 */
class SafShares(private val context: Context) {

    /** A shared document; [path] is its URI, stable while the permission lasts. */
    private inner class Doc(
        val uri: Uri,
        override val name: String,
        override val size: Long,
        override val modified: Long,
    ) : ShareSource {
        override val path: String = uri.toString()
        override fun open(): FileChannel {
            val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: error("Fichier inaccessible : $name")
            // AutoCloseInputStream owns the descriptor: closing the channel closes the file.
            return android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).channel
        }
    }

    /** Every file under the given tree URIs, minus the excluded patterns. */
    fun list(trees: List<String>, recursive: Boolean, exclude: List<String>): List<ShareSource> {
        val patterns = exclude.map { ShareScan.glob(it) }
        val out = ArrayList<ShareSource>()
        for (t in trees) {
            val tree = runCatching { Uri.parse(t) }.getOrNull() ?: continue
            if (context.contentResolver.persistedUriPermissions.none { it.uri == tree && it.isReadPermission }) {
                Journal.w(TAG, "Autorisation perdue pour le dossier partagé $t")
                continue
            }
            runCatching {
                walk(tree, DocumentsContract.getTreeDocumentId(tree), recursive, patterns, out, depth = 0)
            }.onFailure { Journal.w(TAG, "Lecture impossible du dossier partagé $t", it) }
        }
        return out
    }

    private fun walk(tree: Uri, docId: String, recursive: Boolean, exclude: List<Regex>, out: MutableList<ShareSource>, depth: Int) {
        if (depth > 32) return
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        context.contentResolver.query(children, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                val mime = c.getString(2)
                if (name.startsWith(".")) continue
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    if (recursive) walk(tree, id, true, exclude, out, depth + 1)
                    continue
                }
                if (exclude.any { it.matches(name) }) continue
                val size = if (c.isNull(3)) 0L else c.getLong(3)
                if (size <= 0) continue
                val modified = if (c.isNull(4)) 0L else c.getLong(4)
                out += Doc(DocumentsContract.buildDocumentUriUsingTree(tree, id), name, size, modified)
            }
        }
    }

    /** Readable name of a shared tree, for the settings screen. */
    fun label(tree: String): String = runCatching {
        val id = DocumentsContract.getTreeDocumentId(Uri.parse(tree))
        // "primary:Music/Albums" → "Music/Albums" (stockage interne), "1234-5678:Films" → "Films (carte SD)"
        val (vol, rel) = id.split(":", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        (rel.ifEmpty { "racine" }) + if (vol == "primary") "" else " (carte SD)"
    }.getOrDefault(tree)

    private companion object {
        const val TAG = "eMule"
    }
}
