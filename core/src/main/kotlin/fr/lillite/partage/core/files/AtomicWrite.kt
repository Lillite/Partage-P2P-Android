package fr.lillite.partage.core.files

import fr.lillite.partage.core.i18n.Texts
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap

/** One lock per target file: two writers of the same file take turns (the last one wins whole). */
private val locks = ConcurrentHashMap<String, Any>()

/**
 * Writes a whole file so that a reader only ever sees the old content or the new one, never a
 * half-written mix (CX-12): the bytes go to a temporary file of its own beside it, are flushed to
 * the disk (fsync), then the temporary file is renamed over the old one. An app killed by Android,
 * a crash or a full disk during the write leaves the previous file untouched.
 */
fun File.writeAtomically(write: (OutputStream) -> Unit) {
    val target = absoluteFile
    synchronized(locks.computeIfAbsent(target.path) { Any() }) {
        target.parentFile?.mkdirs()
        // a name of its own: a temporary file left by a kill, or another process, is never shared
        val tmp = File.createTempFile(target.name + ".", ".tmp", target.parentFile)
        try {
            FileOutputStream(tmp).use { out ->
                write(out)
                out.flush()
                runCatching { out.fd.sync() }
            }
            // On a file system where rename does not replace (rare), the old file goes first.
            if (!tmp.renameTo(target)) {
                target.delete()
                if (!tmp.renameTo(target)) throw java.io.IOException(Texts.get("files.renameFailed", tmp, target))
            }
        } finally {
            tmp.delete() // nothing left behind, whatever happened
        }
    }
}

fun File.writeBytesAtomically(bytes: ByteArray) = writeAtomically { it.write(bytes) }

fun File.writeTextAtomically(text: String) = writeBytesAtomically(text.toByteArray(Charsets.UTF_8))
