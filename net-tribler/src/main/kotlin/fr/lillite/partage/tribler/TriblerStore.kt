package fr.lillite.partage.tribler

import fr.lillite.partage.core.files.writeAtomically
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * LH-6: the torrents this network told us, bounded (the oldest seen go first), searched by words as
 * Tribler's FTS does (every word of the query in the title). Only what came from Tribler is here:
 * our own downloads are never added, so answering others from it says nothing about what we fetch.
 */
class TriblerStore(
    private val capacity: Int = DEFAULT_CAPACITY,
    /** Characters of text kept at most: peers choose the length of theirs. */
    private val maxText: Long = MAX_TEXT,
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    private val byHash = LinkedHashMap<String, TorrentMetadata>(16, 0.75f, false)

    // titles folded once (a search reads them all, on the network thread)
    private val folded = HashMap<String, String>()
    private var text = 0L

    /** A check dated in the future would never be replaced by a true one. */
    private fun credible(lastCheck: Long) = lastCheck in 0..now() + CLOCK_GAP_S

    private fun forget(k: String): TorrentMetadata? = byHash.remove(k)?.also { text -= it.textSize() + (folded.remove(k)?.length ?: 0) }

    private fun TorrentMetadata.textSize() = title.length + tags.length + trackerInfo.length

    @Synchronized
    fun addAll(entries: List<TorrentMetadata>) {
        for (e in entries) add(e)
    }

    @Synchronized
    fun add(received: TorrentMetadata) {
        if (received.title.isBlank() || received.infohash.size != 20) return
        val e = if (credible(received.lastCheck)) received else received.copy(seeders = 0, leechers = 0, lastCheck = 0)
        val k = e.infohashHex
        val old = forget(k)
        // keep the freshest health and a signed entry over an unsigned one
        val keep = if (old != null && !old.unsigned && e.unsigned) old else e
        val merged = if (old != null && old.lastCheck > keep.lastCheck) keep.copy(seeders = old.seeders, leechers = old.leechers, lastCheck = old.lastCheck) else keep
        byHash[k] = merged
        if (old == null) dirty = true else healthChanged = true
        val title = fold(merged.title)
        folded[k] = title
        text += merged.textSize() + title.length
        while (byHash.size > capacity || text > maxText) forget(byHash.keys.first())
    }

    @Synchronized
    fun size() = byHash.size

    @Synchronized
    fun byInfohash(ih: ByteArray): TorrentMetadata? = byHash[ih.hex()]

    @Synchronized
    fun updateHealth(ih: ByteArray, seeders: Int, leechers: Int, lastCheck: Long): Boolean {
        val e = byHash[ih.hex()] ?: return false
        if (credible(lastCheck) && lastCheck >= e.lastCheck && seeders >= 0 && leechers >= 0) byHash[ih.hex()] = e.copy(seeders = seeders, leechers = leechers, lastCheck = lastCheck).also { healthChanged = true }
        return true
    }

    @Synchronized
    fun alive(): List<TorrentMetadata> = byHash.values.filter { it.seeders > 0 }

    @Synchronized
    fun recent(n: Int): List<TorrentMetadata> = byHash.values.toList().takeLast(n).reversed()

    /** Every word, case and accents aside, in the title; best seeded first. */
    @Synchronized
    fun search(words: List<String>, limit: Int = ContentDiscovery.MAX_RESPONSE): List<TorrentMetadata> {
        if (words.isEmpty()) return emptyList()
        val ws = words.map { fold(it) }
        return byHash.values.filter { e ->
            val t = folded[e.infohashHex] ?: return@filter false
            ws.all { it in t }
        }.sortedByDescending { it.seeders }.take(limit)
    }

    /**
     * BD-4: the torrents this network told us, kept on disk so a restart finds them at once (the
     * node used to start empty). Written in the store's order, oldest first, so the bound keeps
     * dropping the oldest after a reload. Written when a torrent was added, or with [healthToo]
     * when only seeders counts changed: health alone is not worth rewriting the file every time.
     */
    fun save(file: File, healthToo: Boolean = true) {
        val entries = synchronized(this) {
            if (!dirty && !(healthToo && healthChanged)) return
            dirty = false
            healthChanged = false
            byHash.values.toList()
        }
        runCatching {
            file.parentFile?.mkdirs()
            file.writeAtomically(sync = false) { raw ->
                val zip = GZIPOutputStream(raw)
                val out = DataOutputStream(zip.buffered())
                out.writeInt(FILE_MAGIC)
                out.writeInt(entries.size)
                entries.forEach { out.write(it) }
                out.flush()
                zip.finish()
            }
        }.onFailure { synchronized(this) { dirty = true } }
    }

    /**
     * Reads what [save] wrote; a damaged or foreign file gives what could be read before the
     * damage. Every entry is read, so a smaller store keeps the newest ones. Returns the count added.
     */
    fun load(file: File): Int {
        if (!file.isFile) return 0
        val read = ArrayList<TorrentMetadata>()
        runCatching {
            file.inputStream().use { raw ->
                val inp = DataInputStream(GZIPInputStream(raw).buffered())
                if (inp.readInt() != FILE_MAGIC) return 0
                val n = inp.readInt().coerceIn(0, MAX_LOAD)
                repeat(n) { read += inp.readEntry() ?: return@use }
            }
        }
        synchronized(this) {
            val had = byHash.size
            // what the network told since the start is newer: it goes after the reloaded ones
            val fresh = byHash.values.toList()
            byHash.clear()
            folded.clear()
            text = 0
            read.forEach(::add)
            fresh.forEach(::add)
            dirty = fresh.isNotEmpty()
            healthChanged = false
            return (byHash.size - had).coerceAtLeast(0)
        }
    }

    @Volatile private var dirty = false

    @Volatile private var healthChanged = false

    private fun DataOutputStream.write(e: TorrentMetadata) {
        bytes(e.publicKey)
        writeLong(e.id)
        writeLong(e.originId)
        writeLong(e.timestamp)
        bytes(e.infohash)
        writeLong(e.size)
        writeLong(e.torrentDate)
        text(e.title)
        text(e.tags)
        text(e.trackerInfo)
        bytes(e.signature)
        writeInt(e.seeders)
        writeInt(e.leechers)
        writeLong(e.lastCheck)
        writeInt(e.flags)
    }

    /** Text as its UTF-8 bytes, whole: cut, it would no longer match its signature. */
    private fun DataOutputStream.text(t: String) {
        val b = t.toByteArray(Charsets.UTF_8)
        writeInt(b.size)
        write(b)
    }

    private fun DataInputStream.text(): String {
        val n = readInt()
        if (n !in 0..MAX_TEXT_BYTES) throw EOFException("texte trop long")
        return String(ByteArray(n).also { readFully(it) }, Charsets.UTF_8)
    }

    private fun DataOutputStream.bytes(b: ByteArray) {
        writeShort(b.size)
        write(b)
    }

    private fun DataInputStream.bytes(): ByteArray {
        val n = readUnsignedShort()
        if (n > MAX_BYTES) throw EOFException("champ trop long")
        return ByteArray(n).also { readFully(it) }
    }

    private fun DataInputStream.readEntry(): TorrentMetadata? = runCatching {
        TorrentMetadata(
            publicKey = bytes(), id = readLong(), originId = readLong(), timestamp = readLong(), infohash = bytes(),
            size = readLong(), torrentDate = readLong(), title = text(), tags = text(), trackerInfo = text(),
            signature = bytes(), seeders = readInt(), leechers = readInt(), lastCheck = readLong(), flags = readInt(),
        )
    }.getOrNull()

    companion object {
        const val DEFAULT_CAPACITY = 20_000

        /** « TRB1 »: the store file's first four bytes. */
        private const val FILE_MAGIC = 0x54524231

        /** A title, tags or trackers field of the file, at most (a packet is far smaller). */
        private const val MAX_TEXT_BYTES = 1 shl 20

        /** Entries read from a file at most: far above the largest store (50 000). */
        private const val MAX_LOAD = 200_000

        /** A key or a signature is far below this. */
        private const val MAX_BYTES = 1_024

        /** 400 characters for each of the 20 000 entries, far more than real ones take. */
        const val MAX_TEXT = 8_000_000L

        /** As Tribler (TORRENT_CHECK_WINDOW): a minute of difference between two clocks. */
        private const val CLOCK_GAP_S = 60L
        private val MARKS = Regex("""\p{M}+""")
        private val XXX = Regex("""\b(xxx|porn|sex)\b""", RegexOption.IGNORE_CASE)

        fun fold(s: String): String = MARKS.replace(java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD), "").lowercase()

        fun looksXxx(title: String) = XXX.containsMatchIn(title)
    }
}
