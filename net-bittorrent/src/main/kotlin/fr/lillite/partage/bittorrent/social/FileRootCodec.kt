package fr.lillite.partage.bittorrent.social

import java.nio.ByteBuffer

/**
 * LF-17, spec PP-09 (section « Racines de fichiers »): a public torrent seeded by a Partage P2P user
 * says, in the DHT Vuze, under each BEP 52 file root of its big files, « this file is in torrent X ».
 * Another user's « Semblables » tab asks for the roots of its own files and finds the other torrents
 * that hold the same file, whatever its name. A value is a claim, not a proof: it is shown as
 * « contenu annoncé », never as « même contenu certain », until the torrent is added and checked.
 *
 * Value layout: version (1 byte, 1), info hash v1 (20), total size of the torrent (u64 BE), name
 * length (u8) and name (UTF-8, at most [MAX_NAME_BYTES] bytes, cut on a character boundary).
 */
object FileRootCodec {
    const val VERSION = 1
    const val ROOT_SIZE = 32
    private const val HASH_SIZE = 20
    const val MAX_NAME_BYTES = 200
    private const val HEAD = 1 + HASH_SIZE + 8 + 1
    private val TAG = "partage-racine".toByteArray(Charsets.US_ASCII)

    /** At most this many files of one torrent are said (the biggest ones). */
    const val MAX_FILES = 8

    /** A torrent another user said holds a file. */
    data class Seen(val v1Hash: String, val size: Long, val name: String)

    /** The key of [root] in the DHT Vuze (its SHA-1 is the DHT target). */
    fun dhtKey(root: ByteArray): ByteArray {
        require(root.size == ROOT_SIZE)
        return root + TAG
    }

    fun encode(v1Hash: ByteArray, size: Long, name: String): ByteArray {
        require(v1Hash.size == HASH_SIZE && size >= 0)
        val n = cut(name, MAX_NAME_BYTES)
        return ByteBuffer.allocate(HEAD + n.size).put(VERSION.toByte()).put(v1Hash).putLong(size).put(n.size.toByte()).put(n).array()
    }

    /** null for anything that is not exactly a version-1 value. */
    fun decode(value: ByteArray): Seen? {
        if (value.size < HEAD || value[0].toInt() != VERSION) return null
        val b = ByteBuffer.wrap(value)
        b.get()
        val hash = ByteArray(HASH_SIZE).also { b.get(it) }
        val size = b.long
        val len = b.get().toInt() and 0xFF
        val ok = size >= 0 && len <= MAX_NAME_BYTES && value.size == HEAD + len && hash.any { it != 0.toByte() }
        // a name that is not exact UTF-8 makes the whole value wrong
        val name = if (!ok) null else runCatching { Charsets.UTF_8.newDecoder().decode(b).toString() }.getOrNull()
        return name?.let { Seen(hash.joinToString("") { "%02x".format(it) }, size, it) }
    }

    /** The UTF-8 bytes of [s], cut so that no character is split. */
    private fun cut(s: String, max: Int): ByteArray {
        val all = s.toByteArray(Charsets.UTF_8)
        if (all.size <= max) return all
        var end = max
        while (end > 0 && (all[end].toInt() and 0xC0) == 0x80) end--
        return all.copyOf(end)
    }
}
