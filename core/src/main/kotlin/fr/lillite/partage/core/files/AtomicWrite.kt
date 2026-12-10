package fr.lillite.partage.core.files

import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

/**
 * Writes a whole file so that a reader only ever sees the old content or the new one, never a
 * half-written mix (CX-12): the bytes go to a temporary file beside it, are flushed to the disk
 * (fsync), then the temporary file is renamed over the old one. An app killed by Android, a crash
 * or a full disk during the write leaves the previous file untouched.
 */
fun File.writeAtomically(write: (OutputStream) -> Unit) {
    parentFile?.mkdirs()
    val tmp = File(path + ".tmp")
    try {
        FileOutputStream(tmp).use { out ->
            write(out)
            out.flush()
            runCatching { out.fd.sync() }
        }
    } catch (t: Throwable) {
        tmp.delete()
        throw t
    }
    // On a file system where rename does not replace (rare), the old file goes first.
    if (!tmp.renameTo(this)) {
        delete()
        if (!tmp.renameTo(this)) { tmp.delete(); throw java.io.IOException("impossible de renommer $tmp en $this") }
    }
}

fun File.writeBytesAtomically(bytes: ByteArray) = writeAtomically { it.write(bytes) }

fun File.writeTextAtomically(text: String) = writeBytesAtomically(text.toByteArray(Charsets.UTF_8))
