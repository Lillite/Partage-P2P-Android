package fr.lillite.partage.core.index

import fr.lillite.partage.core.Classifier
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * RS-143, part 2: the public part of the eMule index sent from one user of the app to another,
 * page after page, when the one who sends turned the sharing on and the one who receives asked
 * for it. The same files as the export ([Ed2kIndexExport]): what the harvest saw, never what the
 * user's searches brought nor a file named with one of their words, never a source address.
 *
 * A request is only a cursor (a row id of the sender's base): no word searched leaves the phone.
 * An answer: version, more, next cursor, count, then each file (MD4, name, size, sources, complete
 * sources, last seen). What is received is checked before it is kept ([decodeAnswer]).
 */
object Ed2kIndexShare {
    const val VERSION = 1

    /** Answers stay under this size (the same bound as the shared DHT index). */
    const val MAX_ANSWER = 64 * 1024

    /** Rows read from the base for one answer at most. */
    const val PAGE = 1_000
    const val MAX_NAME = 300

    /** eD2k files end at 256 GiB. */
    const val MAX_SIZE = 1L shl 38
    const val MAX_SOURCES = 1_000_000
    private const val HEAD = 1 + 1 + 8 + 2
    private const val MD4_BYTES = 16
    private const val DAY = 86_400_000L
    private val CONTROL = Regex("\\p{Cntrl}")

    data class Entry(val md4: String, val name: String, val size: Long, val sources: Int, val complete: Int, val seen: Long)

    /** [next]: the cursor of the next request; [more]: the sender has more after it. */
    data class Answer(val entries: List<Entry>, val next: Long, val more: Boolean)

    fun encodeRequest(after: Long): ByteArray = bytes { o ->
        o.writeByte(VERSION)
        o.writeLong(after.coerceAtLeast(0))
    }

    /** The cursor asked for; null when the request is not one. */
    fun decodeRequest(b: ByteArray): Long? = runCatching {
        if (b.size != 1 + 8) return null
        DataInputStream(b.inputStream()).use { i ->
            if (i.readUnsignedByte() != VERSION) return null
            i.readLong().takeIf { it >= 0 }
        }
    }.getOrNull()

    /**
     * The answer to [request] from [page] (rows after a row id, at most a count), leaving out the
     * files [Ed2kIndexExport.isPersonal] names; null when the request is malformed. A file left out
     * still moves the cursor, a file that does not fit any more does not.
     */
    fun serve(request: ByteArray, page: (Long, Int) -> List<Pair<Long, Ed2kStoredFile>>, personal: Set<String>): ByteArray? {
        val after = decodeRequest(request) ?: return null
        val rows = page(after, PAGE)
        val body = ByteArrayOutputStream()
        var next = after
        var count = 0
        var full = false
        DataOutputStream(body).use { o ->
            for ((id, f) in rows) {
                // a file left out (personal, unreadable) still moves the cursor
                val one = if (Ed2kIndexExport.isPersonal(f.name, personal)) null else entryBytes(f)
                if (one != null && HEAD + body.size() + one.size > MAX_ANSWER) {
                    full = true
                    break
                }
                if (one != null) {
                    o.write(one)
                    count++
                }
                next = id
            }
        }
        val more = full || rows.size >= PAGE
        return bytes { o ->
            o.writeByte(VERSION)
            o.writeBoolean(more)
            o.writeLong(next)
            o.writeShort(count)
            o.write(body.toByteArray())
        }
    }

    /**
     * What an answer holds, checked: a real MD4, a name, a size eD2k allows, sane counts, a date
     * no later than tomorrow, never a banned name (child abuse); null when the answer is malformed
     * or does not move the cursor past [after] while it says there is more.
     */
    fun decodeAnswer(b: ByteArray, after: Long, now: Long = System.currentTimeMillis()): Answer? = runCatching {
        if (b.size > MAX_ANSWER) return null
        DataInputStream(b.inputStream()).use { i ->
            if (i.readUnsignedByte() != VERSION) return null
            val more = i.readBoolean()
            val next = i.readLong()
            val n = i.readUnsignedShort()
            val stuck = more && next == after
            if (n > PAGE || next < after || stuck) return null
            val list = ArrayList<Entry>(n)
            val seenHashes = HashSet<String>()
            repeat(n) {
                val h = ByteArray(MD4_BYTES).also { i.readFully(it) }
                val name = i.readUTF()
                val size = i.readLong()
                val sources = i.readInt()
                val complete = i.readInt()
                val seen = i.readLong()
                val md4 = h.joinToString("") { "%02x".format(it) }
                checked(md4, name, size, sources, complete, seen, now)?.takeIf { seenHashes.add(it.md4) }?.let(list::add)
            }
            if (i.read() != -1) return null
            Answer(list, next, more)
        }
    }.getOrNull()

    private fun checked(md4: String, name: String, size: Long, sources: Int, complete: Int, seen: Long, now: Long): Entry? {
        val clean = name.replace(CONTROL, " ").trim().take(MAX_NAME)
        if (md4 == "0".repeat(MD4_BYTES * 2) || clean.isEmpty() || size !in 1..MAX_SIZE) return null
        if (Classifier.classify(clean).banned) return null
        val s = sources.coerceIn(0, MAX_SOURCES)
        return Entry(md4, clean, size, s, complete.coerceIn(0, s), seen.takeIf { it in 1..(now + DAY) } ?: 0L)
    }

    private fun entryBytes(f: Ed2kStoredFile): ByteArray? {
        if (f.md4.length != MD4_BYTES * 2) return null
        val md4 = runCatching { ByteArray(MD4_BYTES) { f.md4.substring(it * 2, it * 2 + 2).toInt(16).toByte() } }.getOrNull() ?: return null
        return bytes { x ->
            x.write(md4)
            x.writeUTF(f.name.replace(CONTROL, " ").take(MAX_NAME))
            x.writeLong(f.size)
            x.writeInt(f.sources.coerceAtLeast(0))
            x.writeInt(f.complete.coerceAtLeast(0))
            x.writeLong(f.seen)
        }
    }

    private inline fun bytes(f: (DataOutputStream) -> Unit): ByteArray =
        ByteArrayOutputStream().also { b -> DataOutputStream(b).use(f) }.toByteArray()
}
