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
 *
 * [sync] false skips the fsync, for a small file rewritten very often (a counter per message):
 * the rename still protects it from a killed app, only a power cut may lose the last change.
 *
 * [verify] reads the new file before it replaces the old one: if it throws, the old one stays.
 */
fun File.writeAtomically(sync: Boolean = true, verify: (File) -> Unit = {}, write: (OutputStream) -> Unit) {
    val target = absoluteFile
    synchronized(locks.computeIfAbsent(target.path) { Any() }) {
        target.parentFile?.mkdirs()
        // A short name of its own (".~a1234….tmp"), never derived from the target's: a target whose
        // name is close to the 255-byte limit (a long torrent name) must still be writable, and a
        // temporary file left by a kill, or another process, is never shared. Hidden by the dot.
        val tmp = File.createTempFile(TMP_PREFIX, TMP_SUFFIX, target.parentFile)
        try {
            FileOutputStream(tmp).use { out ->
                write(out)
                out.flush()
                // a full storage may only say so here: the old file then stays (DG-71)
                if (sync) out.fd.sync()
            }
            verify(tmp)
            if (!tmp.takesPlaceOf(target)) throw java.io.IOException(Texts.get("files.renameFailed", tmp, target))
        } finally {
            tmp.delete() // nothing left behind, whatever happened
        }
    }
}

/**
 * Renames this file over [target]. On a file system where rename does not replace (rare), the old file
 * is put aside first, and comes back if the new one still cannot take its place: never neither of them.
 */
internal fun File.takesPlaceOf(target: File): Boolean {
    if (renameTo(target)) return true
    if (!target.isFile) return target.delete() && renameTo(target) // an empty folder only
    val old = File.createTempFile(TMP_PREFIX, TMP_SUFFIX, target.absoluteFile.parentFile)
    old.delete()
    val done = target.renameTo(old) && renameTo(target)
    if (done) old.delete() else old.renameTo(target)
    return done
}

fun File.writeBytesAtomically(bytes: ByteArray) = writeAtomically { it.write(bytes) }

/**
 * The text is encoded while it is written, by chunks: no second copy of a large text (a blocklist
 * of several hundred MB) is made in memory, as a whole byte array would.
 */
fun File.writeTextAtomically(text: String, sync: Boolean = true) = writeAtomically(sync) { out ->
    val writer = java.io.OutputStreamWriter(out, Charsets.UTF_8)
    writer.write(text)
    writer.flush() // not closed here: writeAtomically still syncs the stream to the disk
}

/** Start and end of the temporary files of [writeAtomically], for a folder cleaner. */
const val TMP_PREFIX = ".~a"
const val TMP_SUFFIX = ".tmp"
