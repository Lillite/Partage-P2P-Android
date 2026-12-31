package fr.lillite.partage.core.backup

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.writeAtomically
import fr.lillite.partage.core.files.writeTextAtomically
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.OutputStream

/**
 * A restore that is whole or did not happen (PN-3). Everything is first written in [dir], beside the
 * files in use; [ready] is the moment it counts. A failure before leaves the phone as it was; an
 * end of the app after is made up for at the next start: [apply] can always be done again.
 *
 * [seal] and [open] protect what is not a file of the app ([keep]): it holds secrets.
 */
class StagedRestore(
    private val root: File,
    private val seal: (ByteArray) -> ByteArray,
    private val open: (ByteArray) -> ByteArray,
    private val dir: File = File(root, FOLDER),
) {
    /** [files]: name here → place under [root]; [kept]: name here → name of the part. */
    @Serializable
    private data class Plan(val files: Map<String, String> = emptyMap(), val kept: Map<String, String> = emptyMap(), val missing: List<String> = emptyList(), val tries: Int = 0)

    private val marker = File(dir, "pret.json")
    private val files = LinkedHashMap<String, String>()
    private val kept = LinkedHashMap<String, String>()
    private val missing = ArrayList<String>()

    /** A restore waits to be put in place. */
    val isReady: Boolean get() = marker.isFile

    /** Where [rel] goes, refused outside [root]. */
    fun target(rel: String): File {
        val f = File(root, rel).canonicalFile
        require(f.path.startsWith(root.canonicalPath + File.separator)) { rel }
        return f
    }

    /** One file of the app, as it will be on disk. */
    fun file(rel: String, write: (OutputStream) -> Unit) {
        target(rel)
        val name = "f" + files.size
        File(dir, name).writeAtomically(write = write)
        files[name] = rel
    }

    /** Whether [keep] can be used: a phone whose Keystore is out of order cannot, one that is busy is waited for. */
    fun canSeal(): Boolean = WAITS_MS.any { wait ->
        Thread.sleep(wait)
        runCatching { seal(byteArrayOf(1)) }.isSuccess
    }

    /** A part that a store of the app takes in itself. */
    fun keep(part: String, bytes: ByteArray) {
        val name = "p" + kept.size
        val sealed = seal(bytes)
        File(dir, name).writeAtomically { it.write(sealed) }
        kept[name] = part
    }

    /** [part] cannot be put back: said to the user at the end. */
    fun miss(part: String) {
        missing += part
    }

    /** From here on the restore will be done, whatever happens to the app. */
    fun ready() = marker.writeTextAtomically(Json.encodeToString(Plan(files, kept, missing)))

    /** Puts the files in place. Each is moved whole; one that cannot be is told by [parts] at the end. */
    fun placeFiles(before: (File) -> Unit = {}) {
        val plan = plan()
        val failed = plan.files.filter { (name, rel) ->
            val from = File(dir, name)
            // already moved by a start that was cut
            from.isFile && runCatching {
                val to = target(rel)
                to.parentFile?.mkdirs()
                before(to)
                if (!from.renameTo(to)) {
                    to.delete()
                    check(from.renameTo(to)) { "déplacement refusé" }
                }
            }.onFailure { Journal.w(TAG, "Fichier non remis en place : $rel (${it.message})") }.isFailure
        }
        if (failed.isEmpty()) return
        // noted first: without the room to write it, they stay here for the next start and are not forgotten
        marker.writeTextAtomically(Json.encodeToString(plan.copy(files = plan.files - failed.keys, missing = plan.missing + failed.values)))
        failed.keys.forEach { File(dir, it).delete() }
    }

    /**
     * Hands [part] over to [take], once: true when it was there and taken. One that does not open now
     * (the Keystore of a phone that just started may be busy) waits for the next start.
     */
    fun give(part: String, take: (ByteArray) -> Unit): Boolean {
        val plan = plan()
        val name = plan.kept.entries.firstOrNull { it.value == part }?.key ?: return false
        val f = File(dir, name)
        if (!f.isFile) return false
        val bytes = WAITS_MS.firstNotNullOfOrNull { wait ->
            Thread.sleep(wait)
            runCatching { open(f.readBytes()) }.getOrNull()
        }
        if (bytes == null) {
            Journal.w(TAG, "Élément qui ne s'ouvre pas encore : $part")
            return false
        }
        val done = runCatching { take(bytes) }.onFailure { Journal.w(TAG, "Élément non restauré : $part (${it.message})") }.isSuccess
        if (!done) marker.writeTextAtomically(Json.encodeToString(plan.copy(kept = plan.kept - name, missing = plan.missing + part)))
        f.delete()
        return done
    }

    /** Everything is in place: nothing waits any more. Returns what could not be put back; null when the next start must go on. */
    fun finish(): List<String>? {
        val plan = plan()
        // files too: [placeFiles] may have been stopped by a full storage
        val waiting = (plan.files + plan.kept).filterKeys { File(dir, it).isFile }.values
        if (waiting.isNotEmpty() && plan.tries < MAX_TRIES) {
            marker.writeTextAtomically(Json.encodeToString(plan.copy(tries = plan.tries + 1)))
            return null
        }
        clear()
        return plan.missing + waiting
    }

    /** Forgets a restore that was not [ready], or is done. */
    fun clear() {
        // the marker first: a folder half deleted is never taken for a restore to do
        if (marker.exists() && !marker.delete()) return
        dir.deleteRecursively()
    }

    private fun plan(): Plan = runCatching { Json.decodeFromString<Plan>(marker.readText()) }.getOrDefault(Plan())

    companion object {
        /** Under the app's private folder, never in a backup. */
        const val FOLDER = "restauration"
        private const val MAX_TRIES = 3
        private val WAITS_MS = longArrayOf(0, 50, 200, 500).toList()
        private const val TAG = "Sauvegarde"
    }
}
