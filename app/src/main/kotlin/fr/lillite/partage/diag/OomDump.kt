package fr.lillite.partage.diag

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Debug
import java.io.File

/**
 * The Java heap written to disk at the moment the app runs out of memory (ticket #326).
 *
 * The robot's monkey once filled the 192 MB heap in less than 30 s, and the replay of the same
 * seed stayed under 14 MB: a heap sampled every 3 s from outside misses such a peak, and the heap
 * dies with the process. Here the crash handler itself dumps it, before anything else allocates.
 *
 * Only when the robot asks for it: a debuggable build AND the [MARKER] file, which the test script
 * creates in the app's own folder (run-as) before each monkey. Never on a phone: a dump weighs as
 * much as the heap and holds everything the app had in memory.
 */
internal object OomDump {
    const val MARKER = "vidage-oom"
    const val FILE = "tas-oom.hprof"

    /** An OutOfMemoryError, itself or as a cause (wrapped by a coroutine, for instance). */
    fun isOutOfMemory(e: Throwable): Boolean =
        generateSequence(e) { it.cause?.takeIf { c -> c !== it } }.take(MAX_CAUSES).any { it is OutOfMemoryError }

    fun shouldDump(e: Throwable, debuggable: Boolean, asked: Boolean): Boolean = debuggable && asked && isOutOfMemory(e)

    /** Writes the heap to files/[FILE]; true once written. Never throws. */
    fun dumpIfAsked(context: Context, e: Throwable): Boolean = runCatching {
        val dir = context.filesDir
        val debuggable = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        if (!shouldDump(e, debuggable, File(dir, MARKER).exists())) return false
        Debug.dumpHprofData(File(dir, FILE).path)
        true
    }.getOrDefault(false)

    private const val MAX_CAUSES = 10
}
