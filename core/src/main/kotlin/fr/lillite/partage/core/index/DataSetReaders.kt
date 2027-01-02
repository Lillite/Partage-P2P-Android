package fr.lillite.partage.core.index

import fr.lillite.partage.core.Bencoding
import fr.lillite.partage.core.Classifier
import fr.lillite.partage.core.index.DataSetFormats.Tally
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.DecodeSequenceMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeToSequence
import java.io.BufferedReader
import java.io.InputStream
import java.security.MessageDigest

/** RS-94: a .torrent file: its v1 hash (SHA-1 of the info dictionary), name, size and first file paths. */
internal object TorrentFileRows {
    fun read(input: InputStream, now: Long, tally: Tally): Sequence<IndexedTorrent> = sequence {
        val bytes = input.use { readUpTo(it, MAX_TORRENT_BYTES) }
        if (bytes == null) tally.unreadable++
        val t = bytes?.let { b ->
            runCatching { torrentOf(b, now, tally) }.getOrElse {
                tally.unreadable++
                null
            }
        }
        if (t != null) yield(t)
    }

    /** Null for a torrent kept out, each counted by its reason (private, v2 only, unreadable). */
    private fun torrentOf(bytes: ByteArray, now: Long, tally: Tally): IndexedTorrent? {
        val top = Bencoding.decodeSpanned(bytes)
        val info = top.values["info"] as? Map<*, *>
        val raw = top.raw("info")
        val name = info?.let { (Bencoding.text(it["name.utf-8"]) ?: Bencoding.text(it["name"]))?.trim() }.orEmpty()
        return when {
            info == null || raw == null || name.isEmpty() -> null.also { tally.unreadable++ }
            isPrivate(info, top.values) -> null.also { tally.privates++ }
            info.containsKey("pieces") -> build(info, raw, name, top.values["creation date"] as? Long, now)
            else -> v2Only(info, raw, name, top.values["creation date"] as? Long, now, tally)
        }
    }

    /** RS-104: a private tracker's torrent without the flag is private too (never asked to the DHT or public trackers). */
    private fun isPrivate(info: Map<*, *>, top: Map<*, *>) = fr.lillite.partage.core.PrivateTrackers.isPrivate((info["private"] as? Long) == 1L, announces(top))

    /** Every tracker a .torrent names (announce and announce-list). */
    private fun announces(top: Map<*, *>): List<String> =
        listOfNotNull(Bencoding.text(top["announce"])) + (top["announce-list"] as? List<*>).orEmpty().flatMap { tier -> (tier as? List<*>).orEmpty().mapNotNull { Bencoding.text(it) } }

    /** RS-114: a v2 torrent alone kept under its v2 hash (SHA-256 of the info dictionary); null if it is none. */
    private fun v2Only(info: Map<*, *>, raw: ByteArray, name: String, creation: Long?, now: Long, tally: Tally): IndexedTorrent? {
        if (!isV2(info)) return null.also { tally.unreadable++ }
        tally.v2Only++
        return build(info, raw, name, creation, now, v2 = true)
    }

    private fun build(info: Map<*, *>, raw: ByteArray, name: String, creation: Long?, now: Long, v2: Boolean = false): IndexedTorrent {
        val hash = MessageDigest.getInstance(if (v2) "SHA-256" else "SHA-1").digest(raw).joinToString("") { "%02x".format(it) }
        val (size, count, paths) = if (v2) v2Content(info, name) else v1Content(info, name)
        val created = creation?.takeIf { it > 0 }?.let { it * 1000 }?.coerceAtMost(now)
        return IndexedTorrent(
            hash = hash, name = name, size = size.coerceAtLeast(0), files = count, paths = paths,
            seen = created ?: now, kind = Classifier.classify(name).kind.name, published = created,
        )
    }

    /** RS-114: a v2 info dictionary (BEP 52): « meta version » 2 and a file tree. */
    private fun isV2(info: Map<*, *>) = info["meta version"] == 2L && info["file tree"] is Map<*, *>

    /** Total size, number of files and first paths of a v1 info dictionary. */
    private fun v1Content(info: Map<*, *>, name: String): Triple<Long, Int, List<String>> {
        val files = (info["files"] as? List<*>)?.mapNotNull { it as? Map<*, *> }
        val size = files?.sumOf { (it["length"] as? Long) ?: 0L } ?: ((info["length"] as? Long) ?: 0L)
        val paths = files?.take(MAX_PATHS)?.map { f ->
            ((f["path.utf-8"] ?: f["path"]) as? List<*>)?.mapNotNull { Bencoding.text(it) }?.joinToString("/").orEmpty()
        }?.filter { it.isNotEmpty() } ?: listOf(name)
        return Triple(size, files?.size ?: 1, paths)
    }

    /** RS-114: the same for a v2 one. */
    private fun v2Content(info: Map<*, *>, name: String): Triple<Long, Int, List<String>> {
        val tree = (info["file tree"] as? Map<*, *>)?.let { v2Files(it) }.orEmpty()
        return Triple(tree.sumOf { it.second }, tree.size.coerceAtLeast(1), tree.map { it.first }.filter { it.isNotEmpty() }.take(MAX_PATHS).ifEmpty { listOf(name) })
    }

