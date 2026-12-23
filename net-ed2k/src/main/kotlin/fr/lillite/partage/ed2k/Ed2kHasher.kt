package fr.lillite.partage.ed2k

import org.dkf.jed2k.hash.MD4
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.MessageDigest

/** The identity of a file on eD2k: MD4 root, part hashes and the AICH root. */
class FileHashes(
    val size: Long,
    /** eD2k file hash (MD4 of the part hashes, or of the data for a single part). */
    val md4: ByteArray,
    /** Part hashes as sent in OP_HASHSETANSWER; empty when the file has one part only. */
    val parts: List<ByteArray>,
    /** AICH root (SHA-1 tree over 180 KiB blocks), 20 bytes. */
    val aich: ByteArray,
    /** SHA-1 of every 180 KiB block (the AICH leaves), kept apart in [AichStore]. */
    val blocks: List<ByteArray> = emptyList(),
) {
    val md4Hex: String get() = md4.joinToString("") { "%02x".format(it) }
    val aichBase32: String get() = Base32.encode(aich)
}

class HashCancelledException : Exception("hachage interrompu")

/**
 * eMule's file hashing in one pass over the data: MD4 per 9 728 000-byte part, and the
 * AICH tree (SHA-1 of 184 320-byte blocks, combined as eMule's CAICHHashTree does).
 */
object Ed2kHasher {
    const val PART_SIZE = 9_728_000L
    const val EMBLOCK_SIZE = 184_320L
    private val EMPTY_MD4: ByteArray = MD4().digest()

    /**
     * Hashes [size] bytes of [ch] from position 0. [cancelled] is checked between blocks;
     * [progress] receives the bytes done. Reads 184 320 bytes at a time. While [paused] is true
     * (PF-I5, only for the shared files' background hashing), it waits between two blocks.
     */
    fun hash(
        ch: FileChannel,
        size: Long,
        cancelled: () -> Boolean = { false },
        paused: () -> Boolean = { false },
        progress: (Long) -> Unit = {},
    ): FileHashes {
        val partHashes = ArrayList<ByteArray>()
        val blockHashes = ArrayList<ByteArray>() // SHA-1 of every 180 KiB block, in order (blocks never cross parts)
        val sha = MessageDigest.getInstance("SHA-1")
        val buf = takeBuffer()
        try {
            var pos = 0L
            while (pos < size || (size == 0L && partHashes.isEmpty())) {
                val partEnd = minOf(size, pos + PART_SIZE)
                val md4 = MD4()
                while (pos < partEnd) {
                    if (cancelled()) throw HashCancelledException()
                    while (paused() && !cancelled()) Thread.sleep(PAUSE_STEP_MS)
                    val n = minOf(EMBLOCK_SIZE, partEnd - pos).toInt()
                    readBlock(ch, buf, pos, n)
                    md4.update(buf.duplicate())
                    sha.reset()
                    sha.update(buf)
                    blockHashes += sha.digest()
                    pos += n
                    progress(pos)
                }
                partHashes += md4.digest()
                if (size == 0L) break
            }
            // eMule rule: a size that is an exact multiple of the part size gets one more, empty, part.
            if (size > 0 && size % PART_SIZE == 0L) partHashes += EMPTY_MD4.clone()
            val root = if (partHashes.size == 1) partHashes[0] else MD4().apply { partHashes.forEach { update(it) } }.digest()
            val parts = if (partHashes.size == 1) emptyList() else partHashes
            val aich = if (size == 0L) sha1(ByteArray(0)) else aichRoot(size, blockHashes)
            return FileHashes(size, root, parts, aich, blockHashes)
        } finally {
            giveBack(buf)
        }
    }

    /** Reads [n] bytes at [pos] into [buf], ready to be hashed. */
    private fun readBlock(ch: FileChannel, buf: ByteBuffer, pos: Long, n: Int) {
        buf.clear()
        buf.limit(n)
        while (buf.hasRemaining()) {
            val r = ch.read(buf, pos + buf.position())
            if (r < 0) throw java.io.EOFException("fichier plus court que prévu")
        }
        buf.flip()
    }

