package fr.lillite.partage.core.backup

import java.io.OutputStream

/** The folder the user chose for the scheduled backups. */
interface BackupFolder {
    /** File names → their size, null when the folder does not say. */
    fun list(): Map<String, Long?>

    fun write(name: String, content: (OutputStream) -> Unit)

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
) {
    interface Direct {
        fun get(): String?
        fun set(name: String?)

        /** The newest backup that holds everything (PN-31). */
        var complete: String?
    }

    /** [complete] false: something could not be taken; the last backup that has it all then stays, whatever [keep] says. */
    fun run(name: String, keep: Int, complete: Boolean = true, content: (OutputStream) -> Unit) {
        clean()
        val partial = name + PARTIAL
        put(partial, content)
        if (!folder.rename(partial, name)) {
            runCatching { folder.delete(partial) }
            direct.set(name)
            put(name, content)
            direct.set(null)
        }
        // nothing noted yet (a first run of this version): the one before may be the last complete one
        val before = folder.list().keys.filter { BackupRotation.isOurs(it) && it < name }.maxOrNull()
        if (complete) direct.complete = name else if (direct.complete == null) direct.complete = before
        // Only our own files of this form are ever deleted from the folder, and only whole ones count.
        val whole = folder.list().filterValues { it == null || it > BackupArchive.HEADER_BYTES }.keys
        BackupRotation.toDelete(whole.toList(), keep).filter { it != name && it != direct.complete }.forEach { old -> runCatching { folder.delete(old) } }
    }

    /** What a backup cut by the end of the app left. */
    private fun clean() {
        val names = folder.list().keys
        names.filter { it.endsWith(PARTIAL) && BackupRotation.isOurs(it.removeSuffix(PARTIAL)) }.forEach { runCatching { folder.delete(it) } }
        val cut = direct.get() ?: return
        if (cut in names) runCatching { folder.delete(cut) }
        direct.set(null)
    }

    private fun put(name: String, content: (OutputStream) -> Unit) {
        runCatching {
            folder.write(name, content)
        }.onFailure { e ->
            runCatching { folder.delete(name) }
            throw e
        }
    }

    companion object {
        const val PARTIAL = ".partiel"
    }
}
