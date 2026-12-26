package fr.lillite.partage.core.security

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.writeBytesAtomically
import java.io.File
import java.io.IOException

/**
 * Reads a sealed file without ever losing it. A passing Keystore error makes the file unreadable
 * for a moment: its owner starts empty, and its next write used to replace every key or address
 * with that emptiness. Here the file is read again ([retry]) before a change, and one that still
 * does not open is put aside ([replace]) instead of being replaced.
 */
class SealedFile(private val file: File, private val tag: String) {
    @Volatile private var unread = false

    @Volatile private var triedAt = 0L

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

    /** [retry] for a reader: at most once every [RETRY_MS], a lasting error would slow every read down. */
    fun <T : Any> retrySometimes(decode: (ByteArray) -> T): T? {
        if (!unread) return null
        val now = System.nanoTime()
        if (triedAt != 0L && now - triedAt < RETRY_MS * 1_000_000) return null
        triedAt = now
        return read(decode)
    }

    /**
     * Writes what [seal] gives. Nothing is touched before it: sealing fails with the same Keystore
     * error as reading. When it works again, the file that could not be read is given one last
     * chance: [recover] reads it ([retry]), adds what it held to its owner's content and says
     * whether it did. One that still does not open is kept under another name, once the new one is
     * whole on the disk. The owner holds one lock around its reads and its writes.
     */
    @Synchronized fun replace(recover: () -> Boolean, seal: () -> ByteArray) {
        var sealed = seal()
        if (unread && recover()) sealed = seal()
        file.parentFile?.mkdirs()
        if (!unread) {
            file.writeBytesAtomically(sealed)
            return
        }
        val next = File(file.path + ".neuf")
        next.writeBytesAtomically(sealed)
        if (!PrivateStore.keepUnreadable(file)) {
            next.delete()
            throw IOException("${file.name} illisible, gardé tel quel")
        }
        Journal.w(tag, "${file.name} illisible, mis de côté : un nouveau est écrit")
        if (!next.renameTo(file)) throw IOException("${file.name} non écrit")
        unread = false
    }

    private companion object {
        const val RETRY_MS = 5_000L
    }
}
