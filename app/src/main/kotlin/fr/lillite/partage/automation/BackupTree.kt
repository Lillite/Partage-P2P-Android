package fr.lillite.partage.automation

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import fr.lillite.partage.core.backup.BackupFolder
import fr.lillite.partage.files.ProvenCopy
import java.io.OutputStream

/** The folder of the scheduled backups, chosen with Android's own picker (CF-64). */
internal class BackupTree(context: Context, private val tree: Uri) : BackupFolder {
    private val resolver = context.contentResolver
    private val root = DocumentsContract.getTreeDocumentId(tree)

    /** The files written here: their name may differ from the one asked for. */
    private val written = HashMap<String, Uri>()

    private fun documents(): Map<String, Pair<String, Long?>> {
        val out = HashMap<String, Pair<String, Long?>>()
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_SIZE)
        resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, root), columns, null, null, null)?.use { c ->
            while (c.moveToNext()) c.getString(1)?.let { out[it] = c.getString(0) to if (c.isNull(2)) null else c.getLong(2) }
        }
        return out
    }

    override fun list(): Map<String, Long?> = documents().mapValues { it.value.second }

    override fun write(name: String, content: (OutputStream) -> Unit): Boolean {
        val dir = DocumentsContract.buildDocumentUriUsingTree(tree, root)
        val doc = DocumentsContract.createDocument(resolver, dir, "application/octet-stream", name) ?: error("Le dossier refuse le fichier")
        written[name] = doc
        return ProvenCopy.write(resolver, doc, content) // older backups go once this one is good
    }

    override fun read(name: String): java.io.InputStream = written[name]?.let(resolver::openInputStream) ?: throw java.io.FileNotFoundException(name)

    override fun rename(from: String, to: String): Boolean {
        val doc = written[from] ?: return false
        val now = runCatching { DocumentsContract.renameDocument(resolver, doc, to) ?: doc }.getOrNull() ?: return false
        // some folders accept the call and give another name, or keep the old one
        written[from] = now
        if (nameOf(now) != to) return false
        written[to] = now
        written.remove(from)
        return true
    }

    private fun nameOf(doc: Uri): String? = runCatching {
        resolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()

    override fun delete(name: String) {
        val doc = written.remove(name) ?: documents()[name]?.let { DocumentsContract.buildDocumentUriUsingTree(tree, it.first) } ?: return
        DocumentsContract.deleteDocument(resolver, doc)
    }
}
