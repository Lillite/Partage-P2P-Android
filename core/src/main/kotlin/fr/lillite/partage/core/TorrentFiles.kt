package fr.lillite.partage.core

import fr.lillite.partage.core.i18n.Texts
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.security.MessageDigest

/**
 * Reading and completing .torrent files without any network or native code, so that a torrent
 * can be saved to the device, shared or turned into a magnet from any screen.
 *
 * The info dictionary is always kept byte for byte: its hash is the torrent's identity, so
 * re-encoding it (even with the same values) could change the torrent.
 */
object TorrentFiles {

    /** What is worth knowing about a .torrent before saving or sharing it. */
    data class Info(
        val name: String,
        /** SHA-1 of the info dictionary (v1 and hybrid torrents), hex. */
        val v1Hash: String?,
        /** SHA-256 of the info dictionary (v2 and hybrid torrents), hex. */
        val v2Hash: String?,
        /** Trackers in tier order, without duplicates. */
        val trackers: List<String>,
        val webSeeds: List<String>,
        /** The "private" flag of the info dictionary (BEP 27). */
        val privateFlag: Boolean,
    ) {
        /** A personal key in a tracker address (passkey, long token in the path). */
        val hasPersonalKey: Boolean get() = trackers.any(::isPersonalTracker)

        /**
         * True when handing the file to someone else could get its owner banned: a private torrent
         * carries the tracker address with the owner's key.
         */
        val isPersonal: Boolean get() = privateFlag || hasPersonalKey

        /** A magnet with every hash, the name, the trackers and the web seeds. */
        fun magnet(): String = buildString {
            append("magnet:?")
            val parts = mutableListOf<String>()
            v1Hash?.let { parts += "xt=urn:btih:$it" }
            v2Hash?.let { parts += "xt=urn:btmh:1220$it" }
            if (name.isNotBlank()) parts += "dn=" + encode(name)
            trackers.forEach { parts += "tr=" + encode(it) }
            webSeeds.forEach { parts += "ws=" + encode(it) }
            append(parts.joinToString("&"))
        }

        /** A name the device's file pickers accept, ending in .torrent. */
        val fileName: String get() = fileNameFor(name)
    }

    /** Largest .torrent read (the engine refuses larger ones too). */
    const val MAX_SIZE = 10 * 1024 * 1024
    private const val MAX_NAME_BYTES = 200
    private val personalParam = Regex("[?&](passkey|authkey|torrent_pass|pk|uid|secure|key|apikey|rsskey)=")

    /** Reads a .torrent. Throws [IllegalArgumentException] when it is not one. */
    fun inspect(bytes: ByteArray): Info {
        val top = decodeTop(bytes)
        val infoSpan = top.spans["info"] ?: throw IllegalArgumentException(Texts.get("torrent.file.noInfo"))
        val infoRaw = bytes.copyOfRange(infoSpan.first, infoSpan.last + 1)
        @Suppress("UNCHECKED_CAST")
        val info = top.values["info"] as? Map<String, Any> ?: throw IllegalArgumentException(Texts.get("torrent.file.badInfo"))
        val v1 = if (info.containsKey("pieces")) hex(MessageDigest.getInstance("SHA-1").digest(infoRaw)) else null
        val v2 = if ((info["meta version"] as? Long) == 2L) hex(MessageDigest.getInstance("SHA-256").digest(infoRaw)) else null
        require(v1 != null || v2 != null) { Texts.get("torrent.file.noPieces") }
        val name = text(info["name.utf-8"]) ?: text(info["name"]) ?: ""
        return Info(
            name = name,
            v1Hash = v1,
            v2Hash = v2,
            trackers = trackersOf(top.values),
            webSeeds = webSeedsOf(top.values),
            privateFlag = (info["private"] as? Long) == 1L,
        )
    }

