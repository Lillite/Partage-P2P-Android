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
import fr.lillite.partage.core.backup.BackupContent
import fr.lillite.partage.core.backup.Handover
import fr.lillite.partage.core.backup.KeptParts
import fr.lillite.partage.core.backup.Reception
import fr.lillite.partage.core.files.writeTextAtomically
import fr.lillite.partage.ed2k.MovedDownloads
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.io.File

/** The new phone's side of [Handovers]: what arrives, and where it goes. */
@Suppress("TooManyFunctions") // one passage, from its code to the restore
object HandoverArrival {
    private const val TAG = "Passage"
    private val progress = Handovers.current

    /** A passage goes on when its page is left. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + BackgroundErrors.handler("Passage"))
    private val receiving = java.util.concurrent.atomic.AtomicBoolean()

    /** The passage being received: where it asks, and what stops it. */
    private class Receiving(val client: Handover.Client, val reception: Reception)

    @Volatile private var current: Receiving? = null

    private val kept = MutableStateFlow(0L)

    /** PN-25: bytes received by a passage that was cut, waiting for the next one (0: none). */
    val waiting: StateFlow<Long> = kept

    /** Whether files are being received now, and what stopping does of them: an earlier version of the app on the old phone cannot go on later. */
    enum class Running { NO, KEEPS, LOSES }

    private val busy = MutableStateFlow(Running.NO)
    val running: StateFlow<Running> = busy

    /** A code read by the user. */
    private class Asked(val link: String)

    /** The last one, being received or waiting for the one before to stop. */
    private var asked: Asked? = null

    /** The user stops the passage; what came stays for the next one. */
    @Synchronized
    fun stop() {
        asked = null
        current?.reception?.stop()
    }

    @Synchronized private fun wanted(a: Asked) = asked === a

    @Synchronized
    private fun ended(a: Asked) {
        if (asked === a) asked = null
    }

    /** The user does not want what a cut passage received. */
    fun forget(context: Context) {
        if (!receiving.compareAndSet(false, true)) return
        try {
            Arrivals(marker(context), KeptParts(list(context))).clear()
            kept.value = 0
        } finally {
            receiving.set(false)
        }
    }

    /**
     * Fetches everything from [link], restores it, then restarts the app. The transfers wait beside
     * this phone's download folders until everything arrived, then take their place there, under
     * another name when a file of this phone already has theirs (PN-2).
     */
    @Synchronized
    fun receive(context: Context, engines: Engines, prefs: Prefs, link: String) {
        // the code read again while the passage waits for the old phone, back under another address
        val offer = Handover.Offer.parse(link)
        current?.let { now ->
            if (offer != null && !now.reception.stopped && offer.key.contentEquals(now.client.offer.key)) {
                now.client.offer = offer
                now.client.cut()
                return
            }
        }
        // the same code again, or one that says nothing while another is being received
        if (asked != null && (offer == null || asked?.link == link)) return
        // another code: what came with the one before is taken up by this one
        stop()
        val mine = Asked(link).also { asked = it }
        scope.launch {
            try {
                while (!receiving.compareAndSet(false, true)) kotlinx.coroutines.delay(100)
                try {
                    if (wanted(mine) && fetch(context, engines, prefs, link, { wanted(mine) })) kotlinx.coroutines.withContext(Dispatchers.IO) { Backups.restart(context) }
                } finally {
                    receiving.set(false)
                }
            } finally {
                ended(mine)
            }
        }
    }

    /** PN-25: what a cut passage received goes after its seven days, even when the app never stops. */
    fun cleanExpired(context: Context) {
        if (KeptParts(list(context)).expired) cleanLeftovers(context)
    }

    /** Deletes what a passage cut by the end of the app left (PN-12). */
    fun cleanLeftovers(context: Context) {
        if (!receiving.compareAndSet(false, true)) return
        try {
            val parts = KeptParts(list(context))
            Arrivals.takeBack(marker(context), parts)
            Arrivals.clean(marker(context), parts.folders)
            if (parts.empty) parts.forget()
            kept.value = parts.bytes
            File(context.filesDir, "passage").listFiles { f -> f.name.startsWith("recu-") }.orEmpty().forEach { it.delete() }
        } finally {
            receiving.set(false)
        }
    }

    /** The restore of the passage is ready, whatever happened after: the files received belong to its downloads (PN-3). */
    fun keepArrived(context: Context) = noted(context) { Arrivals.keepPlaced(marker(context)) }

