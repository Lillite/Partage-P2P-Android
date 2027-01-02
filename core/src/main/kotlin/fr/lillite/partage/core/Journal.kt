package fr.lillite.partage.core

import fr.lillite.partage.core.i18n.Texts
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * The app's log, shared by every module: networks, libtorrent alerts, searches, the service,
 * settings and errors. Lines are written to rotating files by one background thread, so a
 * call never blocks the caller (the screen's thread included). Passwords, keys and tokens are
 * masked before anything is written. Until [open] is called (unit tests), lines stay in memory.
 *
 * Every line is a structured [Event] (JSON Lines on disk, readable text on screen): session
 * and sequence numbers, wall and monotonic clocks, level, category, thread, named fields
 * (keys starting with « ! » hold private values that reports always remove), stack.
 * Around it: per-category levels for a limited time, a ring of the last events for crash
 * reports, the user's last actions, timed spans, hourly counters and an anomaly list for
 * the app's health screen. Nothing here sends anything anywhere.
 */
object Journal {
    enum class Level(val letter: Char) { TRACE('T'), DEBUG('D'), INFO('I'), WARN('W'), ERROR('E'), FATAL('F') }

    /** Fixed subsystems, found from the free tag of each line (« eMule Kad » → Kad). */
    enum class Category(private val labelKey: String) {
        APP("journal.category.app"), UI("journal.category.ui"), BITTORRENT("journal.category.bittorrent"), DHT("journal.category.dht"), TRACKERS("journal.category.trackers"),
        ED2K_SERVERS("journal.category.ed2k_servers"), KAD("journal.category.kad"), ED2K("journal.category.ed2k"), CHAT("journal.category.chat"),
        I2P("journal.category.i2p"), SEARCH("journal.category.search"), SITES("journal.category.sites"), NETWORK("journal.category.network"), DISK("journal.category.disk"),
        BATTERY("journal.category.battery"), SETTINGS("journal.category.settings"), UPDATES("journal.category.updates");

        /** In the user's language (CF-62). */
        val label: String get() = Texts.get(labelKey)

        companion object {
            private val cache = ConcurrentHashMap<String, Category>()
            fun of(tag: String): Category = cache.getOrPut(tag) { guess(tag.lowercase(Locale.ROOT)) }
            private fun guess(t: String): Category = when {
                "kad" in t -> KAD
                "serveur" in t || "server" in t -> ED2K_SERVERS
                "message" in t || "irc" in t || "chat" in t || "annuaire" in t -> CHAT
                "emule" in t || "ed2k" in t -> ED2K
                "dht" in t -> DHT
                "tracker" in t -> TRACKERS
                "i2p" in t -> I2P
                "disque" in t || "stockage" in t -> DISK
                "réseau" in t || "connexion" in t || "dns" in t || "http" in t || "lancast" in t || "vpn" in t || "upnp" in t -> NETWORK
                "cardigann" in t || "site" in t || "indexeur" in t -> SITES
                "recherche" in t || "rss" in t || "faux" in t || "média" in t || "media" in t -> SEARCH
                "bittorrent" in t || "libtorrent" in t || "torrent" in t || "terminés" in t || "ajout" in t || "transferts" in t -> BITTORRENT
                "batterie" in t || "énergie" in t -> BATTERY
                "réglage" in t -> SETTINGS
                "mise à jour" in t || "mises à jour" in t -> UPDATES
                "écran" in t || "interface" in t || "action" in t -> UI
                else -> APP
            }
        }
    }

    /** One line of the log. [message] and [fields] are already masked ([redact]). */
    class Event(
        val session: String, val seq: Long, val wall: Long, val tzMinutes: Int, val mono: Long,
        val level: Level, val tag: String, val thread: String, val message: String,
        val fields: Map<String, String>, val stack: String?,
    ) {
        val category: Category get() = Category.of(tag)

        /** The readable form, as the log screen and the export show it. */
        fun text(): String = buildString {
            append(time.get().format(Date(wall))).append(' ').append(level.letter).append(' ')
            append('[').append(thread).append("] ").append(tag).append(": ").append(message)
            if (fields.isNotEmpty()) fields.entries.joinTo(this, " ", " {", "}") { "${it.key.removePrefix("!")}=${it.value}" }
            if (stack != null) append('\n').append(stack)
        }

        fun json(): String = buildString {
            append("{\"s\":").append(Json.q(session)).append(",\"n\":").append(seq).append(",\"t\":").append(wall)
            append(",\"z\":").append(tzMinutes).append(",\"m\":").append(mono).append(",\"l\":\"").append(level.letter).append('"')
            append(",\"c\":").append(Json.q(tag)).append(",\"k\":\"").append(category.name).append('"')
            append(",\"th\":").append(Json.q(thread)).append(",\"msg\":").append(Json.q(message))
            if (fields.isNotEmpty()) fields.entries.joinTo(this, ",", ",\"f\":{", "}") { Json.q(it.key) + ":" + Json.q(it.value) }
            if (stack != null) append(",\"x\":").append(Json.q(stack))
            append('}')
        }

        companion object {
            /** Reads back one line written by [json]; a line in the old text format comes back as its text. */
            fun parse(line: String): Event? {
                if (!line.startsWith("{")) return null
                val o = runCatching { Json.parse(line) }.getOrNull() ?: return null
                @Suppress("UNCHECKED_CAST")
                return Event(
                    o["s"] as? String ?: "", (o["n"] as? Long) ?: 0, (o["t"] as? Long) ?: 0, ((o["z"] as? Long) ?: 0).toInt(), (o["m"] as? Long) ?: 0,
                    Level.entries.firstOrNull { it.letter == (o["l"] as? String)?.firstOrNull() } ?: Level.INFO,
                    o["c"] as? String ?: "", o["th"] as? String ?: "", o["msg"] as? String ?: "",
                    (o["f"] as? Map<String, String>) ?: emptyMap(), o["x"] as? String,
                )
            }
        }
    }

    /** Something that works badly without crashing, kept for the app's health screen. */
    data class Anomaly(val kind: String, val key: String, val detail: String, val first: Long, val last: Long, val count: Int)

    /** Timing of one kind of operation. */
    data class SpanStats(val name: String, val count: Int, val totalMs: Long, val maxMs: Long, val slow: Int)

    /** Lines below this level are dropped. DEBUG adds every libtorrent alert and every HTTP request. */
    @Volatile var level: Level = Level.INFO

    /** This run of the app: a short random id repeated on every line (restarts are visible). */
    val session: String = java.lang.Long.toHexString(java.util.Random().nextLong() and 0xFFFFFFL).padStart(6, '0')
    private val seq = AtomicLong()
    private val monoStart = System.nanoTime()

    @Volatile private var dir: File? = null
    private var maxBytes = 4L * 1024 * 1024
    private var maxFiles = 10
    private var maxAgeMs = 7L * 24 * 3600_000
    private var detailCap = 100L * 1024 * 1024
    @Volatile private var freeSpace: (() -> Long)? = null

    /** Below this much free space, the log keeps only two files and a small detail log. */
    const val LOW_SPACE = 300L * 1024 * 1024

    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "journal").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    private val time = ThreadLocal.withInitial { SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.ROOT) }

    // In-memory ring of the last events (every level that was logged), joined to crash reports.
    private val ring = ArrayDeque<Event>()
    private const val RING = 5_000
    private const val TAIL = 500

    /**
     * @param maxFileBytes size of one file before rotation; full files are compressed.
     * @param files how many files of the main log (INFO and above) are kept.
     * @param freeSpace free bytes where the log lives: below [LOW_SPACE] the log shrinks itself.
     */
    fun open(directory: File, maxFileBytes: Long = 4L * 1024 * 1024, files: Int = 10, maxAgeDays: Int = 7,
             detailBytes: Long = 100L * 1024 * 1024, freeSpace: (() -> Long)? = null) {
        directory.mkdirs()
        maxBytes = maxFileBytes; maxFiles = files; maxAgeMs = maxAgeDays * 24L * 3600_000; detailCap = detailBytes
        this.freeSpace = freeSpace
        dir = directory
        writer.execute { prune(directory) }
    }

    fun t(tag: String, msg: String) = log(Level.TRACE, tag, msg, null)
    fun d(tag: String, msg: String) = log(Level.DEBUG, tag, msg, null)
    fun i(tag: String, msg: String) = log(Level.INFO, tag, msg, null)
    fun w(tag: String, msg: String, e: Throwable? = null) = log(Level.WARN, tag, msg, e)
    fun e(tag: String, msg: String, e: Throwable? = null) = log(Level.ERROR, tag, msg, e)
    fun f(tag: String, msg: String, e: Throwable? = null) = log(Level.FATAL, tag, msg, e)

    /** For messages costly to build: the lambda only runs when DEBUG is on for this tag. */
    inline fun debug(tag: String, msg: () -> String) { if (enabled(Level.DEBUG, tag)) d(tag, msg()) }

    /** For very chatty messages (every packet): only when TRACE is on for this tag. */
    inline fun trace(tag: String, msg: () -> String) { if (enabled(Level.TRACE, tag)) t(tag, msg()) }

    // ---- Levels per category, for a limited time ----

    private class Override(val level: Level, val until: Long)
    private val overrides = ConcurrentHashMap<Category, Override>()
    @Volatile private var anyOverride = false

    /** « Kad en détail pendant 1 h »: [lv] for [cat] during [millis], then back to [level]. */
    fun setLevel(cat: Category, lv: Level, millis: Long) {
        overrides[cat] = Override(lv, System.currentTimeMillis() + millis); anyOverride = true
    }

    fun clearLevel(cat: Category) { overrides.remove(cat); anyOverride = overrides.isNotEmpty() }

    /** Active per-category levels and when each ends. */
    fun levels(): Map<Category, Pair<Level, Long>> {
        val now = System.currentTimeMillis()
        return overrides.filterValues { it.until > now }.mapValues { it.value.level to it.value.until }
    }

    fun enabled(lv: Level, tag: String): Boolean {
        if (lv.ordinal >= level.ordinal) return true
        if (!anyOverride) return false
        val o = overrides[Category.of(tag)] ?: return false
        if (o.until < System.currentTimeMillis()) { clearLevel(Category.of(tag)); return false }
        return lv.ordinal >= o.level.ordinal
    }

    // ---- Writing ----

    fun log(lv: Level, tag: String, msg: String, e: Throwable?) = log(lv, tag, msg, e, emptyMap())

    /**
     * A line with named fields (correlation ids, durations, error codes). A key starting with
     * « ! » marks a private value (a file name, a nickname): it stays on the phone, and every
     * report replaces it.
     */
    fun log(lv: Level, tag: String, msg: String, e: Throwable?, fields: Map<String, Any?>) {
        if (!enabled(lv, tag)) return
        val clean = redact(msg)
        val f = if (fields.isEmpty()) emptyMap() else fields.entries.associate { it.key to redact(it.value.toString()) }
        if (avalanche(lv, tag, clean, f, e)) return
        emit(lv, tag, clean, f, e?.let { redact(stack(it)) })
        if (lv.ordinal >= Level.WARN.ordinal) watchRepeats(lv, tag, clean)
    }

    /** Shorthand for a line with fields: `Journal.event(Level.INFO, "eMule", "Source ajoutée", "id" to id, "!nom" to name)`. */
    fun event(lv: Level, tag: String, msg: String, vararg fields: Pair<String, Any?>) = log(lv, tag, msg, null, fields.toMap())

    private val tz: TimeZone = TimeZone.getDefault()

    private fun emit(lv: Level, tag: String, msg: String, f: Map<String, String>, stack: String?) {
        val now = System.currentTimeMillis()
        val ev = Event(session, seq.incrementAndGet(), now, tz.getOffset(now) / 60_000, (System.nanoTime() - monoStart) / 1_000_000,
            lv, tag, Thread.currentThread().name, msg, f, stack)
        synchronized(ring) { ring.addLast(ev); while (ring.size > RING) ring.removeFirst() }
        if (lv.ordinal >= Level.WARN.ordinal) count(ev.category, lv, now)
        val d = dir ?: return
        val line = ev.json()
        val detail = lv.ordinal < Level.INFO.ordinal
        pending.incrementAndGet()
        runCatching { writer.execute { append(d, line, detail); if (pending.decrementAndGet() == 0) flushOut() } }.onFailure { pending.decrementAndGet() }
    }

    // ---- Anti-avalanche: the same line in a burst is counted, not written again ----

    private class Last(val lv: Level, val tag: String, val msg: String, val fields: Map<String, String>, val since: Long) { var repeats = 0 }
    private var last: Last? = null
    private const val BURST_MS = 10_000L

    /** True when this line only repeats the previous one: it is counted instead. */
    private fun avalanche(lv: Level, tag: String, msg: String, f: Map<String, String>, e: Throwable?): Boolean {
        val now = System.currentTimeMillis()
        val summary: Last?
        synchronized(this) {
            val l = last
            if (e == null && l != null && l.lv == lv && l.tag == tag && l.msg == msg && l.fields == f && now - l.since < BURST_MS) {
                l.repeats++; return true
            }
            summary = l?.takeIf { it.repeats > 0 }
            last = Last(lv, tag, msg, f, now)
        }
        summary?.let { s -> emit(s.lv, s.tag, "(répété ${s.repeats} fois en ${(now - s.since) / 1000} s) ${s.msg}", s.fields, null) }
        return false
    }

    /** Writes the count of a line still repeating (before an export or a crash report). */
    private fun drainRepeats() {
        val s = synchronized(this) { last?.takeIf { it.repeats > 0 }?.also { last = null } } ?: return
        emit(s.lv, s.tag, "(répété ${s.repeats} fois en ${(System.currentTimeMillis() - s.since) / 1000} s) ${s.msg}", s.fields, null)
    }

    // ---- Reading ----

    /** The last 500 lines, readable, oldest first. */
    fun recent(): List<String> = synchronized(ring) { ring.takeLast(TAIL) }.map { it.text() }

    /** The last 5 000 events (every level that was logged), oldest first. */
    fun ring(): List<Event> = synchronized(ring) { ring.toList() }

    /** Log files (main and detailed, compressed or not), oldest first. */
    fun files(): List<File> = dir?.listFiles { f -> isLog(f.name) }?.sortedBy { it.lastModified() } ?: emptyList()

    private fun isLog(n: String) = (n.startsWith("journal") || n.startsWith("detail")) && (n.endsWith(".log") || n.endsWith(".log.gz"))

    /** The lines of one log file, readable (compressed files are opened, JSON lines turned into text). */
    fun readable(f: File): Sequence<String> = sequence {
        val input = if (f.name.endsWith(".gz")) GZIPInputStream(f.inputStream()) else f.inputStream()
        input.bufferedReader(Charsets.UTF_8).use { r -> r.lineSequence().forEach { yield(Event.parse(it)?.text() ?: it) } }
    }

    /** The events of one log file (lines of the old text format are skipped). */
    fun events(f: File): Sequence<Event> = sequence {
        val input = if (f.name.endsWith(".gz")) GZIPInputStream(f.inputStream()) else f.inputStream()
        input.bufferedReader(Charsets.UTF_8).use { r -> r.lineSequence().forEach { line -> Event.parse(line)?.let { yield(it) } } }
    }

    /** Waits until every line logged so far is on disk (before an export). */
    fun flush() { drainRepeats(); runCatching { writer.submit { flushOut() }.get(5, TimeUnit.SECONDS) } }

    fun clear() {
        flush()
        runCatching { writer.submit { closeOut(); files().forEach { it.delete() } }.get(5, TimeUnit.SECONDS) }
        synchronized(ring) { ring.clear() }
    }

    // ---- Files (writer thread only) ----

    private val pending = AtomicInteger()
    private class Out(val name: String) { var w: java.io.Writer? = null; var bytes = 0L }
    private val main = Out("journal")
    private val detailOut = Out("detail")

    private fun append(d: File, line: String, detail: Boolean) {
        val o = if (detail) detailOut else main
        val cur = File(d, "${o.name}.log")
        if (o.w == null) o.bytes = cur.length()
        if (o.bytes > maxBytes) {
            close(o)
            val rotated = File(d, "${o.name}-${System.currentTimeMillis()}-${seq.get()}.log")
            if (cur.renameTo(rotated)) compress(rotated)
            o.bytes = 0
            prune(d)
        }
        runCatching {
            val w = o.w ?: java.io.BufferedWriter(java.io.OutputStreamWriter(java.io.FileOutputStream(cur, true), Charsets.UTF_8), 16 * 1024).also { o.w = it }
            w.write(line); w.write("\n")
            o.bytes += line.length + 1
        }.onFailure { close(o) }
    }

    private fun compress(f: File) {
        val gz = File(f.parentFile, f.name + ".gz")
        runCatching {
            f.inputStream().use { i -> GZIPOutputStream(gz.outputStream()).use { o -> i.copyTo(o) } }
            gz.setLastModified(f.lastModified())
            f.delete()
        }.onFailure { gz.delete() }
    }

    /** Old files go: beyond the file count, older than [maxAgeMs], detailed ones beyond their cap; less when space is short. */
    private fun prune(d: File) {
        val low = runCatching { (freeSpace?.invoke() ?: Long.MAX_VALUE) < LOW_SPACE }.getOrDefault(false)
        val now = System.currentTimeMillis()
        val rotated = (d.listFiles { f -> isLog(f.name) && f.name != "journal.log" && f.name != "detail.log" } ?: emptyArray()).sortedBy { it.lastModified() }
        rotated.filter { now - it.lastModified() > maxAgeMs }.forEach { it.delete() }
        val keep = if (low) 1 else maxFiles - 1
        rotated.filter { it.exists() && it.name.startsWith("journal") }.dropLast(keep.coerceAtLeast(0)).forEach { it.delete() }
        val cap = if (low) minOf(detailCap, 10L * 1024 * 1024) else detailCap
        var total = File(d, "detail.log").length()
        rotated.filter { it.exists() && it.name.startsWith("detail") }.asReversed().forEach { f ->
            total += f.length(); if (total > cap) f.delete()
        }
    }

    private fun flushOut() { listOf(main, detailOut).forEach { o -> runCatching { o.w?.flush() }.onFailure { close(o) } } }
    private fun close(o: Out) { runCatching { o.w?.close() }; o.w = null }
    private fun closeOut() { close(main); close(detailOut) }

    fun stack(e: Throwable): String = StringWriter().also { e.printStackTrace(PrintWriter(it)) }.toString()

    // ---- User actions (screens and buttons, never typed text) ----

    private val actions = ArrayDeque<Pair<Long, String>>()
    private const val ACTIONS = 200

    /** A gesture: « écran Recherche », « bouton Pause ». Never the text the user typed. */
    fun action(what: String) {
        synchronized(actions) { actions.addLast(System.currentTimeMillis() to what); while (actions.size > ACTIONS) actions.removeFirst() }
        trace("Interface") { "Action : $what" }
    }

    /** The last 200 actions, oldest first, readable. */
    fun actions(): List<String> = synchronized(actions) { actions.toList() }.map { (t, a) -> time.get().format(Date(t)) + " " + a }

    // ---- Spans: timed operations, with a threshold of slowness ----

    private class Span { var count = 0; var total = 0L; var max = 0L; var slow = 0 }
    private val spans = ConcurrentHashMap<String, Span>()

    /** Times [block]; beyond [slowMs] (when above 0) the operation is noted as slow. */
    inline fun <T> span(tag: String, name: String, slowMs: Long = 0, block: () -> T): T {
        val t0 = System.nanoTime()
        try { return block() } finally { spanEnd(tag, name, (System.nanoTime() - t0) / 1_000_000, slowMs) }
    }

    fun spanEnd(tag: String, name: String, ms: Long, slowMs: Long) {
        val s = spans.getOrPut(name) { Span() }
        val slow = slowMs in 1 until ms
        synchronized(s) { s.count++; s.total += ms; if (ms > s.max) s.max = ms; if (slow) s.slow++ }
        if (slow) {
            log(Level.WARN, tag, "Lent : $name en $ms ms (normal : moins de $slowMs ms)", null, mapOf("ms" to ms, "span" to name))
            anomaly("lenteur", name, "$name a pris $ms ms au lieu de moins de $slowMs ms")
        } else debug(tag) { "$name en $ms ms" }
    }

    fun spans(): List<SpanStats> = spans.entries.map { (n, s) -> synchronized(s) { SpanStats(n, s.count, s.total, s.max, s.slow) } }.sortedBy { it.name }

    // ---- Hourly counters ----

    private val counters = java.util.TreeMap<Long, MutableMap<String, Int>>()

    private fun count(cat: Category, lv: Level, now: Long) = count("${cat.label} · ${lv.name.lowercase(Locale.ROOT)}", now)

    private fun count(key: String, now: Long) = synchronized(counters) {
        val h = now / 3_600_000
        counters.getOrPut(h) { HashMap() }.merge(key, 1, Int::plus)
        while (counters.size > 48) counters.pollFirstEntry()
    }

    /** Counts per hour (hour start in ms → « Kad · erreur » → n), last 48 hours. */
    fun counters(): Map<Long, Map<String, Int>> = synchronized(counters) { counters.entries.associate { it.key * 3_600_000 to HashMap(it.value) } }

    // ---- Anomalies ----

    private val _anomalies = MutableStateFlow<List<Anomaly>>(emptyList())
    val anomalies: StateFlow<List<Anomaly>> = _anomalies.asStateFlow()
    private const val ANOMALIES = 100
    private const val ANOMALY_REPEAT_MS = 3_600_000L

    /**
     * Something works badly ([kind] « débit nul », [key] the transfer or server). The same
     * kind and key within an hour only counts up; otherwise it is logged and listed. [keyPrivate]
     * (the default) hides the key in bug reports; a key that is the app's own word (a StrictMode
     * violation's class name) stays readable with false (DG-5).
     */
    fun anomaly(kind: String, key: String, detail: String, keyPrivate: Boolean = true) {
        val now = System.currentTimeMillis()
        var fresh = false
        synchronized(_anomalies) {
            val list = _anomalies.value
            val i = list.indexOfFirst { it.kind == kind && it.key == key }
            val next = if (i >= 0 && now - list[i].last < ANOMALY_REPEAT_MS) {
                list.toMutableList().also { it[i] = list[i].copy(last = now, count = list[i].count + 1, detail = detail) }
            } else {
                fresh = true
                (list.filterIndexed { j, _ -> j != i } + Anomaly(kind, key, detail, now, now, 1)).takeLast(ANOMALIES)
            }
            _anomalies.value = next
        }
        if (fresh) {
            count("anomalies", now)
            // DG-17: the app's own generic keys (« appli », « bittorrent »…) are never private: hidden,
            // they were masked in every word of the report (« L'appli » became « L'privé-2 »).
            val hidden = keyPrivate && key !in PUBLIC_KEYS
            log(Level.WARN, "Santé", "Anomalie « $kind » : $detail", null, mapOf("anomalie" to kind, (if (hidden) "!cle" else "cle") to key))
        }
    }

    /** Anomaly keys that are words of the app, not something of the user's (DG-17). */
    val PUBLIC_KEYS = setOf("appli", "bittorrent", "emule", "kad", "libtorrent", "session", "service", "stockage", "thermique", "vpn", "i2p", "inconnu")

    fun clearAnomalies() { synchronized(_anomalies) { _anomalies.value = emptyList() } }

    // Repeated errors: the same error more than 20 times in an hour is an anomaly.
    private val repeats = HashMap<String, Int>()
    private var repeatsHour = 0L

    /** The number of each error that came back too often, the same until the app stops (DG-41). */
    private val repeatNumbers = HashMap<String, Int>()

    private fun watchRepeats(lv: Level, tag: String, msg: String) {
        val sig = "$tag: " + msg.replace(Regex("[0-9a-fA-F]{6,}|\\d+"), "#").take(100)
        val hour = System.currentTimeMillis() / 3_600_000
        val n = synchronized(repeats) {
            if (hour != repeatsHour) { repeats.clear(); repeatsHour = hour }
            if (repeats.size > 500 && sig !in repeats) return
            repeats.merge(sig, 1, Int::plus)!!
        }
        if (n != 21) return
        // DG-41: the category and a number are public and say which error it is; the message stays between
        // « », hidden in a report (it may name a torrent already removed, that nothing else knows). As a
        // private key, it was hidden in the very lines it came from too.
        val number = synchronized(repeats) { repeatNumbers.getOrPut(sig) { repeatNumbers.size + 1 } }
        val quoted = sig.replace('«', '"').replace('»', '"').replace('\n', ' ').replace('\r', ' ')
        anomaly("erreurs répétées", "$tag n°$number", "$tag, erreur n°$number : « $quoted » est revenu plus de 20 fois en une heure (${lv.name.lowercase(Locale.ROOT)})", keyPrivate = false)
    }

    // Loops: the same server, tracker or peer reconnected more than [limit] times in [windowMs].
    private val loops = ConcurrentHashMap<String, ArrayDeque<Long>>()

    /** Notes one (re)connection of [key]; too many in a short time is an anomaly « boucle de reconnexion ». */
    fun reconnect(kind: String, key: String, limit: Int = 10, windowMs: Long = 600_000) =
        tooOften("boucle de reconnexion", "$kind $key", "$kind reconnecté plus de $limit fois en ${windowMs / 60_000} min", limit, windowMs)

    /** Counts one occurrence of [key]; more than [limit] within [windowMs] is the anomaly [anomalyKind]. */
    fun tooOften(anomalyKind: String, key: String, detail: String, limit: Int, windowMs: Long) {
        val now = System.currentTimeMillis()
        val q = loops.getOrPut("$anomalyKind\u0000$key") { ArrayDeque() }
        val n = synchronized(q) { q.addLast(now); while (q.isNotEmpty() && now - q.first() > windowMs) q.removeFirst(); q.size }
        if (loops.size > 2_000) loops.entries.removeIf { (_, v) -> synchronized(v) { v.isEmpty() || now - v.last() > windowMs } }
        if (n > limit) anomaly(anomalyKind, key, detail)
    }

    /**
     * A name of the user's (file, torrent, person) inside a message: between « », which a cleaned
     * report always replaces, even once the app no longer knows that name (file deleted, person gone).
     */
    fun hidden(name: String?): String = "« " + name.orEmpty().ifBlank { "?" }.replace('«', '"').replace('»', '"').replace('\n', ' ').replace('\r', ' ').take(HIDDEN_MAX) + " »"

    /** What the report cleaner takes between « ». */
    private const val HIDDEN_MAX = 480

    // ---- Masking of secrets (before anything is written) ----

    /**
     * Every word the first two patterns of [secrets] start with (a superset: « passwd » holds « pass »,
     * « Authorization » holds « auth »): a line holding none of them is never touched by them.
     */
    private val SECRET_WORDS = listOf("pass", "apikey", "api_key", "token", "sid", "secret", "auth", "cookie", "session", "rsskey", "uid_key")

    /** Index in [secrets] of the pattern of short query keys, which needs « ? » or « & » and « = ». */
    private const val SECRET_QUERY = 2

    private val secrets = listOf(
        Regex("""(?i)((?:pass(?:word)?|passwd|apikey|api_key|token|sid|secret|passkey|authkey|torrent_pass|auth|cookie|session(?:id)?|rsskey|uid_key)["']?\s*[=:]\s*)""" +
            """(?:"(?!")(?:[^"\\\n]++|\\.|\\)*+"|"(?!")(?:[^"\\\n»]++|\\.|\\)*+|'[^'\n]+'|'[^'\n»]+|[^\s&"',;}»]+)"""),
        Regex("(?i)(Authorization:\\s*\\w+\\s+)\\S+"),
        // Short query keys of private trackers (?pk=, &key=, &uid=), only after ? or &.
        Regex("(?i)([?&](?:pk|key|uid|k|apikey|passkey|authkey|torrent_pass|rsskey|pid|secure)=)[^&\\s\"']+"),
    )

    /**
     * Private trackers often put the passkey in the path of the announce address
     * (https://tracker/0123…abcdef/announce, udp://tracker:80/0123…/announce): any path segment
     * of 24 letters or digits and more in an address is masked, also after a dot (UNIT3D's RSS
     * « /rss/12.<key> »). Torrent ids printed alone stay.
     */
    private val urlKey = Regex("((?:https?|udp|wss?)://[^\\s/]+/(?:[^\\s/?#]+/)*(?:[^\\s/?#.]*\\.)?)[A-Za-z0-9]{24,}(?=[/?#\\s\"',;).]|$)")

    /** The mask in the quotes of what it hides, whatever that holds (a password may hold any sign). */
    private fun quoted(value: String): String {
        val quote = value.take(1).takeIf { it == "\"" || it == "'" }.orEmpty()
        return "$quote***$quote"
    }

    /** Masks passwords, API keys, session ids and tracker passkeys. */
    fun redact(s: String): String {
        // JD-31: a pattern runs only when the line holds a word it needs (same result, far less work
        // on the hundreds of thousands of lines of a journal of several days)
        // « SessionManager- », the name of libtorrent's thread on most lines, does not start them for nothing
        val named = TextScan.mayNameSecret(s, SECRET_WORDS)
        val query = (s.indexOf('?') >= 0 || s.indexOf('&') >= 0) && s.indexOf('=') >= 0
        val masked = if (!named && !query) s else secrets.foldIndexed(s) { i, acc, r ->
            if (if (i == SECRET_QUERY) query else named) r.replace(acc) { m -> m.groupValues[1] + quoted(m.value.removePrefix(m.groupValues[1])) } else acc
        }
        // Cheap test first: most lines hold no address and skip the second pass.
        return if (masked.contains("://")) urlKey.replace(masked) { m -> m.groupValues[1] + "***" } else masked
    }

    /** Minimal JSON for the log's own lines: strings, whole numbers and one level of string map. */
    internal object Json {
        fun q(s: String): String = buildString(s.length + 2) {
            append('"')
            for (c in s) when (c) {
                '"' -> append("\\\""); '\\' -> append("\\\\"); '\n' -> append("\\n"); '\r' -> append("\\r"); '\t' -> append("\\t")
                else -> if (c < ' ') append("\\u").append(Integer.toHexString(c.code).padStart(4, '0')) else append(c)
            }
            append('"')
        }

        fun parse(s: String): Map<String, Any?> = Parser(s).obj()

        private class Parser(val s: String) {
            var i = 0
            fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }
            fun expect(c: Char) { ws(); require(i < s.length && s[i] == c) { "attendu $c à $i" }; i++ }
            fun obj(): Map<String, Any?> {
                expect('{'); val m = LinkedHashMap<String, Any?>(); ws()
                if (s[i] == '}') { i++; return m }
                while (true) {
                    ws(); val k = str(); expect(':'); ws(); m[k] = value(); ws()
                    if (s[i] == ',') { i++; continue }
                    expect('}'); return m
                }
            }
            fun value(): Any? = when (s[i]) {
                '"' -> str()
                '{' -> obj()
                'n' -> { i += 4; null }
                't' -> { i += 4; true }
                'f' -> { i += 5; false }
                else -> { val st = i; while (i < s.length && (s[i] == '-' || s[i].isDigit())) i++; s.substring(st, i).toLong() }
            }
            fun str(): String {
                expect('"'); val b = StringBuilder()
                while (true) {
                    val c = s[i++]
                    when (c) {
                        '"' -> return b.toString()
                        '\\' -> when (val e = s[i++]) {
                            'n' -> b.append('\n'); 'r' -> b.append('\r'); 't' -> b.append('\t'); 'b' -> b.append('\b'); 'f' -> b.append('\u000C')
                            'u' -> { b.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                            else -> b.append(e)
                        }
                        else -> b.append(c)
                    }
                }
            }
        }
    }
}
