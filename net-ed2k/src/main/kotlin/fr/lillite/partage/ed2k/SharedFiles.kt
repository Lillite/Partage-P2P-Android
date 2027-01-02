package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.writeBytesAtomically
import fr.lillite.partage.core.files.writeTextAtomically
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/** A file that can be shared: a plain file, or a document the user granted (content://). */
interface ShareSource {
    /** Stable address: file path or content URI. */
    val path: String
    val name: String
    val size: Long
    val modified: Long
    /** Opens the data for reading; the caller closes it. */
    fun open(): FileChannel
}

class FileShareSource(val file: File) : ShareSource {
    override val path: String get() = file.absolutePath
    override val name: String get() = file.name
    override val size: Long get() = file.length()
    override val modified: Long get() = file.lastModified()
    override fun open(): FileChannel = RandomAccessFile(file, "r").channel
}

/** Shared folders and the rules for picking files in them. */
object ShareScan {
    /** Files of [dirs] (and their sub-folders if [recursive]); hidden files and [exclude] patterns are left out. */
    fun files(dirs: List<File>, recursive: Boolean, exclude: List<String>, skip: Set<String> = emptySet()): List<ShareSource> {
        val patterns = exclude.map { it.trim() }.filter { it.isNotEmpty() }.map { glob(it) }
        val out = ArrayList<ShareSource>()
        val seen = HashSet<String>()
        fun walk(d: File, depth: Int) {
            val list = d.listFiles() ?: return
            for (f in list) {
                if (f.name.startsWith(".")) continue
                if (f.isDirectory) { if (recursive && depth < 32) walk(f, depth + 1); continue }
                if (!f.isFile || f.length() <= 0) continue
                val path = f.absolutePath
                if (path in skip || !seen.add(f.canonicalPath)) continue
                if (patterns.any { it.matches(f.name) }) continue
                out += FileShareSource(f)
            }
        }
        dirs.forEach { if (it.isDirectory) walk(it, 0) }
        return out
    }

    /** "*.part", "Thumbs.db", "*sample*": * is any text, ? one character, case ignored. */
    fun glob(p: String): Regex = Regex(
        "^" + p.map { c -> when (c) { '*' -> ".*"; '?' -> "."; else -> Regex.escape(c.toString()) } }.joinToString("") + "$",
        RegexOption.IGNORE_CASE,
    )

    /** Partial and system files no client should get. */
    val DEFAULT_EXCLUDE = listOf("*.part", "*.part.met", "*.tmp", "*.crdownload", "*.!qB", "Thumbs.db", "desktop.ini", ".nomedia")
}

/** Hashing in progress, for the Shared screen. */
data class HashingState(val name: String, val done: Long, val size: Long, val waiting: Int, val paused: Boolean, val checking: Boolean = false, val stoppable: Boolean = false)

/** A shared file with its live upload figures (whole life and this session). */
class SharedEntry(@Volatile var known: KnownFile, val source: ShareSource) {
    val requests = AtomicLong(known.requests)
    val accepts = AtomicLong(known.accepts)
    val transferred = AtomicLong(known.transferred)
    val sessionRequests = AtomicLong()
    val sessionAccepts = AtomicLong()
    val sessionTransferred = AtomicLong()
    @Volatile var lastRequest = known.lastRequest
    /** Clients waiting for this file (filled by the upload queue), for the auto priority. */
    @Volatile var queued = 0
    /** Other sources the network knows for this file (Kad), -1 while unknown: see [Rarity]. */
    @Volatile var networkSources = -1

    fun snapshot() = known.copy(
        requests = requests.get(), accepts = accepts.get(), transferred = transferred.get(), lastRequest = lastRequest,
    )
}

/**
 * The files we share: found by [scanner], hashed once in the background (MD4 + AICH,
 * remembered in known.met), then offered to servers and served to clients.
 */
