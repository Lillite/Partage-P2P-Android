package fr.lillite.partage.player

import android.content.Context
import fr.lillite.partage.core.files.DamagedFiles
import fr.lillite.partage.core.files.writeBytesAtomically
import fr.lillite.partage.core.media.ResumeBook
import java.io.File

/** LG-5: the positions of the player, kept in the app's own files (lecteur-reprise.json). */
class ResumeStore internal constructor(private val file: File) {
    private val book: ResumeBook = runCatching {
        if (file.isFile) ResumeBook.decodeOrNull(file.readBytes()) ?: DamagedFiles.copy(file).let { null } else null
    }.getOrNull() ?: ResumeBook()

    fun get(key: String): ResumeBook.Entry? = book.get(key)

    fun recent(limit: Int = ResumeBook.RECENT): List<ResumeBook.Entry> = book.recent(limit)

    /** Keeps [e] (or forgets a finished file) and writes the file when it changed. Call off the main thread. */
    fun put(e: ResumeBook.Entry) {
        if (book.put(e)) write()
    }

    fun forget(key: String) {
        if (book.remove(key)) write()
    }

    @Synchronized
    private fun write() {
        runCatching { file.writeBytesAtomically(book.encode()) }
            .onFailure { fr.lillite.partage.core.Journal.w("Lecteur", "Positions non enregistrées : ${it.message}") }
    }

    companion object {
        const val FILE = "lecteur-reprise.json"

        @Volatile private var shared: ResumeStore? = null

        fun of(context: Context): ResumeStore = shared ?: synchronized(this) {
            shared ?: ResumeStore(File(context.applicationContext.filesDir, FILE)).also { shared = it }
        }
    }
}
