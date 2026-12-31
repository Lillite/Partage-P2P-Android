package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.writeTextAtomically
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * CM-3: files downloaded here whose line the user erased from the lists: only a fingerprint of the name and
 * size stays (nothing readable), so that they do not pass for documents put in the folder by hand.
 */
internal class DownloadMarks(dir: File) {
    private val file = File(dir, "telecharges.txt")
    private val known: MutableSet<String> by lazy {
        ConcurrentHashMap.newKeySet<String>().also { s -> runCatching { if (file.isFile) s += file.readLines().filter { it.isNotBlank() } } }
    }

    @Synchronized
    fun keep(files: Collection<Pair<String, Long>>) {
        if (files.isEmpty() || !known.addAll(files.map { mark(it.first, it.second) })) return
        runCatching { file.writeTextAtomically(known.joinToString("") { it + "\n" }) }
            .onFailure { Journal.w("eMule", "Marque des fichiers téléchargés non enregistrée", it) }
    }

    fun wasDownloaded(name: String, size: Long): Boolean = known.isNotEmpty() && mark(name, size) in known

    private fun mark(name: String, size: Long): String =
        MessageDigest.getInstance("SHA-256").digest("$name\u0000$size".toByteArray()).take(16).joinToString("") { "%02x".format(it) }

    companion object {
        /** The size is not known where the file is read again (a folder picked with Android's picker). */
        const val ANY_SIZE = -1L
    }
}
