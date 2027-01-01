package fr.lillite.partage.files

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import fr.lillite.partage.R
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.files.Seal
import fr.lillite.partage.core.files.Sealing
import fr.lillite.partage.i18n.appText
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** DG-71: a copy to a folder the user chose is called done only once read back the same. */
internal object ProvenCopy {
    /** The phone's storage, its cards and its keys; any other folder belongs to an app (cloud, network). */
    private val LOCAL = setOf("com.android.externalstorage.documents", "com.android.providers.downloads.documents", "com.android.providers.media.documents", "media")

    fun isLocal(uri: Uri) = uri.authority in LOCAL

    /**
     * Copies [file] to [to]; throws when the copy is not good. False: the folder of another app, that does not
     * give back the same yet; its original must stay. [always]: such a folder is read back too, which may
     * download the file again.
     */
    fun copy(r: ContentResolver, file: File, to: Uri, always: Boolean): Boolean {
        val local = isLocal(to)
        val written = (r.openFlushed(to) ?: throw IOException(appText(R.string.zf_mvm_ecriture_impossible))).use { out ->
            if (local) checkRoom(file.length(), out.free(), keptFree(to))
            file.inputStream().use { Seal.copy(it, out) }
        }
        if (!local && !always) return false
        val same = same(written, file.length()) { r.openInputStream(to) }
        if (local && !same) throw different()
        return same
    }

    /** Writes [content] to [to] and reads it back, as [copy] does. */
    fun write(r: ContentResolver, to: Uri, content: (OutputStream) -> Unit): Boolean {
        val written = (r.openFlushed(to) ?: throw IOException("Le dossier refuse le fichier")).use { out -> Sealing(out).also(content).seal() }
        val same = same(written, written.size) { r.openInputStream(to) }
        if (isLocal(to) && !same) throw different()
        return same
    }

    /** Whether what [back] gives is what was [written], whole: [size] bytes. */
    fun same(written: Seal, size: Long, back: () -> InputStream?): Boolean =
        written.size == size && runCatching { back()?.use(Seal::of) }.getOrNull() == written

    private fun different() = IOException(appText(R.string.panne_copie_differente))

    private fun checkRoom(size: Long, free: Long, kept: Long) {
        if (!roomFor(size, free, kept)) throw IOException(appText(R.string.panne_copie_sans_place, Format.size(size), Format.size(free), Format.size(kept)))
    }

    /** Refused before the first byte: a copy never fills the storage. */
    fun roomFor(size: Long, free: Long, kept: Long): Boolean = size + kept <= free

    /** More on the phone's own storage, where the app and Android keep their files, than on a card or a key. */
    private fun keptFree(to: Uri): Long {
        val card = to.authority == "com.android.externalstorage.documents" && DocumentsContract.getDocumentId(to).substringBefore(':') !in PHONE
        return if (card) CARD_KEPT_FREE else KEPT_FREE
    }

    /** The phone's own storage, and its Documents folder. */
    private val PHONE = setOf("primary", "home")

    const val KEPT_FREE = 512L * 1024 * 1024
    const val CARD_KEPT_FREE = 16L * 1024 * 1024
}
