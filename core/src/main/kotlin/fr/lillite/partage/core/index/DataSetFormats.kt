package fr.lillite.partage.core.index

import fr.lillite.partage.core.Classifier
import java.io.InputStream
import java.net.URLDecoder

/**
 * RS-94: the lists of torrents [IndexImport] did not read yet, each told by its first bytes, never
 * by the file's name: lines of magnet links, .torrent files, JSON (lines or an array: bitmagnet's
 * import records, apibay's answers), Academic Torrents' RSS (`database.xml`), PostgreSQL text
 * dumps (`COPY … FROM stdin` blocks of bitmagnet or magnetico) and, RS-107, rats-search's `.ratsdb`. Everything is read row after row:
 * nothing of a large list sits in memory. The readers themselves are in DataSetReaders.kt.
 */
object DataSetFormats {
    enum class Kind { MAGNETS, TORRENT, JSON, RSS, PGDUMP, RATSDB }

    /** RS-107: a file of a known kind that is refused (a newer format, a damaged length): told, the archive's other files still read. */
    class Refused(message: String) : IllegalArgumentException(message)

    /** What a reading met besides the torrents it gave: counted for the user, never silent. */
    class Tally {
        /** Private torrents (BEP 27 flag) of .torrent files and dumps: kept out of the public index, never asked to the DHT. */
        @Volatile var privates = 0

        /** RS-114: BitTorrent v2 torrents without a v1 hash read in magnets and .torrent files (kept, counted apart). */
        @Volatile var v2Only = 0

        /** Rows or files that could not be read. */
        @Volatile var unreadable = 0
    }

    /** What [head] (the first bytes of a file) is; null when it is none of these kinds. */
    fun detect(head: ByteArray): Kind? = when {
        head.isEmpty() -> null
        RatsDbRows.isRatsDb(head) -> Kind.RATSDB
        else -> textKind(head)
    }

    private fun textKind(head: ByteArray): Kind? {
        val text = String(head, Charsets.UTF_8).removePrefix("\uFEFF")
        val start = text.trimStart()
        return when {
            TORRENT_START.containsMatchIn(text) && (text.contains("4:info") || BENCODED_KEY.matchesAt(text, 1)) -> Kind.TORRENT
            text.contains("-- PostgreSQL database dump") || PG_COPY.containsMatchIn(text) -> Kind.PGDUMP
            (start.startsWith("<?xml") || start.startsWith("<rss")) && text.contains("<infohash", ignoreCase = true) -> Kind.RSS
            start.startsWith("{") || start.startsWith("[") -> Kind.JSON
            start.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.startsWith("magnet:?", ignoreCase = true) == true -> Kind.MAGNETS
            else -> null
        }
    }

    /** The torrents of [input], read as [kind]. A .torrent gives at most one. */
    fun read(kind: Kind, input: InputStream, now: Long = System.currentTimeMillis(), tally: Tally = Tally()): Sequence<IndexedTorrent> = when (kind) {
        Kind.MAGNETS -> magnets(input, now, tally)
        Kind.TORRENT -> torrent(input, now, tally)
        Kind.JSON -> json(input, now, tally)
        Kind.RSS -> rss(input, now, tally)
        Kind.PGDUMP -> pgDump(input, now, tally)
        Kind.RATSDB -> RatsDbRows.read(input, now, tally)
    }

    /** One magnet link per line (`xt=urn:btih:` in hexadecimal or base 32, `dn`, `xl`); other lines are skipped. */
    fun magnets(input: InputStream, now: Long = System.currentTimeMillis(), tally: Tally = Tally()): Sequence<IndexedTorrent> = sequence {
        input.bufferedReader(Charsets.UTF_8).use { r ->
            for (line in r.lineSequence()) {
                val m = line.trim().removePrefix("\uFEFF")
                if (m.startsWith("magnet:?", ignoreCase = true)) magnet(m, now, tally)?.let { yield(it) }
            }
        }
    }

    /** One magnet link: null without a usable hash or name; RS-114: a v2 hash alone is kept (a hybrid keeps its v1). */
    fun magnet(link: String, now: Long = System.currentTimeMillis(), tally: Tally = Tally()): IndexedTorrent? {
        val params = link.substringAfter('?').split('&').mapNotNull { p ->
            val k = p.substringBefore('=', "")
            if (k.isEmpty()) null else k.lowercase() to decode(p.substringAfter('='))
        }
        val xts = params.filter { it.first == "xt" || it.first.startsWith("xt.") }.map { it.second }
        val v1 = xts.firstNotNullOfOrNull { x -> x.takeIf { it.startsWith("urn:btih:", ignoreCase = true) }?.let { IndexImport.hashOf(it.substring(9)) } }
            ?.takeIf { !isV2Hash(it) }
        val v2 = xts.firstNotNullOfOrNull { x -> x.takeIf { it.startsWith("urn:btmh:1220", ignoreCase = true) }?.let(IndexImport::hashOf) }?.takeIf(::isV2Hash)
        val hash = v1 ?: v2
        if (hash == null) {
            tally.unreadable++
            return null
        }
        val name = params.firstOrNull { it.first == "dn" }?.second?.trim().orEmpty()
        if (name.isEmpty()) {
            tally.unreadable++
            return null
        }
        if (v1 == null) tally.v2Only++
        return IndexedTorrent(
            hash = hash, name = name, size = params.firstOrNull { it.first == "xl" }?.second?.toLongOrNull()?.coerceAtLeast(0) ?: 0,
            files = 0, seen = now, kind = Classifier.classify(name).kind.name,
        )
    }

    /** A .torrent file: its v1 hash (SHA-1 of the info dictionary), name, size and first file paths. */
    fun torrent(input: InputStream, now: Long = System.currentTimeMillis(), tally: Tally = Tally()): Sequence<IndexedTorrent> =
        TorrentFileRows.read(input, now, tally)

    /** JSON lines or one array of objects: bitmagnet's import records, apibay's answers, any tool with the same field names. */
    fun json(input: InputStream, now: Long = System.currentTimeMillis(), tally: Tally = Tally()): Sequence<IndexedTorrent> =
        JsonRows.read(input, now, tally)

    /** Academic Torrents' `database.xml`: one `<item>` per torrent. */
    fun rss(input: InputStream, now: Long = System.currentTimeMillis(), tally: Tally = Tally()): Sequence<IndexedTorrent> =
        RssRows.read(input, now, tally)

    /** A PostgreSQL text dump: the rows of each `COPY <table> (<columns>) FROM stdin;` block that holds torrents. */
    fun pgDump(input: InputStream, now: Long = System.currentTimeMillis(), tally: Tally = Tally()): Sequence<IndexedTorrent> =
        PgDumpRows.read(input, now, tally)

    /** A magnet value: « %xx » and « + » (a space, as libtorrent reads it: the lists of sites write spaces so) undone. */
    private fun decode(s: String): String = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

    /** A .torrent opens a dictionary on a bencoded key (« d8:announce », « d7:comment », « d4:info »). */
    private val TORRENT_START = Regex("""^d\d{1,4}:""")
    private val BENCODED_KEY = Regex("""\d{1,4}:(announce|announce-list|comment|created by|creation date|encoding|info|nodes|url-list|httpseeds)""")

    internal val PG_COPY = Regex("""^COPY\s+[\w."]+\s*\(([^)]*)\)\s+FROM\s+stdin;""", RegexOption.MULTILINE)
}