class SharedFiles(
    private val dataDir: File,
    private val scanner: () -> List<ShareSource>,
    /** False pauses hashing (for instance off the charger). */
    private val hashAllowed: () -> Boolean = { true },
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
    /** ED-98: days between two checks of a shared file, 0 while none may run (turned off, off the charger). */
    private val recheckDays: () -> Int = { 0 },
) {
    private val knownFile = File(dataDir, "known.met")
    /** Every hash we know, by path, even of files no longer shared (cheap re-share). */
    private val cache = ConcurrentHashMap<String, KnownFile>()
    private val byHash = ConcurrentHashMap<String, SharedEntry>()
    private val queue = LinkedBlockingDeque<ShareSource>()
    private val queuedPaths = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var running = false
    @Volatile private var dirty = false

    /** Paths the last scan allowed: a file taken out while it waits or is being hashed is never shared (CM-3). */
    private var allowed: Set<String> = emptySet()
    private val liveLock = Any()
    private var worker: Thread? = null

    private val _files = MutableStateFlow<List<SharedEntry>>(emptyList())
    /** Shared files, ready to serve (hashed). */
    val files: StateFlow<List<SharedEntry>> = _files.asStateFlow()
    private val _hashing = MutableStateFlow<HashingState?>(null)
    val hashing: StateFlow<HashingState?> = _hashing.asStateFlow()
    private val _damaged = MutableStateFlow<List<DamagedFile>>(emptyList())
    /** ED-98: files of the shared folders found damaged, no longer shared. */
    val damaged: StateFlow<List<DamagedFile>> = _damaged.asStateFlow()
    private val damagedSources = ConcurrentHashMap<String, ShareSource>()
    /** Called when the shared list changes (to offer it again to the servers). */
    @Volatile var onChange: () -> Unit = {}

    fun get(md4Hex: String): SharedEntry? = byHash[md4Hex]

    /** AICH block hashes of the shared files (eMule's known2_64.met). */
    val aichStore = AichStore(File(dataDir, "aich"))

    fun start() {
        if (running) return
        running = true
        runCatching { if (knownFile.isFile) KnownMet.read(knownFile.readBytes()).filter { it.path.isNotEmpty() }.forEach { cache[it.path] = it } }
            .onFailure { Journal.w(TAG, "known.met illisible, tout sera haché de nouveau : ${it.message}") }
        worker = Thread({ hashLoop() }, "ed2k-hash").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
        rescan()
    }

    fun stop() {
        running = false
        worker?.interrupt()
        worker = null
        save(force = true)
    }

    private val scanLock = Any()
    private val scansAsked = AtomicLong()
    private var scansDone = 0L

    /**
     * Lists the shared folders again: new files are hashed, gone ones leave the list. One reading at a time:
     * a long one begun before a folder was held back or removed never puts its files back (CM-3). Returns
     * once a reading begun after this call is over.
     */
    fun rescan() {
        val mine = scansAsked.incrementAndGet()
        synchronized(scanLock) {
            if (scansDone >= mine) return // a reading begun after this call has just ended
            val covers = scansAsked.get()
            scan()
            scansDone = covers
        }
    }

    private fun scan() {
        val sources = runCatching { scanner() }.onFailure { Journal.w(TAG, "Lecture des dossiers partagés impossible : ${it.message}") }.getOrNull() ?: return
        // before anything is queued: the hashing thread takes a file at once
        synchronized(liveLock) { allowed = sources.mapTo(HashSet()) { it.path } }
        val live = HashMap<String, SharedEntry>()
        val unhashed = ArrayList<ShareSource>()
        val bad = HashMap<String, ShareSource>()
        for (src in sources) {
            val k = hashed(src)
            when {
                k == null -> {
                    unhashed += src
                    if (queuedPaths.add(src.path)) queue.add(src)
                }

                k.badParts > 0 -> bad[src.path] = src

                else -> live[k.md4Hex] = byHash[k.md4Hex]?.takeIf { it.source.path == src.path }
                    ?: SharedEntry(k.copy(name = src.name), src).also { applyPendingNote(it) }
            }
        }
        val changed = synchronized(liveLock) {
            val before = byHash.keys.toSet()
            // hashed while this reading went on: already in the list, and it stays there
            unhashed.forEach { src -> hashed(src)?.let { k -> byHash[k.md4Hex]?.let { live.putIfAbsent(k.md4Hex, it) } } }
            keepOut(bad, live)
            byHash.keys.retainAll(live.keys)
            byHash.putAll(live)
            before != live.keys
        }
        publish()
        if (changed) onChange()
    }

    /** ED-98: the damaged files of this reading, with those found while it went on: they do not come back. */
    private fun keepOut(bad: MutableMap<String, ShareSource>, live: MutableMap<String, SharedEntry>) {
        live.values.filter { (cache[it.source.path]?.badParts ?: 0) > 0 }.forEach {
            bad[it.source.path] = it.source
            live.remove(it.known.md4Hex)
        }
        damagedSources.keys.retainAll(bad.keys)
        damagedSources.putAll(bad)
    }

    /** What we know of [src], null when it is new or has changed. */
    private fun hashed(src: ShareSource): KnownFile? = cache[src.path]?.takeIf { it.size == src.size && it.modified == src.modified }

    /** One change of a shared file at a time: a save at the same moment never writes it back as it was. */
    private fun change(e: SharedEntry, f: (KnownFile) -> KnownFile) = synchronized(liveLock) {
        e.known = f(e.known)
        cache[e.source.path] = e.snapshot()
    }

    fun setPriority(md4Hex: String, p: SharePriority) {
        val e = byHash[md4Hex] ?: return
        change(e) { it.copy(priority = p) }
        dirty = true
        publish()
    }

    /**
     * Our rating (0-5) and comment, published on Kad as the file's notes. A file still being
     * downloaded keeps its note here until it is complete and shared (eMule lets one rate a
     * part file too); meanwhile the note goes to the clients that ask us for its parts.
     */
    fun setNote(md4Hex: String, rating: Int, comment: String) {
        val hex = md4Hex.lowercase()
        val r = rating.coerceIn(0, 5)
        val c = comment.take(MAX_COMMENT)
        val e = byHash[hex]
        if (e == null) {
            synchronized(pendingNotes) {
                if (r == 0 && c.isBlank()) pendingNotes.remove(hex) else pendingNotes[hex] = r to c
                savePendingNotes()
            }
            onChange()
            return
        }
        change(e) { it.copy(rating = r, comment = c) }
        synchronized(pendingNotes) { if (pendingNotes.remove(hex) != null) savePendingNotes() }
        dirty = true
        publish()
        onChange()
    }

    /** Our note of a file, shared or still downloading: (rating, comment), or null. */
    fun noteFor(md4Hex: String): Pair<Int, String>? {
        val hex = md4Hex.lowercase()
        byHash[hex]?.known?.let { k -> return if (k.rating > 0 || k.comment.isNotBlank()) k.rating to k.comment else null }
        return synchronized(pendingNotes) { pendingNotes[hex] }
    }

    private val notesFile = File(dataDir, "notes-en-cours.tsv")
    /** Notes of files not shared yet (md4 -> rating, comment), saved as "md4 TAB rating TAB comment". */
    private val pendingNotes: MutableMap<String, Pair<Int, String>> = HashMap<String, Pair<Int, String>>().also(::readNotes)

    private fun readNotes(m: MutableMap<String, Pair<Int, String>>) {
        runCatching {
            if (notesFile.isFile) notesFile.readLines().forEach { line ->
                val p = line.split('\t', limit = 3)
                if (p.size == 3 && p[0].length == 32) m[p[0]] = (p[1].toIntOrNull() ?: 0).coerceIn(0, 5) to p[2].take(MAX_COMMENT)
            }
        }
    }

    /** A backup was put back. */
    fun reloadPendingNotes() = synchronized(pendingNotes) {
        pendingNotes.clear()
        readNotes(pendingNotes)
    }

    private fun savePendingNotes() {
        runCatching {
            dataDir.mkdirs()
            notesFile.writeTextAtomically(pendingNotes.entries.joinToString("") { (h, n) -> "$h\t${n.first}\t${n.second.replace('\n', ' ').replace('\t', ' ')}\n" })
        }
    }

    /** A file just shared takes the note given while it was downloading. */
    private fun applyPendingNote(e: SharedEntry) {
        val n = synchronized(pendingNotes) { pendingNotes.remove(e.known.md4Hex)?.also { savePendingNotes() } } ?: return
        if (e.known.rating == 0 && e.known.comment.isBlank()) {
            change(e) { it.copy(rating = n.first, comment = n.second) }
        }
    }

    /** Writes known.met (every few minutes and on stop). */
    fun save(force: Boolean = false) {
        synchronized(liveLock) { byHash.values.forEach { cache[it.source.path] = it.snapshot() } }
        if (!dirty && !force) return
        runCatching {
            dataDir.mkdirs()
            knownFile.writeBytesAtomically(KnownMet.write(cache.values.toList()))
            dirty = false
            aichStore.retain(cache.values.map { it.md4Hex }.toSet())
        }.onFailure { Journal.w(TAG, "known.met non sauvegardé : ${it.message}") }
    }

    fun markDirty() { dirty = true }

    /** Statistics and notes from another client's known.met (ED-65), by MD4: applied once each file is hashed here. */
    private val importedStats = ConcurrentHashMap<String, KnownFile>()

    /**
     * Takes the request and transfer counts, priority and notes of another client's known.met.
     * Hashes are never taken from it: a file is always hashed here (a wrong hash would send bad data).
     */
    fun importStats(list: List<KnownFile>): Int {
        list.forEach { importedStats[it.md4Hex] = it }
        val n = byHash.values.count { applyImported(it) }
        if (n > 0) { dirty = true; publish() }
        return list.size
    }

    private fun applyImported(e: SharedEntry): Boolean {
        val i = importedStats.remove(e.known.md4Hex) ?: return false
        e.requests.addAndGet(i.requests); e.accepts.addAndGet(i.accepts); e.transferred.addAndGet(i.transferred)
        change(e) { k ->
            k.copy(
                priority = if (k.priority == SharePriority.AUTO) i.priority else k.priority,
                rating = if (k.rating == 0) i.rating else k.rating,
                comment = k.comment.ifEmpty { i.comment },
            )
        }
        return true
    }

    private fun publish() {
        _files.value = byHash.values.sortedBy { it.known.name.lowercase() }
        _damaged.value = damagedSources.values.mapNotNull { src ->
            cache[src.path]?.takeIf { it.badParts > 0 }?.let { DamagedFile(src.path, src.name, it.size, it.md4Hex, it.badParts, it.parts.size.coerceAtLeast(1), it.checked) }
        }.sortedBy { it.name.lowercase() }
    }

    private fun hashLoop() {
        while (running) {
            val src = try {
                if (recheckAsked()) null
                else queue.poll() ?: if (recheckDue()) null else queue.poll(RECHECK_LOOK_MIN, TimeUnit.MINUTES)
            } catch (_: InterruptedException) { return }
            if (src == null || src === Wake) continue
            if (droppedIfTakenOut(src)) {
                if (queue.isEmpty()) _hashing.value = null
                continue
            }
            if (!hashAllowed()) {
                queue.addFirst(src)
                _hashing.value = HashingState(src.name, 0, src.size, queue.size, paused = true)
                // a check the user asks for does not wait for the charger
                try { asked.poll(30, TimeUnit.SECONDS)?.let(asked::addFirst) } catch (_: InterruptedException) { return }
                continue
            }
            val t0 = System.currentTimeMillis()
            try {
                val size = src.size
                val modified = src.modified
                val h = src.open().use { ch ->
                    Ed2kHasher.hash(ch, size, cancelled = { !running || !hashAllowed() }, paused = { Ed2kHasher.sharingPaused() }) { done ->
                        _hashing.value = HashingState(src.name, done, size, queue.size, paused = false)
                    }
                }
                queuedPaths.remove(src.path)
                // Changed while we read it: hash again later.
                if (src.size != size || src.modified != modified) { requeue(src); continue }
                val k = KnownFile(src.path, src.name, size, modified, h.md4, h.parts, h.aich, lastRequest = 0, checked = now())
                cache[src.path] = k
                if (h.blocks.isNotEmpty()) aichStore.save(k.md4Hex, h.blocks)
                synchronized(liveLock) { if (src.path in allowed) byHash.putIfAbsent(k.md4Hex, SharedEntry(k, src)) }
                if (importedStats.isNotEmpty()) byHash[k.md4Hex]?.let { applyImported(it) }
                byHash[k.md4Hex]?.let { applyPendingNote(it) }
                dirty = true
                Journal.i(TAG, "Haché : ${Journal.hidden(src.name)} (${fr.lillite.partage.core.Format.size(size)}, ${System.currentTimeMillis() - t0} ms)")
                publish()
                onChange()
            } catch (_: HashCancelledException) {
                requeue(src, front = true)
            } catch (e: Exception) {
                queuedPaths.remove(src.path)
                Journal.w(TAG, "Hachage impossible de ${Journal.hidden(src.name)} : ${e.message}")
            }
            if (queue.isEmpty()) { _hashing.value = null; save() }
        }
    }

    // ---- ED-98: shared files read again ----

    /** Paths the user asked to check, before any other. */
    private val asked = LinkedBlockingDeque<String>()
    /** Files that could not be read again, and when: tried again a day later. */
    private val unread = HashMap<String, Long>()

    /** Checks these files as soon as the one being read is done, charger or not. */
    fun recheck(paths: List<String>) {
        stopAsked = false
        asked.addAll(paths.filter { it !in asked })
        queue.addFirst(Wake)
    }

    @Volatile private var stopAsked = false

    /** Gives up the checks asked with [recheck], the one going on included. */
    fun stopRecheck() {
        asked.clear()
        stopAsked = true
    }

    /** Shares a damaged file as it is now: another file, with its own hash. */
    fun shareAsNew(path: String) {
        val src = synchronized(liveLock) { damagedSources.remove(path)?.also { cache.remove(path) } } ?: return
        dirty = true
        publish()
        if (queuedPaths.add(path)) queue.add(src)
    }

    /** Reads again one file the user asked for; false when there is none. */
    private fun recheckAsked(): Boolean {
        val path = asked.poll() ?: return false
        val src = damagedSources[path] ?: byHash.values.firstOrNull { it.source.path == path }?.source
        if (src != null) recheck(src, byUser = true, cancelled = { !running || stopAsked })
        if (asked.isEmpty()) _hashing.value = null
        return true
    }

    /** Reads again the file checked longest ago, if it is due; false when there is nothing to do. */
    private fun recheckDue(): Boolean {
        val days = recheckDays()
        if (days <= 0) return false
        val t = now()
        for (e in byHash.values) if (e.known.checked == 0L || abs(e.known.checked) > t) noteCheck(e, ShareRecheck.firstDate(e.known, days, t))
        unread.values.removeIf { t - it >= ShareRecheck.DAY }
        val e = byHash.values.filter { ShareRecheck.due(it.known, days, t) && it.source.path !in unread }.minByOrNull { abs(it.known.checked) } ?: return false
        recheck(e.source, byUser = false, cancelled = { !running || recheckDays() <= 0 || asked.isNotEmpty() })
        _hashing.value = null
        return true
    }

    private fun noteCheck(e: SharedEntry, at: Long, bad: Int = 0) {
        change(e) { it.copy(checked = at, badParts = bad) }
        dirty = true
    }

    private fun recheck(src: ShareSource, byUser: Boolean, cancelled: () -> Boolean) {
        val known = hashed(src)
        try {
            if (known == null) { unread[src.path] = now(); return } // gone or changed: the next reading of the folders tells
            fun read(): Int? {
                val h = src.open().use { ch ->
                    Ed2kHasher.hash(ch, known.size, cancelled, paused = { Ed2kHasher.sharingPaused() }) { done ->
                        _hashing.value = HashingState(src.name, done, known.size, asked.size, paused = false, checking = true, stoppable = byUser)
                    }
                }
                return ShareRecheck.badParts(known, h).takeIf { hashed(src) != null }
            }
            // read twice before it is called damaged: a bad read is not a bad file
            val bad = read()?.let { if (it == 0) 0 else read() }
            if (bad == null) { unread[src.path] = now(); return }
            unread.remove(src.path)
            checked(src, known, bad)
        } catch (_: HashCancelledException) {
        } catch (e: Exception) {
            unread[src.path] = now()
            Journal.w(TAG, "Revérification impossible de ${Journal.hidden(src.name)} : ${e.message}")
        }
    }

    private fun checked(src: ShareSource, known: KnownFile, bad: Int) {
        val entry = byHash[known.md4Hex]?.takeIf { it.source.path == src.path }
        if (bad == 0 && entry != null) noteCheck(entry, now())
        else if (bad == 0) wholeAgain(src, known)
        else withdraw(src, known, entry, bad)
        publish()
    }

    /** Damaged before, the same as when it was hashed now. */
    private fun wholeAgain(src: ShareSource, known: KnownFile) {
        synchronized(liveLock) {
            cache[src.path] = known.copy(checked = now(), badParts = 0)
            damagedSources.remove(src.path)
        }
        dirty = true
        rescan()
        save()
    }

    private fun withdraw(src: ShareSource, known: KnownFile, entry: SharedEntry?, bad: Int) {
        synchronized(liveLock) {
            if (entry == null) cache[src.path] = known.copy(checked = now(), badParts = bad)
            else {
                noteCheck(entry, now(), bad)
                byHash.remove(known.md4Hex, entry)
            }
            damagedSources[src.path] = src
        }
        dirty = true
        Journal.w(TAG, "Fichier partagé abîmé, retiré du partage : ${Journal.hidden(src.name)} ($bad partie(s) sur ${known.parts.size.coerceAtLeast(1)})")
        rescan() // another copy of the file may take its place
        onChange()
        save()
    }

    /** True when [src] left the shared folders while it waited; allowed again later, it is queued again. */
    private fun droppedIfTakenOut(src: ShareSource): Boolean = synchronized(liveLock) {
        (src.path !in allowed).also { if (it) queuedPaths.remove(src.path) }
    }

    private fun requeue(src: ShareSource, front: Boolean = false) {
        queuedPaths.add(src.path)
        if (front) queue.addFirst(src) else queue.add(src)
    }

    companion object {
        private const val TAG = "eMule client"
        private const val RECHECK_LOOK_MIN = 5L

        /** Wakes the hashing thread for a check, nothing to hash. */
        private object Wake : ShareSource {
            override val path = ""
            override val name = ""
            override val size = 0L
            override val modified = 0L
            override fun open(): FileChannel = error("rien à lire")
        }
        /** eMule's MAXFILECOMMENTLEN. */
        const val MAX_COMMENT = 128
    }
}