    /**
     * Adds the trackers and web seeds that are missing from [bytes] (typically those of the magnet
     * the metadata came from, since peers only send the info dictionary). Everything already in the
     * file is kept as it is; the info dictionary is copied unchanged.
     */
    fun complete(
        bytes: ByteArray,
        trackers: List<String>,
        webSeeds: List<String> = emptyList(),
        createdBy: String = "Partage P2P",
        creationDate: Long? = System.currentTimeMillis() / 1000,
    ): ByteArray {
        val top = decodeTop(bytes)
        val infoSpan = top.spans["info"] ?: throw IllegalArgumentException(Texts.get("torrent.file.noInfo"))
        val have = trackersOf(top.values)
        val addTrackers = trackers.map { it.trim() }.filter { it.isNotEmpty() && it !in have }.distinct()
        val haveSeeds = webSeedsOf(top.values)
        val addSeeds = webSeeds.map { it.trim() }.filter { it.isNotEmpty() && it !in haveSeeds }.distinct()
        val missingMeta = "created by" !in top.values || ("creation date" !in top.values && creationDate != null)
        if (addTrackers.isEmpty() && addSeeds.isEmpty() && !missingMeta) return bytes

        // Every key except info is re-encoded from its decoded value; info is copied as raw bytes.
        val out = linkedMapOf<String, Any>()
        // Entries this function does not write are copied as they were, byte for byte.
        top.spans.forEach { (k, span) -> out[k] = Raw(bytes.copyOfRange(span.first, span.last + 1)) }
        val tiers = mutableListOf<List<String>>()
        @Suppress("UNCHECKED_CAST")
        (top.values["announce-list"] as? List<Any>)?.forEach { tier ->
            (tier as? List<Any>)?.mapNotNull { text(it) }?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() }?.let { tiers += it }
        }
        val announce = text(top.values["announce"])
        if (tiers.isEmpty() && announce != null && addTrackers.isNotEmpty()) tiers += listOf(announce)
        addTrackers.forEach { tiers += listOf(it) }
        if (addTrackers.isNotEmpty() && tiers.isNotEmpty()) out["announce-list"] = tiers.map { t -> t.map { utf8(it) } }
        if (announce == null && (tiers.firstOrNull()?.firstOrNull() != null)) out["announce"] = utf8(tiers.first().first())
        if (addSeeds.isNotEmpty()) out["url-list"] = (haveSeeds + addSeeds).map { utf8(it) }
        if ("created by" !in out) out["created by"] = utf8(createdBy)
        if ("creation date" !in out && creationDate != null) out["creation date"] = creationDate
        return ByteArrayOutputStream().also { encode(out, it) }.toByteArray()
    }

    /**
     * Adds (or replaces) the "source" key of the info dictionary, the tag private trackers ask for
     * so that the same files give a torrent of their own (cross-seeding). Every other value of the
     * info dictionary is copied byte for byte; the torrent gets a new identity, which is the point.
     * A blank [source] returns [bytes] unchanged.
     */
    fun withInfoSource(bytes: ByteArray, source: String): ByteArray {
        val tag = source.trim()
        if (tag.isEmpty()) return bytes
        val top = decodeTop(bytes)
        val infoSpan = top.spans["info"] ?: throw IllegalArgumentException(Texts.get("torrent.file.noInfo"))
        require(bytes[infoSpan.first] == 'd'.code.toByte()) { Texts.get("torrent.file.badInfo") }
        // The info dictionary's own entries, each kept as raw bytes.
        val info = linkedMapOf<String, Any>()
        val r = Reader(bytes)
        r.pos = infoSpan.first + 1
        while (r.peek() != 'e'.code) {
            val key = String(r.string(), Charsets.ISO_8859_1)
            val start = r.pos
            r.value(1)
            info[key] = Raw(bytes.copyOfRange(start, r.pos))
        }
        info["source"] = utf8(tag)
        val out = linkedMapOf<String, Any>()
        top.spans.forEach { (k, span) -> out[k] = Raw(bytes.copyOfRange(span.first, span.last + 1)) }
        out["info"] = info
        return ByteArrayOutputStream().also { encode(out, it) }.toByteArray()
    }

    /** Size facts of a .torrent: shown once a torrent is created. */
    data class Layout(val pieceLength: Long, val pieces: Int, val files: Int, val totalSize: Long, val source: String?)

    /** Reads the piece length, piece count, files (pad files left out) and total size of [bytes]. */
    fun layout(bytes: ByteArray): Layout {
        val top = decodeTop(bytes)
        @Suppress("UNCHECKED_CAST")
        val info = top.values["info"] as? Map<String, Any> ?: throw IllegalArgumentException(Texts.get("torrent.file.badInfo"))
        val pieceLength = info["piece length"] as? Long ?: throw IllegalArgumentException(Texts.get("torrent.file.noPieceLength"))
        require(pieceLength > 0) { Texts.get("torrent.file.badPieceLength") }
        val sizes = mutableListOf<Long>()
        val single = info["length"] as? Long
        val v1Files = info["files"] as? List<*>
        when {
            single != null -> sizes += single
            v1Files != null -> v1Files.forEach { f ->
                val m = f as? Map<*, *> ?: return@forEach
                val attr = text(m["attr"]).orEmpty()
                if ('p' !in attr) (m["length"] as? Long)?.let(sizes::add)
            }
            else -> (info["file tree"] as? Map<*, *>)?.let { walkTree(it, sizes, 0) }
        }
        val total = sizes.sum()
        val pieces = (info["pieces"] as? ByteArray)?.size?.div(20)
            ?: sizes.sumOf { ((it + pieceLength - 1) / pieceLength).toInt() }
        return Layout(pieceLength, pieces, sizes.size, total, text(info["source"]))
    }

    private fun walkTree(node: Map<*, *>, out: MutableList<Long>, depth: Int) {
        require(depth < 64) { Texts.get("torrent.file.tooDeep") }
        node.forEach { (k, v) ->
            val child = v as? Map<*, *> ?: return@forEach
            if (k == "") (child["length"] as? Long)?.let(out::add) else walkTree(child, out, depth + 1)
        }
    }

    /** True when a tracker address carries a personal key (passkey=…, or a long token with digits). */
    fun isPersonalTracker(url: String): Boolean {
        val u = url.lowercase()
        if (personalParam.containsMatchIn(u)) return true
        val path = u.substringAfter("://").substringAfter('/', "").substringBefore('?')
        return path.split('/').any { seg -> seg.length >= 24 && seg.all { it.isLetterOrDigit() } && seg.any { it.isDigit() } && seg.any { it.isLetter() } }
    }

    /** "Big Buck Bunny: 1080p?" → "Big Buck Bunny_ 1080p_.torrent". */
    fun fileNameFor(name: String): String {
        var clean = name.map { c -> if (c in "/\\:*?\"<>|" || c.code < 32) '_' else c }.joinToString("")
            .trim().trimStart('.')
        // File systems allow 255 bytes: keep room for ".torrent" and never cut a character in two.
        while (clean.toByteArray(Charsets.UTF_8).size > MAX_NAME_BYTES) {
            clean = clean.dropLast(if (clean.length >= 2 && clean[clean.length - 1].isLowSurrogate()) 2 else 1)
        }
        val base = clean.trim().ifEmpty { "torrent" }
        return if (base.endsWith(".torrent", ignoreCase = true)) base else "$base.torrent"
    }

    // ---- bencode ----

    private class Top(val values: Map<String, Any>, val spans: Map<String, IntRange>)
    private class Raw(val bytes: ByteArray)

    private fun decodeTop(bytes: ByteArray): Top {
        require(bytes.size <= MAX_SIZE) { Texts.get("torrent.file.tooBig") }
        require(bytes.isNotEmpty() && bytes[0] == 'd'.code.toByte()) { Texts.get("torrent.file.notTorrent") }
        val r = Reader(bytes)
        val spans = mutableMapOf<String, IntRange>()
        val values = linkedMapOf<String, Any>()
        r.pos = 1
        while (r.peek() != 'e'.code) {
            val key = String(r.string(), Charsets.ISO_8859_1)
            val start = r.pos
            values[key] = r.value(0)
            spans[key] = start until r.pos
        }
        return Top(values, spans)
    }

    private class Reader(val b: ByteArray) {
        var pos = 0
        fun peek(): Int = if (pos < b.size) b[pos].toInt() and 0xFF else throw IllegalArgumentException(Texts.get("torrent.file.truncated"))

        fun value(depth: Int): Any {
            require(depth < 64) { Texts.get("torrent.file.tooNested") }
            return when (peek().toChar()) {
                'i' -> { pos++; val end = indexOf('e'); val n = String(b, pos, end - pos, Charsets.US_ASCII).toLong(); pos = end + 1; n }
                'l' -> { pos++; val l = mutableListOf<Any>(); while (peek() != 'e'.code) l += value(depth + 1); pos++; l }
                'd' -> {
                    pos++
                    val m = linkedMapOf<String, Any>()
                    while (peek() != 'e'.code) { val k = String(string(), Charsets.ISO_8859_1); m[k] = value(depth + 1) }
                    pos++; m
                }
                in '0'..'9' -> string()
                else -> throw IllegalArgumentException(Texts.get("torrent.file.invalid"))
            }
        }

        fun string(): ByteArray {
            val colon = indexOf(':')
            val len = String(b, pos, colon - pos, Charsets.US_ASCII).toIntOrNull() ?: throw IllegalArgumentException(Texts.get("torrent.file.invalid"))
            require(len >= 0 && colon + 1 + len <= b.size) { Texts.get("torrent.file.truncated") }
            pos = colon + 1 + len
            return b.copyOfRange(colon + 1, colon + 1 + len)
        }

        private fun indexOf(c: Char): Int {
            var i = pos
            while (i < b.size && b[i] != c.code.toByte()) { require(i - pos < 32) { Texts.get("torrent.file.invalid") }; i++ }
            require(i < b.size) { Texts.get("torrent.file.truncated") }
            return i
        }
    }

    private fun encode(v: Any, out: ByteArrayOutputStream) {
        when (v) {
            is Raw -> out.write(v.bytes)
            is Long -> out.write("i${v}e".toByteArray())
            is Int -> out.write("i${v}e".toByteArray())
            is ByteArray -> { out.write("${v.size}:".toByteArray()); out.write(v) }
            is List<*> -> { out.write('l'.code); v.forEach { encode(it!!, out) }; out.write('e'.code) }
            is Map<*, *> -> {
                out.write('d'.code)
                // Keys sorted as raw byte strings, as bencode requires.
                v.entries.sortedWith { a, b -> compareBytes((a.key as String).toByteArray(Charsets.ISO_8859_1), (b.key as String).toByteArray(Charsets.ISO_8859_1)) }
                    .forEach { (k, value) -> encode((k as String).toByteArray(Charsets.ISO_8859_1), out); encode(value!!, out) }
                out.write('e'.code)
            }
            else -> throw IllegalArgumentException(Texts.get("torrent.file.notEncodable"))
        }
    }

    private fun compareBytes(a: ByteArray, b: ByteArray): Int {
        for (i in 0 until minOf(a.size, b.size)) {
            val d = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
            if (d != 0) return d
        }
        return a.size - b.size
    }

    private fun trackersOf(top: Map<String, Any>): List<String> {
        val out = LinkedHashSet<String>()
        (top["announce-list"] as? List<*>)?.forEach { tier -> (tier as? List<*>)?.forEach { t -> text(t)?.trim()?.takeIf { it.isNotEmpty() }?.let(out::add) } }
        text(top["announce"])?.trim()?.takeIf { it.isNotEmpty() }?.let(out::add)
        return out.toList()
    }

    private fun webSeedsOf(top: Map<String, Any>): List<String> = when (val u = top["url-list"]) {
        is ByteArray -> listOfNotNull(text(u)?.takeIf { it.isNotBlank() })
        is List<*> -> u.mapNotNull { text(it)?.takeIf { s -> s.isNotBlank() } }
        else -> emptyList()
    }

    private fun text(v: Any?): String? = (v as? ByteArray)?.toString(Charsets.UTF_8)
    private fun utf8(s: String): ByteArray = s.toByteArray(Charsets.UTF_8)
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun encode(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}
