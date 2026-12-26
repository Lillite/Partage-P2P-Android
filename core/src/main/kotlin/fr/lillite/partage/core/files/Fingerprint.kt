package fr.lillite.partage.core.files

import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.core.readInto
import java.io.File
import java.security.MessageDigest

/**
 * The fingerprints of a file computed in one read (CF-51): SHA-1, SHA-256 and the BitTorrent v2
 * « pieces root » (BEP 52: SHA-256 merkle tree of 16 KiB blocks, padded with zero hashes), which
 * does not depend on the piece size and identifies the file inside any v2 torrent. The eD2k
 * hash (MD4 of 9.28 MB parts, and AICH) comes from the eMule engine.
 */
// SHA-1 is computed only to identify a file against a published SHA-1 (many sites still give one), never to
// secure anything: the screen says so when a match rests on it, and SHA-256 is always shown alongside.
object Fingerprint {
    data class Result(val size: Long, val sha1: String, val sha256: String, val btV2Root: String?)

    private const val BLOCK = 16 * 1024

    fun of(f: File, cancelled: () -> Boolean = { false }, progress: (Long) -> Unit = {}): Result =
        f.inputStream().use { of(it, cancelled, progress) }

    /** Same from a stream (a file picked through Android's document picker). */
    fun of(stream: java.io.InputStream, cancelled: () -> Boolean = { false }, progress: (Long) -> Unit = {}): Result {
        val sha1 = MessageDigest.getInstance("SHA-1")
        val sha256 = MessageDigest.getInstance("SHA-256")
        val leaf = MessageDigest.getInstance("SHA-256")
        val leaves = ArrayList<ByteArray>()
        var done = 0L
        stream.buffered(1 shl 20).let { input ->
            val buf = ByteArray(BLOCK)
            while (true) {
                if (cancelled()) throw InterruptedException(Texts.get("files.hashCancelled"))
                val n = input.readInto(buf)
                if (n <= 0) break
                sha1.update(buf, 0, n); sha256.update(buf, 0, n)
                leaf.update(buf, 0, n); leaves += leaf.digest()
                done += n
                if (leaves.size % 64 == 0) progress(done)
                if (n < BLOCK) break
            }
        }
        progress(done)
        return Result(done, hex(sha1.digest()), hex(sha256.digest()), if (done == 0L) null else hex(merkleRoot(leaves)))
    }

    /** BEP 52 merkle root over [leaves], padded to a power of two with zero hashes. */
    fun merkleRoot(leaves: List<ByteArray>): ByteArray {
        var layer = leaves
        var width = 1
        while (width < layer.size) width = width shl 1
        var zero = ByteArray(32)
        if (layer.size < width) layer = layer + List(width - layer.size) { zero }
        val md = MessageDigest.getInstance("SHA-256")
        while (layer.size > 1) {
            layer = layer.chunked(2).map { (a, b) -> md.update(a); md.update(b); md.digest() }
            md.update(zero); md.update(zero); zero = md.digest()
        }
        return layer[0]
    }

    fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }

    /**
     * Compares a fingerprint the user pasted (any of ours, any case, with or without a
     * « sha256: » or « urn:…: » prefix) with [r] and the eD2k hash; null when it matches none.
     */
    fun matches(pasted: String, r: Result, ed2k: String?): String? {
        val p = pasted.trim().substringAfterLast(':').lowercase().filter { it.isLetterOrDigit() }
        if (p.isEmpty()) return null
        return when (p) {
            r.sha1 -> "SHA-1"
            r.sha256 -> "SHA-256"
            r.btV2Root -> "BitTorrent v2"
            ed2k?.lowercase() -> "eD2k"
            else -> null
        }
    }
}
