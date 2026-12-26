package fr.lillite.partage.core.security

import fr.lillite.partage.core.Journal
import java.io.File
import java.io.IOException

/**
 * Reads a sealed file without ever losing it. A passing Keystore error makes the file unreadable
 * for a moment: its owner starts empty, and its next write used to replace every key or address
 * with that emptiness. Here the file is read again ([retry]) before a change, and one that still
 * does not open is put aside ([beforeWrite]) instead of being replaced.
 */
class SealedFile(private val file: File, private val tag: String) {
    @Volatile private var unread = false

    /** What [decode] makes of the file's bytes; null when the file is absent or cannot be read. */
    fun <T : Any> read(decode: (ByteArray) -> T): T? {
        if (!file.isFile) {
            unread = false
            return null
        }
        return runCatching { decode(file.readBytes()) }
            .onSuccess { unread = false }
            .onFailure {
                if (!unread) Journal.w(tag, "${file.name} illisible pour l'instant : ${it.javaClass.simpleName}")
                unread = true
            }.getOrNull()
    }

    /** The content that could not be read before, now that it can be; null when nothing was missed. */
    fun <T : Any> retry(decode: (ByteArray) -> T): T? = if (unread) read(decode) else null

    /** To call before replacing the file: one that never opened is kept under another name. */
    fun beforeWrite() {
        if (!unread) return
        if (!PrivateStore.keepUnreadable(file)) throw IOException("${file.name} illisible, gardé tel quel")
        Journal.w(tag, "${file.name} illisible, mis de côté : un nouveau est écrit")
        unread = false
    }
}