    /** A list that cannot be written (full storage) goes: it would delete what now belongs to the downloads. */
    private fun noted(context: Context, write: () -> Unit) {
        runCatching(write).onFailure {
            Journal.w(TAG, "Liste des fichiers reçus non réécrite, effacée", it)
            marker(context).delete()
        }
    }

    private fun spool(context: Context, n: Int) = File(context.filesDir, "passage/recu-$n").also { it.parentFile?.mkdirs() }

    private fun list(context: Context) = File(context.filesDir, "passage/reprise.jsonl")

    /** The name this phone gives itself to the old one, the same after the app was stopped. */
    private fun device(context: Context): String {
        val f = File(context.filesDir, "passage/appareil.txt")
        runCatching { f.readText() }.getOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
        return Handover.newToken().also { name ->
            f.parentFile?.mkdirs()
            runCatching { f.writeTextAtomically(name) }
        }
    }

    private fun marker(context: Context) = File(context.filesDir, "passage/recus.txt")

    /** True when the app must restart: everything was moved here, and put in place by [restore]. */
    internal fun fetch(
        context: Context, engines: Engines, prefs: Prefs, link: String, wanted: () -> Boolean = { true },
        restore: (BackupContent) -> Unit = { Restores.prepare(context, engines, prefs, it, keepOwn = false) },
    ): Boolean {
        val parts = KeptParts(list(context))
        Arrivals.takeBack(marker(context), parts)
        val arrivals = Arrivals(marker(context), parts)
        val big = LinkedHashMap<String, File>()
        return runCatching {
            val offer = Handover.Offer.parse(link) ?: error(appText(R.string.sv_passage_code))
            val c = Handover.Client(offer, device = device(context))
            val r = Reception(c, parts)
            current = Receiving(c, r)
            // stopped just before
            if (!wanted()) r.stop()
            busy.value = if (c.pieces) Running.KEEPS else Running.LOSES
            r.onWaiting = { if (it) progress.value = Handovers.Progress(appText(R.string.reprise_sans_reponse)) }
            progress.value = Handovers.Progress(appText(R.string.sv_connexion_appareil))
            val items = r.again(c::list)
            val total = items.sumOf { it.size }
            if (offer.mode != "sync") prepare(context, engines, arrivals, parts, c, items)
            val small = Incoming(context, engines, c, r, arrivals, big).receive(items, Follow(r, total, items.sumOf { parts.here(it) }))
            if (offer.mode == "sync") {
                Syncs.apply(engines, prefs, small)
                c.send("fusion", BackupArchive.zip(Syncs.collect(engines, prefs)))
                c.finish()
                progress.value = Handovers.Progress(appText(R.string.sv_synchro_faite), total, total, finished = true)
            } else {
                val placed = arrivals.settle(PartSuffix.SUFFIX, MovedTorrents::isPartsFile)
                val mine = runCatching { attached(engines, placed, small) }.onFailure { arrivals.undo() }.getOrThrow()
                // PN-3: everything of the backup is ready for the next start, or nothing of this phone changed
                runCatching { restore(BackupContent(mine, big)) }.onFailure { arrivals.undo() }.getOrThrow()
                // from here on the files received are those of the downloads put back: never deleted
                noted(context, arrivals::done)
                parts.forget()
                // only now: until everything is in place here, the old phone keeps its own
                if (!c.finish()) Journal.w(TAG, "L'ancien téléphone n'a pas pu être prévenu de la fin du passage")
                progress.value = Handovers.Progress(appText(R.string.sv_tout_recupere), total, total, finished = true)
            }
            offer.mode != "sync"
        }.also {
            current = null
            busy.value = Running.NO
            // PN-25: cut, what came waits for the next passage
            runCatching { if (it.isSuccess) Arrivals.clean(marker(context), parts.folders) else arrivals.leave() }
            kept.value = parts.bytes
            big.values.forEach { it.delete() }
        }.getOrElse { e ->
            Journal.w(TAG, "Passage interrompu", e)
            progress.value = Handovers.Progress(appText(R.string.sv_interrompu), error = e.message ?: e.javaClass.simpleName)
            false
        }
    }

