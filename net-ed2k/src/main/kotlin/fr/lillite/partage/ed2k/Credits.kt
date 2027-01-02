package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.writeBytesAtomically
import fr.lillite.partage.core.i18n.Texts
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.sqrt

/** What we exchanged with one client (by user hash), as eMule's clients.met keeps it. */
data class Credit(
    /** Bytes we sent to this client. */
    val uploaded: Long = 0,
    /** Bytes this client sent us. */
    val downloaded: Long = 0,
    /** Unix time (s) we last dealt with it. */
    val lastSeen: Long = 0,
    /** Its RSA public key once secure identification is in place (step 4); empty until then. */
    val publicKey: ByteArray = ByteArray(0),
) {
    /**
     * eMule's credit factor (1 to 10): those who gave us a lot wait less in our queue.
     * ratio 1 = 2 × received / sent, ratio 2 = √(received in MiB + 2); the smaller one counts.
     */
    val factor: Double
        get() {
            if (downloaded < 1_048_576L) return 1.0
            val r1 = if (uploaded == 0L) 10.0 else downloaded * 2.0 / uploaded
            val r2 = sqrt(downloaded / 1_048_576.0 + 2.0)
            return minOf(r1, r2).coerceIn(1.0, 10.0)
        }

    override fun equals(other: Any?) = other is Credit && other.uploaded == uploaded && other.downloaded == downloaded &&
        other.lastSeen == lastSeen && other.publicKey.contentEquals(publicKey)
    override fun hashCode() = (uploaded * 31 + downloaded).hashCode()
}

/**
 * Credits of every client, in eMule's clients.met layout (so they can be brought over
 * from a computer, step 4). Entries unseen for 150 days are dropped, as eMule does.
 */
class Credits(private val file: File, private val now: () -> Long = { System.currentTimeMillis() / 1000 }) {
    private val map = ConcurrentHashMap<String, Credit>()
    @Volatile private var dirty = false

    val size: Int get() = map.size

    fun load() {
        map.clear()
        dirty = false
        runCatching { if (file.isFile) read(file.readBytes()).forEach { (k, v) -> map[k] = v } }
            .onFailure { Journal.w(TAG, "clients.met illisible : ${it.message}") }
    }

    fun get(userHash: String): Credit = map[userHash] ?: Credit()

    fun factor(userHash: String): Double = map[userHash]?.factor ?: 1.0

    fun addUploaded(userHash: String, bytes: Long) {
        if (bytes <= 0) return
        map.merge(userHash, Credit(uploaded = bytes, lastSeen = now())) { a, _ -> a.copy(uploaded = a.uploaded + bytes, lastSeen = now()) }
        dirty = true
    }

    fun addDownloaded(userHash: String, bytes: Long) {
        if (bytes <= 0) return
        map.merge(userHash, Credit(downloaded = bytes, lastSeen = now())) { a, _ -> a.copy(downloaded = a.downloaded + bytes, lastSeen = now()) }
        dirty = true
    }

    /**
     * Records the client's public key (secure identification). False when we already hold a
     * different key for this user hash: someone is claiming another client's credits.
     */
    fun setKey(userHash: String, key: ByteArray): Boolean {
        if (key.isEmpty() || key.size > KEY_MAX) return false
        val old = map[userHash]?.publicKey
        if (old != null && old.isNotEmpty()) return old.contentEquals(key)
        map.merge(userHash, Credit(lastSeen = now(), publicKey = key)) { a, _ -> a.copy(publicKey = key) }
        dirty = true
        return true
    }

    /** The key of a contact, proved from its own address, instead of the one somebody gave before it (ED-94). */
    fun replaceKey(userHash: String, key: ByteArray) {
        if (key.isEmpty() || key.size > KEY_MAX) return
        map.merge(userHash, Credit(lastSeen = now(), publicKey = key)) { a, _ -> a.copy(publicKey = key) }
        dirty = true
    }

    fun seen(userHash: String) {
        map.computeIfPresent(userHash) { _, a -> a.copy(lastSeen = now()) }
    }

    fun all(): Map<String, Credit> = map.toMap()

    /**
     * Another client's clients.met (ED-65): each counter keeps the larger value, so importing
     * twice counts nothing twice; a known key is never replaced (secure identification).
     */
    fun importMerge(other: Map<String, Credit>): Int {
        other.forEach { (h, c) ->
            map.merge(h, c) { a, b ->
                a.copy(
                    uploaded = maxOf(a.uploaded, b.uploaded), downloaded = maxOf(a.downloaded, b.downloaded),
                    lastSeen = maxOf(a.lastSeen, b.lastSeen), publicKey = if (a.publicKey.isNotEmpty()) a.publicKey else b.publicKey,
                )
            }
        }
        if (other.isNotEmpty()) dirty = true
        return other.size
    }

    fun save() {
        if (!dirty) return
        val cutoff = now() - 150L * 86_400
        map.entries.removeIf { it.value.lastSeen in 1 until cutoff }
        runCatching {
            file.parentFile?.mkdirs()
            file.writeBytesAtomically(write(map))
            dirty = false
        }.onFailure { Journal.w(TAG, "clients.met non sauvegardé : ${it.message}") }
    }

    companion object {
        private const val TAG = "eMule client"
        private const val VERSION_29 = 0x12.toByte()
        private const val KEY_MAX = 80

        /** clients.met: header 0x12, count, then hash, sizes (low and high words), last seen and key. */
        fun read(bytes: ByteArray): Map<String, Credit> {
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            if (bytes.size < 5 || b.get() != VERSION_29) throw TagFormatException(Texts.get("ed2k.credits.fichierClientsMet"))
            val count = b.int.toLong() and 0xFFFFFFFFL
            val out = HashMap<String, Credit>()
            for (i in 0 until minOf(count, 2_000_000L)) {
                if (b.remaining() < 16 + 4 * 5 + 2 + 1 + KEY_MAX) break
                val hash = ByteArray(16).also { b.get(it) }.joinToString("") { "%02x".format(it) }
                val upLo = b.int.toLong() and 0xFFFFFFFFL
                val downLo = b.int.toLong() and 0xFFFFFFFFL
                val seen = b.int.toLong() and 0xFFFFFFFFL
                val upHi = b.int.toLong() and 0xFFFFFFFFL
                val downHi = b.int.toLong() and 0xFFFFFFFFL
                b.short // reserved
                val keySize = (b.get().toInt() and 0xFF).coerceAtMost(KEY_MAX)
                val key = ByteArray(KEY_MAX).also { b.get(it) }.copyOf(keySize)
                out[hash] = Credit(upLo or (upHi shl 32), downLo or (downHi shl 32), seen, key)
            }
            return out
        }

        fun write(m: Map<String, Credit>): ByteArray {
            val b = ByteBuffer.allocate(5 + m.size * (16 + 4 * 5 + 2 + 1 + KEY_MAX)).order(ByteOrder.LITTLE_ENDIAN)
            b.put(VERSION_29).putInt(m.size)
            for ((hash, c) in m) {
                for (i in 0 until 16) b.put(hash.substring(i * 2, i * 2 + 2).toInt(16).toByte())
                b.putInt(c.uploaded.toInt()).putInt(c.downloaded.toInt()).putInt(c.lastSeen.toInt())
                b.putInt((c.uploaded ushr 32).toInt()).putInt((c.downloaded ushr 32).toInt()).putShort(0)
                val key = c.publicKey.copyOf(minOf(c.publicKey.size, KEY_MAX))
                b.put(key.size.toByte()).put(key.copyOf(KEY_MAX))
            }
            return b.array()
        }
    }
}
