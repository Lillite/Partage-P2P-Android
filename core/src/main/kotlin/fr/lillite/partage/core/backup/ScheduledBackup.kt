package fr.lillite.partage.core.backup

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** The folder the user chose for the scheduled backups. */
interface BackupFolder {
    /** File names → their size, null when the folder does not say. */
    fun list(): Map<String, Long?>

    /** True when [name] was read back the same; false when this folder cannot tell. Throws when it is not good. */
    fun write(name: String, content: (OutputStream) -> Unit): Boolean

    /** What is in the folder under [name], just written there. */
    fun read(name: String): InputStream

    /** False when this folder cannot rename. */
    fun rename(from: String, to: String): Boolean

    fun delete(name: String)
}

/**
 * One scheduled backup (CF-64, PN-11). It is written under a name of its own and takes a backup's
 * name only once whole: one cut by the end of the app is never taken for a good one, and never
 * pushes a good one out.
 */
class ScheduledBackup(
    private val folder: BackupFolder,
    /** Kept on disk: the name being written directly, in a folder that cannot rename. */
    private val direct: Direct,
    private val sleep: (Long) -> Unit = Thread::sleep,
) {
    interface Direct {
        fun get(): String?
        fun set(name: String?)

        /** The newest backup that holds everything (PN-31). */
        var complete: String?
    }

    /**
     * [complete] false: something could not be taken; the last backup that has it all then stays, whatever [keep] says.
     * PN-27: [check] reads it back from the folder; it takes its name, and older ones go, only after that.
     */
    fun <T> run(name: String, keep: Int, complete: Boolean = true, check: (InputStream) -> T, content: (OutputStream) -> Unit): T {
        clean()
        val partial = name + PARTIAL
        var (proven, seen) = put(partial, check, content)
        if (!folder.rename(partial, name)) {
            runCatching { folder.delete(partial) }
            direct.set(name)
            put(name, check, content).let { (again, now) ->
                proven = again
                seen = now
            }
            direct.set(null)
        }
        // an older backup never goes for one that may not have arrived (DG-71)
        if (!proven) return seen
        // nothing noted yet (a first run of this version): the one before may be the last complete one
        val before = whole().filter { BackupRotation.isOurs(it) && it < name }.maxOrNull()
        if (complete) direct.complete = name else if (direct.complete == null) direct.complete = before
        // Only our own files of this form are ever deleted from the folder, and only whole ones count.
        BackupRotation.toDelete(whole().toList(), keep).filter { it != name && it != direct.complete }.forEach { old -> runCatching { folder.delete(old) } }
        return seen
    }

    private fun whole() = folder.list().filterValues { it == null || it > BackupArchive.HEADER_BYTES }.keys

    /** What a backup cut by the end of the app left. */
    private fun clean() {
        val names = folder.list().keys
        names.filter { it.endsWith(PARTIAL) && BackupRotation.isOurs(it.removeSuffix(PARTIAL)) }.forEach { runCatching { folder.delete(it) } }
        val cut = direct.get() ?: return
        if (cut in names) runCatching { folder.delete(cut) }
        direct.set(null)
    }

    /** Written, then read back: whether the folder gave back the same bytes (DG-71), and what [check] saw in them (PN-27). */
    private fun <T> put(name: String, check: (InputStream) -> T, content: (OutputStream) -> Unit): Pair<Boolean, T> =
        runCatching {
            val proven = folder.write(name, content)
            proven to ReadBack.of(sleep) { folder.read(name).use(check) }
        }.onFailure { runCatching { folder.delete(name) } }.getOrThrow()

    companion object {
        const val PARTIAL = ".partiel"
    }
}

/** PN-27: reading a backup just written. An online folder may need a moment before it gives back what it just took. */
object ReadBack {
    private const val READS = 3
    private const val PAUSE_MS = 2_000L

    fun <T> of(sleep: (Long) -> Unit = Thread::sleep, read: () -> T): T {
        repeat(READS - 1) { n ->
            try {
                return read()
            } catch (_: IOException) {
                sleep(PAUSE_MS * (n + 1))
            }
        }
        return read()
    }
}
