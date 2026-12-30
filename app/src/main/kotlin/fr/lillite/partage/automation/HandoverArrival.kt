package fr.lillite.partage.automation

import android.content.Context
import fr.lillite.partage.Engines
import fr.lillite.partage.Prefs
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.MovedTorrents
import fr.lillite.partage.bittorrent.PartSuffix
import fr.lillite.partage.core.BackgroundErrors
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.backup.Arrivals
import fr.lillite.partage.core.backup.BackupArchive
import fr.lillite.partage.core.backup.Handover
import fr.lillite.partage.core.files.writeBytesAtomically
import fr.lillite.partage.ed2k.MovedDownloads
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.io.File

/** The new phone's side of [Handovers]: what arrives, and where it goes. */
object HandoverArrival {
    private const val TAG = "Passage"
    private val progress = Handovers.current

    /** A passage goes on when its page is left. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + BackgroundErrors.handler("Passage"))
    private val receiving = java.util.concurrent.atomic.AtomicBoolean()

    /**
     * Fetches everything from [link], restores it, then restarts the app. The transfers wait beside
     * this phone's download folders until everything arrived, then take their place there, under
     * another name when a file of this phone already has theirs (PN-2).
     */
    fun receive(context: Context, engines: Engines, prefs: Prefs, link: String) {
        if (!receiving.compareAndSet(false, true)) return
        scope.launch {
            try {
                if (fetch(context, engines, prefs, link)) kotlinx.coroutines.withContext(Dispatchers.IO) { Backups.restart(context) }
            } finally {
                receiving.set(false)
            }
        }
    }

    /** Deletes what a passage cut by the end of the app left (PN-12). */
    fun cleanLeftovers(context: Context) {
        if (!receiving.get()) Arrivals.clean(marker(context))
    }

    private fun marker(context: Context) = File(context.filesDir, "passage/recus.txt")

    /** True when the app must restart: everything was moved here, and put in place by [restore]. */
    internal fun fetch(
        context: Context, engines: Engines, prefs: Prefs, link: String,
        restore: (Map<String, ByteArray>) -> Unit = { Backups.restore(context, engines, prefs, it) },
    ): Boolean {
        val arrivals = Arrivals(marker(context))
        return runCatching {
            val offer = Handover.Offer.parse(link) ?: error("Code QR non reconnu ou hors du réseau local")
            val c = Handover.Client(offer)
            progress.value = Handovers.Progress("Connexion à l'autre appareil…")
            arrivals.clear()
            val items = c.list()
            val total = items.sumOf { it.size }
            if (offer.mode != "sync") checkRoom(context, engines, arrivals, items)
            var done = 0L
            var parts = emptyMap<String, ByteArray>()
            items.forEachIndexed { i, item ->
                progress.value = Handovers.Progress("Reçu : ${item.name.substringAfterLast('/')}", done, total)
                when {
                    item.name == "sauvegarde" -> {
                        require(item.size in 0..BackupArchive.MAX_BYTES) { "Sauvegarde trop grande" }
                        val bo = java.io.ByteArrayOutputStream()
                        c.fetch(item, i, bo)
                        parts = BackupArchive.unzip(bo.toByteArray())
                    }

                    item.name.startsWith("transferts/") -> transferTarget(engines, item.name)?.let { (base, to) ->
                        c.fetchToFile(item, i, arrivals.waiting(item.name, to, base))
                    }
                }
                done += item.size
            }
            if (offer.mode == "sync") {
                Syncs.apply(engines, prefs, parts)
                c.send("fusion", BackupArchive.zip(Syncs.collect(engines, prefs)))
                c.finish()
                progress.value = Handovers.Progress("Synchronisation faite dans les deux sens", total, total, finished = true)
            } else {
                val placed = arrivals.settle(PartSuffix.SUFFIX, MovedTorrents::isPartsFile)
                val mine = runCatching { attached(engines, placed, parts) }.onFailure { arrivals.undo() }.getOrThrow()
                // from here on the files received are those of the downloads put back: never deleted
                arrivals.done()
                restore(mine)
                // only now: until everything is in place here, the old phone keeps its own
                if (!c.finish()) Journal.w(TAG, "L'ancien téléphone n'a pas pu être prévenu de la fin du passage")
                progress.value = Handovers.Progress("Tout est récupéré : l'appli redémarre", total, total, finished = true)
            }
            offer.mode != "sync"
        }.also { runCatching { arrivals.clear() } }.getOrElse { e ->
            Journal.w(TAG, "Passage interrompu", e)
            progress.value = Handovers.Progress("Interrompu", error = e.message ?: e.javaClass.simpleName)
            false
        }
    }

