package fr.lillite.partage.files

import android.content.ContentResolver
import android.content.res.AssetFileDescriptor
import android.net.Uri
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.IOException
import java.io.OutputStream

/**
 * Opens a file the user chose to be written from its start, the old content gone. Since Android 10 the
 * default mode (« w ») keeps what follows when the new content is shorter: a backup saved over a bigger one
 * could not be read back. « wt » empties the file first; the few providers that refuse it get « w ».
 *
 * Closing it writes it out to the storage, and fails when the storage turns out to be full (DG-71).
 */
fun ContentResolver.openToReplace(uri: Uri): OutputStream? = openFlushed(uri)

internal fun ContentResolver.openFlushed(uri: Uri): FlushedOutput? =
    (runCatching { openAssetFileDescriptor(uri, "wt") }.getOrNull() ?: openAssetFileDescriptor(uri, "w"))?.let(::FlushedOutput)

/**
 * DG-71: Android keeps what is written to the shared storage in memory and only says later that it did not
 * fit. Without this, a copy got its right name and size with wrong content.
 */
internal class FlushedOutput(private val file: AssetFileDescriptor) : OutputStream() {
    private val out = file.createOutputStream()
    private var closed = false

    override fun write(b: Int) = out.write(b)

    override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)

    override fun flush() = out.flush()

    /** Room left on the storage of this file. */
    fun free(): Long = Os.fstatvfs(file.fileDescriptor).let { it.f_bavail * it.f_frsize }

    override fun close() {
        if (closed) return
        closed = true
        out.use {
            it.flush()
            try {
                Os.fsync(file.fileDescriptor)
            } catch (e: ErrnoException) {
                // a pipe to a cloud app cannot be written out
                if (e.errno != OsConstants.EINVAL && e.errno != OsConstants.EROFS) throw IOException(e.message, e)
            }
        }
    }
}