    /**
     * RS-114: the files of a v2 « file tree » (BEP 52): each path with its length; the single file
     * of a one-file torrent is its own name. Walked to a bounded depth, every file counted.
     */
    private fun v2Files(tree: Map<*, *>): List<Pair<String, Long>> {
        val out = ArrayList<Pair<String, Long>>()
        fun walk(node: Map<*, *>, path: List<String>, depth: Int) {
            // keys come as ISO-8859-1 (every byte kept): the path is their UTF-8
            val children = node.entries.mapNotNull { (k, v) ->
                val key = (k as? String)?.toByteArray(Charsets.ISO_8859_1)?.toString(Charsets.UTF_8)
                val child = v as? Map<*, *>
                if (key == null || child == null) null else key to child
            }
            for ((key, child) in children) {
                if (key.isEmpty()) {
                    out += path.joinToString("/") to ((child["length"] as? Long) ?: 0L).coerceAtLeast(0)
                } else if (depth < MAX_DEPTH) {
                    walk(child, path + key, depth + 1)
                }
            }
        }
        walk(tree, emptyList(), 0)
        return out
    }

    /** At most [max] bytes of [input], or null when it holds more (not a .torrent then). */
    private fun readUpTo(input: InputStream, max: Int): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(BUFFER)
        var n = input.read(buf)
        while (n >= 0 && out.size() <= max) {
            out.write(buf, 0, n)
            n = input.read(buf)
        }
        return if (out.size() > max) null else out.toByteArray()
    }

    /** RS-114: folders a v2 file tree is walked into, at most. */
    private const val MAX_DEPTH = 32
    private const val MAX_PATHS = 20
    private const val MAX_TORRENT_BYTES = 10 * 1024 * 1024
    private const val BUFFER = 1 shl 16
}

/**
 * RS-94: JSON lines or one array of objects: bitmagnet's import records (`infoHash`, `name`, `size`,
 * `publishedAt`, `contentType`, `source`), apibay's answers (`info_hash`, `name`, `size`, `added`,
 * `seeders`, `leechers`, `num_files`, numbers as text) and any tool with the same field names.
 */
internal object JsonRows {
    @OptIn(ExperimentalSerializationApi::class)
    fun read(input: InputStream, now: Long, tally: Tally): Sequence<IndexedTorrent> = sequence {
        input.use { s ->
            val rows = JSON.decodeToSequence<JsonElement>(s, DecodeSequenceMode.AUTO_DETECT).iterator()
            var next = next(rows, tally)
            while (next != null) {
                for (o in objectsOf(next)) row(o, now, tally)?.let { yield(it) }
                next = next(rows, tally)
            }
        }
    }

    /** The next value, or null at the end or at broken JSON (counted, the rest of the file is then lost). */
    private fun next(rows: Iterator<JsonElement>, tally: Tally): JsonElement? = runCatching { if (rows.hasNext()) rows.next() else null }
        .getOrElse {
            tally.unreadable++
            null
        }

    /**
     * The torrent objects of a value: itself, or those of its arrays when it only wraps them
     * (`{"torrents": [...]}`; such a file is read whole, unlike lines or a top-level array).
     */
    private fun objectsOf(v: JsonElement): List<JsonObject> {
        val o = v as? JsonObject ?: return emptyList()
        if (HASH_KEYS.any { it in o }) return listOf(o)
        val inner = o.values.flatMap { v -> (v as? JsonArray)?.filterIsInstance<JsonObject>()?.filter { r -> HASH_KEYS.any { it in r } }.orEmpty() }
        return inner.ifEmpty { listOf(o) }
    }

    private fun row(o: JsonObject, now: Long, tally: Tally): IndexedTorrent? {
        fun text(vararg keys: String): String? = keys.firstNotNullOfOrNull { k -> (o[k] as? JsonPrimitive)?.takeIf { it.isString || it.content != "null" }?.content }
        val hash = text(*HASH_KEYS)?.let(IndexImport::hashOf)
        val name = text("name", "title")?.trim().orEmpty()
        val private = text("private", "is_private")?.lowercase() in setOf("true", "1", "t")
        if (private) tally.privates++ else if (hash == null || name.isEmpty()) tally.unreadable++
        if (private || hash == null || name.isEmpty()) return null
        val seeds = text("seeders", "seeds")?.toIntOrNull()?.coerceAtLeast(0)
        val published = text("publishedAt", "published_at", "added", "created_at", "created", "discovered_on")?.let(IndexImport::timeOf)?.coerceAtMost(now)
        return IndexedTorrent(
            hash = hash, name = name, size = text("size", "total_size", "size_bytes", "length")?.toLongOrNull()?.coerceAtLeast(0) ?: 0,
            files = 0, seen = published ?: now, published = published,
            kind = Classifier.classify(name).kind.name, seeds = seeds,
            peers = text("leechers", "peers")?.toIntOrNull()?.coerceAtLeast(0),
            // the count is as old as the list: a fresher DHT reading wins at the merge (RS-110)
            scraped = if (seeds == null) null else text("scraped", "scraped_at", "updated_at", "updatedAt")?.let(IndexImport::timeOf)?.coerceAtMost(now) ?: published,
        )
    }