    /** Refuses before the first byte what this phone cannot hold (PN-12). */
    private fun checkRoom(context: Context, engines: Engines, arrivals: Arrivals, items: List<Handover.Item>) {
        val storage = context.getSystemService(android.os.storage.StorageManager::class.java)
        val sizes = items.groupBy { if (it.name.startsWith("transferts/")) transferTarget(engines, it.name)?.first else context.filesDir }
        val known = sizes.entries.mapNotNull { (base, list) -> base?.let { it to list.sumOf(Handover.Item::size) } }.toMap()
        val missing = arrivals.missing(known) { dir -> runCatching { storage.getUuidForPath(dir) }.getOrDefault(dir) }
        if (missing > 0) {
            error(appText(R.string.panne_passage_place, formatSize(context, known.values.sum()), formatSize(context, missing)))
        }
    }

    private fun formatSize(context: Context, bytes: Long) = android.text.format.Formatter.formatFileSize(context, bytes)

    /** The saved transfers of [parts], attached to the files received, now [placed]. */
    private fun attached(engines: Engines, placed: Map<String, File>, parts: Map<String, ByteArray>): Map<String, ByteArray> {
        val there = parts[Handovers.PATHS_PART]?.let { Json.decodeFromString(Handovers.PATHS, String(it)) }.orEmpty()
        val mine = parts - Handovers.PATHS_PART
        // no transfer came with the settings: files copied here by other means are found where they are
        if (placed.isEmpty()) return mine
        // an earlier version does not say where its files were: in the same folder as here
        val byPath = placed.entries.associate { (name, f) -> (there[name] ?: transferTarget(engines, name)!!.second.path) to f }
        // two eMule downloads whose file did not come never get the same name (each has two saved states)
        val promised = HashMap<File, String>()
        fun free(f: File, id: String) = Arrivals.freeName(f) { promised.getOrDefault(it, id) != id }.also { promised[it] = id }
        return mine.mapValues { (name, bytes) ->
            val file = name.substringAfter('/')
            when {
                !name.startsWith("fichiers/") -> bytes
                file.startsWith("bittorrent/") && MovedTorrents.isState(file.substringAfter('/')) -> MovedTorrents.attach(bytes, byPath) { f, taken -> Arrivals.freeName(f, PartSuffix.SUFFIX, taken) }
                file.startsWith("ed2k/") && MovedDownloads.isState(file.substringAfter('/')) -> MovedDownloads.attach(bytes, byPath) { free(it, file.substringBeforeLast('.')) }
                else -> bytes
            }
        } + folders(mine, engines.emuleFolder())
    }

    /** eMule only takes back downloads kept in a folder it knows: [here], where they are, may not be the one of the old phone's settings. */
    private fun folders(parts: Map<String, ByteArray>, here: File): Map<String, ByteArray> {
        val known = parts[FOLDERS_PART]?.let { String(it).lines() }.orEmpty().filter { it.isNotBlank() && it != here.absolutePath }
        return mapOf(FOLDERS_PART to (known + here.absolutePath).joinToString("\n", postfix = "\n").toByteArray())
    }

    private const val FOLDERS_PART = "fichiers/ed2k/${fr.lillite.partage.ed2k.Ed2kEngine.FOLDERS_FILE}"

    /** Where the file [name] of an offer goes on this phone: the download folder, and its place inside. */
    private fun transferTarget(engines: Engines, name: String): Pair<File, File>? {
        val base = when {
            name.startsWith("transferts/bt/") -> engines.btFolder()
            name.startsWith("transferts/ed2k/") -> engines.emuleFolder()
            else -> return null
        }
        val f = File(base, name.substringAfter('/').substringAfter('/'))
        return (base to f).takeIf { f.canonicalPath.startsWith(base.canonicalPath + File.separator) }
    }

    /** A transfer file that came inside a backup (small ones only). */
    fun placeTransfer(context: Context, engines: Engines, name: String, bytes: ByteArray) {
        val (_, f) = transferTarget(engines, name) ?: return
        f.writeBytesAtomically(bytes)
    }
}