    /** AICH root from the block hashes, following eMule's tree layout. */
    fun aichRoot(size: Long, blocks: List<ByteArray>): ByteArray {
        // Index of the first block of each part, so a node can find its leaves.
        fun blockIndex(offset: Long): Int {
            val part = offset / PART_SIZE
            val inPart = offset % PART_SIZE
            val blocksPerPart = ((PART_SIZE + EMBLOCK_SIZE - 1) / EMBLOCK_SIZE).toInt() // 53
            return (part * blocksPerPart + inPart / EMBLOCK_SIZE).toInt()
        }
        fun node(offset: Long, dataSize: Long, isLeft: Boolean, baseSize: Long): ByteArray {
            if (dataSize <= baseSize && baseSize == EMBLOCK_SIZE) return blocks[blockIndex(offset)]
            if (dataSize <= baseSize) {
                // one part: its own subtree over blocks
                return node(offset, dataSize, true, EMBLOCK_SIZE)
            }
            val nBlocks = dataSize / baseSize + if (dataSize % baseSize != 0L) 1 else 0
            val left = ((if (isLeft) nBlocks + 1 else nBlocks) / 2) * baseSize
            val right = dataSize - left
            val lh = node(offset, left, true, if (left <= PART_SIZE) EMBLOCK_SIZE else PART_SIZE)
            val rh = node(offset + left, right, false, if (right <= PART_SIZE) EMBLOCK_SIZE else PART_SIZE)
            return sha1(lh + rh)
        }
        return node(0, size, true, if (size <= PART_SIZE) EMBLOCK_SIZE else PART_SIZE)
    }

    private fun sha1(b: ByteArray) = MessageDigest.getInstance("SHA-1").digest(b)

    /**
     * PF-D8: read buffers reused from one file to the next. Hashing 2 000 shared files of 50 KB
     * allocated 355 MB of buffers (one 180 KiB buffer per file); at most [POOL] are kept, so a
     * burst of parallel hashes never leaves more than 360 KiB behind.
     */
    private val pool = java.util.concurrent.ConcurrentLinkedQueue<ByteBuffer>()
    private val pooled = java.util.concurrent.atomic.AtomicInteger()
    private const val POOL = 2

    private fun takeBuffer(): ByteBuffer = pool.poll()?.also { pooled.decrementAndGet() } ?: ByteBuffer.allocate(EMBLOCK_SIZE.toInt())

    private fun giveBack(buf: ByteBuffer) {
        if (pooled.incrementAndGet() <= POOL) {
            buf.clear() // returns Buffer, not ByteBuffer, in Android's API
            pool.offer(buf)
        } else {
            pooled.decrementAndGet()
        }
    }

    /**
     * PF-I5: true while the processor limit asks the shared files' background hashing to wait
     * (phone hot). Checked between two 180 KiB blocks: the file resumes where it stopped, nothing
     * is lost or redone. Hashes someone waits for (chat attachments, fingerprints) never wait.
     */
    @Volatile var sharingPaused: () -> Boolean = { false }

    private const val PAUSE_STEP_MS = 500L

    /** Buffers waiting to be reused, for the tests. */
    internal val pooledBuffers: Int get() = pool.size
}

/** RFC 4648 base32 without padding, as eMule writes AICH hashes in links. */
object Base32 {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    fun encode(b: ByteArray): String {
        val sb = StringBuilder()
        var buffer = 0
        var bits = 0
        for (x in b) {
            buffer = (buffer shl 8) or (x.toInt() and 0xFF)
            bits += 8
            while (bits >= 5) {
                sb.append(ALPHABET[(buffer shr (bits - 5)) and 31])
                bits -= 5
            }
        }
        if (bits > 0) sb.append(ALPHABET[(buffer shl (5 - bits)) and 31])
        return sb.toString()
    }

    fun decode(s: String): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        var buffer = 0
        var bits = 0
        for (c in s.uppercase()) {
            val v = ALPHABET.indexOf(c)
            if (v < 0) return null
            buffer = (buffer shl 5) or v
            bits += 5
            if (bits >= 8) {
                out.write((buffer shr (bits - 8)) and 0xFF)
                bits -= 8
            }
        }
        return out.toByteArray()
    }
}
