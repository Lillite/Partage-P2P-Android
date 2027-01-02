package fr.lillite.partage

import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import android.provider.DocumentsContract
import fr.lillite.partage.core.Journal
import fr.lillite.partage.files.FailedCopies
import fr.lillite.partage.files.ProvenCopy
import java.io.File

/** What happens to a finished file, and how a file is handed to another app. */
object FinishedFiles {
    private const val TAG = "Terminés"

    /** Media scan, then a copy to the folder the user picked (Réglages › eMule › Téléchargements). */
    fun onFinished(context: Context, file: File, folderUri: String, categoryFolder: String?) {
        runCatching { MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), null, null) }
        if (folderUri.isNotBlank()) copy(context, file, folderUri, categoryFolder)
    }

    @Volatile private var one: FailedCopies? = null

    /** PN-13: the copies that failed, said on their files' lines. */
    fun failedCopies(context: Context): FailedCopies =
        one ?: synchronized(this) { one ?: FailedCopies(File(context.applicationContext.filesDir, "copies-a-refaire.json")).also { one = it } }

    /** « Réessayer »: the copy again, to the folder chosen now; true when it is done (or no longer asked for). */
    fun retryCopy(context: Context, path: String, folderUri: String): Boolean {
        val failed = failedCopies(context).list.value[path] ?: return true
        if (folderUri.isBlank() || failedCopies(context).deleted(File(path))) {
            failedCopies(context).done(path)
            return true
        }
        return copy(context, File(path), folderUri, failed.folder)
    }

    private fun copy(context: Context, file: File, folderUri: String, categoryFolder: String?): Boolean {
        val copies = failedCopies(context)
        if (!copies.begin(file.path)) return false
        return try {
            copyNow(context, file, folderUri, categoryFolder)
        } finally {
            copies.end(file.path)
        }
    }

    private fun copyNow(context: Context, file: File, folderUri: String, categoryFolder: String?): Boolean =
        runCatching {
            val tree = Uri.parse(folderUri)
            var dirId = DocumentsContract.getTreeDocumentId(tree)
            if (!categoryFolder.isNullOrBlank()) {
                dirId = child(context, tree, dirId, categoryFolder)
                    ?: DocumentsContract.createDocument(
                        context.contentResolver, DocumentsContract.buildDocumentUriUsingTree(tree, dirId),
                        DocumentsContract.Document.MIME_TYPE_DIR, categoryFolder,
                    )?.let { DocumentsContract.getDocumentId(it) } ?: dirId
            }
            val folder = DocumentsContract.buildDocumentUriUsingTree(tree, dirId)
            val r = context.contentResolver
            var proven = false
            copyWhole(
                file.name,
                create = { name -> DocumentsContract.createDocument(r, folder, if (name.endsWith(PARTIAL)) UNTYPED else mime(name), name) ?: error("création impossible") },
                write = { to -> proven = ProvenCopy.copy(r, file, to, always = false) },
                rename = { from, name -> DocumentsContract.renameDocument(r, from, name) },
                delete = { DocumentsContract.deleteDocument(r, it) },
                old = { name -> child(context, tree, dirId, name, folder = false)?.let { DocumentsContract.buildDocumentUriUsingTree(tree, it) } },
            )
            Journal.i(TAG, (if (proven) "Copié et vérifié dans le dossier choisi" else "Remis à l'appli du dossier choisi, sans contrôle possible") + " : ${Journal.hidden(file.name)}")
            failedCopies(context).done(file.path)
        }.onFailure {
            Journal.w(TAG, "Copie de ${Journal.hidden(file.name)} impossible : ${it.message}")
            failedCopies(context).failed(FailedCopies.One(file.path, categoryFolder, it.message.orEmpty()))
        }.isSuccess

    /**
     * The copy gets its final name only once whole: a full storage or a killed app never leaves a
     * cut file that looks finished. A folder that cannot rename (some cloud apps) gets it directly,
     * erased if it fails. The original stays in the downloads whatever happens.
     */
    internal fun <T : Any> copyWhole(name: String, create: (String) -> T, write: (T) -> Unit, rename: (T, String) -> Unit, delete: (T) -> Unit, old: (String) -> T?) {
        // the one a kill cut before: as large as the file, for nothing
        runCatching { old(name + PARTIAL)?.let(delete) }
        val partial = create(name + PARTIAL)
        runCatching { write(partial) }.onFailure { runCatching { delete(partial) }; throw it }
        if (runCatching { rename(partial, name) }.isSuccess) return
        runCatching { delete(partial) }
        val direct = create(name)
        runCatching { write(direct) }.onFailure { runCatching { delete(direct) }; throw it }
    }

    private const val PARTIAL = ".partiel"

    /** With the type of the final file, Android would add its extension: a cut copy would look whole and never be found again. */
    private const val UNTYPED = "application/octet-stream"

    /** Document id of the sub-folder (or of the file, [folder] false) [name] of [parentId], if it exists. */
    internal fun child(context: Context, tree: Uri, parentId: String, name: String, folder: Boolean = true): String? {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
        context.contentResolver.query(uri, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                if (c.getString(1) == name && (c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) == folder) return c.getString(0)
            }
        }
        return null
    }

    fun mime(name: String): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"

    /** "Open with" for a file of the downloads folder (a partial file too, for previews). */
    fun open(context: Context, file: File): Boolean = runCatching {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".fichiers", file)
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime(file.name))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(Intent.createChooser(i, "Ouvrir avec").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrElse { Journal.w(TAG, "Ouverture de ${Journal.hidden(file.name)} impossible : ${it.message}"); false }
}