    private val HASH_KEYS = arrayOf("infoHash", "info_hash", "infohash", "hash", "btih")

    private val JSON = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }
}

/** RS-94: Academic Torrents' `database.xml`: one `<item>` per torrent (`title`, `infohash`, `size`, `pubDate`). */
internal object RssRows {
    fun read(input: InputStream, now: Long, tally: Tally): Sequence<IndexedTorrent> = sequence {
        input.bufferedReader(Charsets.UTF_8).use { r ->
            for (item in generateSequence { nextItem(r) }) {
                val hash = tag(item, "infohash")?.let(IndexImport::hashOf)
                val name = tag(item, "title")?.trim().orEmpty()
                val published = tag(item, "pubDate")?.let(::rfc822)?.coerceAtMost(now)
                if (hash == null || name.isEmpty()) tally.unreadable++
                else yield(
                    IndexedTorrent(
                        hash = hash, name = name, size = tag(item, "size")?.trim()?.toLongOrNull()?.coerceAtLeast(0) ?: 0,
                        files = 0, seen = published ?: now, published = published,
                        kind = Classifier.classify(name).kind.name,
                    ),
                )
            }
        }
    }

    /** The text of the next `<item>…</item>`, at most [MAX_ITEM_CHARS] long; null at the end. */
    private fun nextItem(r: BufferedReader): String? {
        val window = StringBuilder()
        var inside = false
        while (true) {
            val c = r.read()
            if (c < 0) return null
            window.append(c.toChar())
            if (!inside) {
                if (window.endsWith("<item>") || window.endsWith("<item ")) {
                    inside = true
                    window.setLength(0)
                } else if (window.length > ITEM_TAG_WINDOW) {
                    window.delete(0, window.length - ITEM_TAG_WINDOW)
                }
            } else if (window.endsWith("</item>")) {
                return window.substring(0, window.length - "</item>".length)
            } else if (window.length > MAX_ITEM_CHARS) {
                // a broken file: drop this item and look for the next one
                inside = false
                window.setLength(0)
            }
        }
    }

    private fun tag(item: String, name: String): String? {
        val m = Regex("""<$name(?:\s[^>]*)?>([\s\S]*?)</$name>""", RegexOption.IGNORE_CASE).find(item) ?: return null
        val v = m.groupValues[1].trim()
        val text = if (v.startsWith("<![CDATA[") && v.endsWith("]]>")) v.substring(9, v.length - 3) else unescapeXml(v)
        return text.ifEmpty { null }
    }

    private fun unescapeXml(s: String): String = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")
        .replace(Regex("&#(x?)([0-9a-fA-F]+);")) { m -> runCatching { String(Character.toChars(m.groupValues[2].toInt(if (m.groupValues[1].isEmpty()) 10 else 16))) }.getOrDefault("") }
        .replace("&amp;", "&")

    private fun rfc822(s: String): Long? = runCatching {
        java.time.ZonedDateTime.parse(s.trim(), java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
    }.getOrNull() ?: IndexImport.timeOf(s)

    private const val MAX_ITEM_CHARS = 64 * 1024
    private const val ITEM_TAG_WINDOW = 16
}

/**
 * RS-94: a PostgreSQL text dump: the rows of each `COPY <table> (<columns>) FROM stdin;` block whose
 * columns hold an info-hash and a name (bitmagnet's `torrents`, magnetico's), until `\.`. A
 * `private` column set to true keeps the row out.
 */
internal object PgDumpRows {
    fun read(input: InputStream, now: Long, tally: Tally): Sequence<IndexedTorrent> = sequence {
        input.bufferedReader(Charsets.UTF_8).use { r ->
            var cols: IndexImport.Columns? = null
            for (line in r.lineSequence()) {
                val c = cols
                when {
                    c == null -> DataSetFormats.PG_COPY.find(line)?.let { m -> cols = IndexImport.Columns.of(m.groupValues[1].split(',').map { it.trim().trim('"') }) }
                    line == "\\." -> cols = null
                    else -> c.read(line.split('\t').map(::unescapeCopy), now, tally)?.let { yield(it) }
                }
            }
        }
    }

    /** A field of COPY's text form: `\N` is null (read as empty), backslash escapes undone; a bytea stays `\x…`. */
    private fun unescapeCopy(f: String): String {
        if (f == "\\N") return ""
        if (f.startsWith("\\\\x")) return f.substring(1)
        if (!f.contains('\\')) return f
        val out = StringBuilder(f.length)
        var i = 0
        while (i < f.length) {
            val ch = f[i]
            if (ch == '\\' && i + 1 < f.length) {
                out.append(
                    when (val n = f[i + 1]) {
                        't' -> '\t'
                        'n' -> '\n'
                        'r' -> '\r'
                        'b' -> '\b'
                        'f' -> '\u000C'
                        'v' -> '\u000B'
                        else -> n
                    },
                )
                i += 2
            } else {
                out.append(ch)
                i++
            }
        }
        return out.toString()
    }
}