    /** Receives each thing of an offer: the small parts of the backup in memory, the [big] ones and the files on the storage. */
    private class Incoming(
        private val context: Context, private val engines: Engines, private val c: Handover.Client, private val r: Reception,
        private val arrivals: Arrivals, private val big: MutableMap<String, File>,
    ) {
        /** One file for each big part, those found in the same backup included. */
        private var spooled = 0

        private fun spool() = spool(context, spooled++)

        fun receive(items: List<Handover.Item>, follow: Follow): Map<String, ByteArray> {
            var small = emptyMap<String, ByteArray>()
            items.forEachIndexed { i, item ->
                follow.now(item)
                when {
                    item.name == "sauvegarde" -> {
                        small = backup(item, i)
                        follow.whole(item)
                    }

                    // PN-15: the big parts of the backup come as files
                    item.name.removePrefix(Handovers.BIG) in Backups.BIG_PARTS -> {
                        val f = spool()
                        big[item.name.removePrefix(Handovers.BIG)] = f
                        r.fetchWhole(item, i, f)
                        follow.whole(item)
                    }

                    item.name.startsWith("transferts/") -> transferTarget(engines, item.name)?.let { (base, to) -> file(item, i, base, to, follow) }
                }
            }
            return small
        }

        private fun backup(item: Handover.Item, i: Int): Map<String, ByteArray> {
            require(item.size in 0..BackupArchive.MAX_BYTES) { appText(R.string.sv_passage_trop_grande) }
            val bo = java.io.ByteArrayOutputStream()
            r.again {
                bo.reset()
                c.fetch(item, i, bo)
            }
            // an earlier version sends the big parts in it
            val read = BackupArchive.unzip(bo.toByteArray().inputStream(), Backups.BIG_PARTS::contains, ::spool)
            big += read.files
            return read.parts
        }

        private fun file(item: Handover.Item, i: Int, base: File, to: File, follow: Follow) {
            if (c.pieces) {
                arrivals.waiting(item, to, base)
                r.fetch(item, i)
            } else {
                val f = arrivals.waiting(item.name, to, base)
                r.fetchWhole(item, i, f)
                follow.whole(item)
            }
        }
    }

    /** What of a cut passage is still of use for this one; the rest goes, and the room is checked. */
    private fun prepare(context: Context, engines: Engines, arrivals: Arrivals, parts: KeptParts, c: Handover.Client, items: List<Handover.Item>) {
        Arrivals.clean(marker(context), parts.folders)
        val bases = items.associate { it.name to transferTarget(engines, it.name)?.first?.path }
        parts.only { c.pieces && it.base == bases[it.name] }
        checkRoom(context, engines, arrivals, items.map { it.copy(size = it.size - parts.here(it)) })
        if (c.pieces) runCatching { c.already(items.count { parts.complete(it) }) }
    }

    /** The progress on screen, at most a few times per second. */
    private class Follow(reception: Reception, private val total: Long, private var done: Long) {
        private var text = ""
        private var said = 0L
        private var cut = false

        init {
            reception.onBytes = {
                done += it
                say(false)
            }
            reception.onWaiting = { w ->
                if (w != cut) {
                    cut = w
                    say(true)
                }
            }
        }

        fun now(item: Handover.Item) {
            text = appText(R.string.sv_recu, item.name.substringAfterLast('/'))
            say(false)
        }

        fun whole(item: Handover.Item) {
            done += item.size
        }

        private fun say(at: Boolean) {
            val t = System.nanoTime()
            if (!at && t - said < EVERY_NS) return
            said = t
            progress.value = Handovers.Progress(if (cut) appText(R.string.reprise_coupure) else text, done.coerceAtMost(total), total)
        }
    }

    private const val EVERY_NS = 200_000_000L

    /** Refuses before the first byte what this phone cannot hold (PN-12). The backup itself is there twice: received, then ready to be put in place. */
    private fun checkRoom(context: Context, engines: Engines, arrivals: Arrivals, items: List<Handover.Item>) {
        val storage = context.getSystemService(android.os.storage.StorageManager::class.java)
        val sizes = items.groupBy { if (it.name.startsWith("transferts/")) transferTarget(engines, it.name)?.first else context.filesDir }
        val known = sizes.entries.mapNotNull { (base, list) -> base?.let { it to list.sumOf(Handover.Item::size) * if (it == context.filesDir) 2 else 1 } }.toMap()
        val missing = arrivals.missing(known) { dir -> runCatching { storage.getUuidForPath(dir) }.getOrDefault(dir) }
        if (missing > 0) {
            error(appText(R.string.panne_passage_place, formatSize(context, known.values.sum()), formatSize(context, missing)))
        }
    }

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
                file.startsWith("ed2k/") && MovedDownloads.isMemory(file.substringAfter('/')) -> MovedDownloads.attachFinished(bytes, byPath)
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
}

private fun formatSize(context: Context, bytes: Long) = android.text.format.Formatter.formatFileSize(context, bytes)
