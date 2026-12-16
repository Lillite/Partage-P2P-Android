package fr.lillite.partage.core.files

import fr.lillite.partage.core.i18n.Texts
import java.io.File
import java.io.RandomAccessFile

/**
 * LC-18 (BU-176): how fast a download folder really writes, measured with a temporary file
 * synced to the disk, then deleted. A folder behind Android's FUSE layer or on a slow card shows
 * here, before it slows the downloads.
 */
object WriteSpeed {
    data class Result(val bytesPerSecond: Long, val bytes: Long, val millis: Long, val error: String? = null)

    fun measure(dir: File, megabytes: Int = 32, now: () -> Long = System::nanoTime): Result {
        val f = File(dir, ".partage-test-ecriture-${System.nanoTime()}")
        return try {
            val chunk = ByteArray(1 shl 20) { (it * 31).toByte() }
            val start = now()
            RandomAccessFile(f, "rw").use { r ->
                repeat(megabytes) { r.write(chunk) }
                r.fd.sync()
            }
            val ns = (now() - start).coerceAtLeast(1)
            val bytes = megabytes.toLong() shl 20
            Result(bytes * 1_000_000_000L / ns, bytes, ns / 1_000_000)
        } catch (e: java.io.IOException) {
            Result(0, 0, 0, e.message ?: Texts.get("files.write.impossible"))
        } finally {
            f.delete()
        }
    }

    /** The advice shown next to the result, against the internal storage measured the same way. */
    fun advice(folder: Result, internal: Result?): String? = when {
        folder.error != null -> Texts.get("files.write.refused", folder.error)

        internal == null || internal.bytesPerSecond <= 0 -> null

        folder.bytesPerSecond * 2 < internal.bytesPerSecond ->
            Texts.get("files.write.slow")

        else -> null
    }
}
