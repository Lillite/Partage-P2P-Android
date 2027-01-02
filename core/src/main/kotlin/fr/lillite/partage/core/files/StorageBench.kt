package fr.lillite.partage.core.files

import fr.lillite.partage.core.SpeedCurve
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * OPT-19: how fast a download folder can follow, measured on demand: a long write (a card or a phone
 * is fast at first, then slows down once its own cache is full) and the check of the pieces (read and
 * SHA-1). [WriteSpeed] stays the quick test of 32 MiB. The temporary file is always deleted.
 */
object StorageBench {
    private const val MIB = 1L shl 20
    private const val PREFIX = ".partage-mesure-"
    private const val SUFFIX = ".tmp"

    /** Written and synced step by step: the slowest step is what a long download gets. */
    const val STEP = 64 * MIB
    const val WANTED = 512 * MIB

    /** Under this, a file of the folder says nothing sure about the reading. */
    private const val READABLE = 64 * MIB

    /** Written since less than this: still in the memory of the phone, not read from the storage. */
    private const val SETTLED_MS = 600_000L

    /** How many entries of the folder are looked at for a file to read. */
    private const val LOOKED_AT = 5_000

    enum class Step { WRITING, CHECKING }

    data class Result(
        val writeRate: Long,
        /** The slowest step of the write, what remains once the fast part of the storage is full. */
        val slowestRate: Long,
        val checkRate: Long,
        /** The file read came from the storage; false: from the memory of the phone, only the processor was measured. */
        val checkedFromStorage: Boolean,
        val bytes: Long,
        val at: Long,
    )

    /** How much to write: at most a quarter of the room above [keepFree]; null when there is not enough for a fair test. */
    fun size(free: Long, keepFree: Long): Long? =
        minOf(WANTED, (free - keepFree) / 4 / STEP * STEP).takeIf { it >= STEP }

    /**
     * Measures [dir] with a file of [bytes]. [progress] is told the step and its share done; [goOn]
     * false stops at the next MiB with null. An [IOException] of the storage goes to the caller.
     */
    fun measure(dir: File, bytes: Long, goOn: () -> Boolean = { true }, now: () -> Long = System::nanoTime, progress: (Step, Float) -> Unit = { _, _ -> }): Result? {
        clean(dir)
        val file = File(dir, "$PREFIX${System.nanoTime()}$SUFFIX")
        try {
            val steps = write(file, bytes, goOn, now) { progress(Step.WRITING, it) } ?: return null
            val tell = { share: Float -> progress(Step.CHECKING, share) }
            // a file of the user that cannot be read, or mostly holes (a download not finished), says nothing: ours then
            val old = settledFile(dir)?.let {
                try {
                    check(it, bytes, goOn, now, tell)
                } catch (_: IOException) {
                    HOLES
                }
            }
            val check = if (old == HOLES || old == null) check(file, bytes, goOn, now, tell) else old
            if (check == null || !goOn()) return null
            return Result(
                writeRate = SpeedCurve.rate(bytes * MILLION, steps.sum()),
                slowestRate = SpeedCurve.rate(STEP * MILLION, steps.max()),
                checkRate = check, checkedFromStorage = check == old, bytes = bytes, at = System.currentTimeMillis(),
            )
        } finally {
            file.delete()
        }
    }

    /** What a run cut short (app killed) may have left: only the files this test names itself. */
    fun clean(dir: File) {
        dir.listFiles { f -> f.name.startsWith(PREFIX) && f.name.endsWith(SUFFIX) && f.isFile }?.forEach { it.delete() }
    }

    /** Nanoseconds of each step, the sync to the storage included. */
    private fun write(file: File, bytes: Long, goOn: () -> Boolean, now: () -> Long, progress: (Float) -> Unit): List<Long>? {
        // random: a storage that compresses would look faster than it is
        val chunk = ByteArray(MIB.toInt()).also { kotlin.random.Random(bytes).nextBytes(it) }
        return RandomAccessFile(file, "rw").use { out ->
            (0 until bytes / STEP).map { step ->
                val start = now()
                repeat((STEP / MIB).toInt()) { i ->
                    if (!goOn()) return null
                    out.write(chunk)
                    progress((step * STEP + (i + 1) * MIB).toFloat() / bytes)
                }
                out.fd.sync()
                (now() - start).coerceAtLeast(1)
            }
        }
    }

    /** Bytes per second read and hashed, as a check of the pieces does; [HOLES] when most of it was never written. */
    private fun check(file: File, bytes: Long, goOn: () -> Boolean, now: () -> Long, progress: (Float) -> Unit): Long? {
        val sha1 = MessageDigest.getInstance("SHA-1")
        val buffer = ByteArray(MIB.toInt())
        val wanted = minOf(bytes, file.length())
        var done = 0L
        var empty = 0L
        val start = now()
        file.inputStream().use { input ->
            while (done < wanted) {
                if (!goOn()) return null
                val n = input.read(buffer)
                if (n < 0) break
                sha1.update(buffer, 0, n)
                done += n
                if (buffer[0] == ZERO && buffer[n / 2] == ZERO && buffer[n - 1] == ZERO) empty += n
                progress(done.toFloat() / wanted)
            }
        }
        sha1.digest()
        if (empty * 2 > done) return HOLES
        return SpeedCurve.rate(done * MILLION, (now() - start).coerceAtLeast(1))
    }

    /** The largest file of [dir] written long enough ago to be read from the storage itself; links are not followed. */
    private fun settledFile(dir: File): File? {
        val limit = System.currentTimeMillis() - SETTLED_MS
        val real = dir.canonicalPath
        return dir.walkTopDown().maxDepth(3).onEnter { runCatching { it.canonicalPath.startsWith(real) }.getOrDefault(false) }
            .take(LOOKED_AT)
            .filter { it.isFile && it.canRead() && it.length() >= READABLE && it.lastModified() in 1..limit }
            .maxByOrNull { it.length() }
    }

    /** [SpeedCurve.rate] counts in milliseconds, the clock here in nanoseconds. */
    private const val MILLION = 1_000_000L

    private const val ZERO: Byte = 0

    private const val HOLES = -1L
}
