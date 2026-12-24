package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.security.MessageDigest

/**
 * eMule's AICH hash tree (CAICHHashTree in aMule's SHAHashSet.cpp): SHA-1 over 184 320-byte
 * blocks, nodes split by whole parts above the part level and by blocks below it. Nodes
 * are named by an "identifier": 1 for the root, then (parent << 1) | isLeftBranch.
 *
 * Recovery data for one part (OP_AICHANSWER) holds the sibling of every node on the path
 * from the root to the part, then every block hash of the part, each with its identifier:
 *   <count16 u16>(<ident u16><hash 20>)*  <count32 u16>(<ident u32><hash 20>)*
 * (large files use the 32-bit list, the others the 16-bit one).
 */
object Aich {
    const val HASH = 20
    private const val PART = Ed2kHasher.PART_SIZE
    private const val BLOCK = Ed2kHasher.EMBLOCK_SIZE
    private const val BLOCKS_PER_PART = ((PART + BLOCK - 1) / BLOCK).toInt() // 53

    /** Number of 180 KiB blocks in [size] bytes (blocks never cross a part boundary). */
    fun blockCount(size: Long): Int {
        if (size <= 0) return 0
        val full = (size / PART).toInt()
        val rest = size % PART
        return full * BLOCKS_PER_PART + ((rest + BLOCK - 1) / BLOCK).toInt()
    }

    fun partCount(size: Long): Int = ((size + PART - 1) / PART).toInt()

    /** Index of the block holding [offset] (offset must start a block). */
    fun blockIndex(offset: Long): Int = ((offset / PART) * BLOCKS_PER_PART + (offset % PART) / BLOCK).toInt()

    private class Node(val offset: Long, val size: Long, val isLeft: Boolean, val base: Long, val ident: Long) {
        val isLeaf get() = size <= base && base == BLOCK

        /** The node of a whole part of a file of [total] bytes (eMule's FindHash(part * PART, part size)). */
        fun isPartOf(total: Long): Boolean = offset % PART == 0L && size == minOf(PART, total - offset)

        companion object {
            /** The root of the tree of a file of [size] bytes. */
            fun of(size: Long) = Node(0, size, true, if (size <= PART) BLOCK else PART, 1)
        }
        fun children(): Pair<Node, Node> {
            if (size <= base) {
                // A part-sized node over blocks: same node, block granularity (see Ed2kHasher.aichRoot).
                return Node(offset, size, isLeft, BLOCK, ident).children()
            }
            val n = size / base + if (size % base != 0L) 1 else 0
            val left = ((if (isLeft) n + 1 else n) / 2) * base
            val right = size - left
            return Node(offset, left, true, if (left <= PART) BLOCK else PART, (ident shl 1) or 1) to
                Node(offset + left, right, false, if (right <= PART) BLOCK else PART, ident shl 1)
        }
    }


    private fun sha1(a: ByteArray, b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-1").run { update(a); update(b); digest() }

    private fun hashOf(n: Node, blocks: List<ByteArray>): ByteArray =
        if (n.isLeaf) blocks[blockIndex(n.offset)] else n.children().let { (l, r) -> sha1(hashOf(l, blocks), hashOf(r, blocks)) }

    /** Root hash from all block hashes (same as [Ed2kHasher.aichRoot]). */
    fun root(size: Long, blocks: List<ByteArray>): ByteArray = hashOf(Node.of(size), blocks)

    /**
     * The AICH hash of each part's subtree, as OP_HASHSETANSWER2 carries them: ceil(size / PART)
     * of them for a file of more than one part, none otherwise.
     */
    fun partHashes(size: Long, blocks: List<ByteArray>): List<ByteArray> {
        if (size <= PART || blocks.size != blockCount(size)) return emptyList()
        val out = ArrayList<ByteArray>(partCount(size))
        fun walk(n: Node) {
            if (n.isPartOf(size)) { out += hashOf(n, blocks); return }
            val (l, r) = n.children(); walk(l); walk(r)
        }
        walk(Node.of(size))
        return out
    }

    /** The root of the tree whose leaves are the part hashes [parts] (to check an OP_HASHSETANSWER2); null for a wrong count. */
    fun rootFromParts(size: Long, parts: List<ByteArray>): ByteArray? {
        if (size <= 0 || parts.size != partCount(size)) return null
        fun h(n: Node): ByteArray =
            if (n.isPartOf(size)) parts[(n.offset / PART).toInt()] else n.children().let { (l, r) -> sha1(h(l), h(r)) }
        return h(Node.of(size))
    }

    /** Recovery data for [part] (without the file hash, part number and master hash that precede it). */
    fun recoveryData(size: Long, blocks: List<ByteArray>, part: Int): ByteArray? {
        if (size <= BLOCK || part < 0 || part >= partCount(size) || blocks.size != blockCount(size)) return null
        val start = part * PART
        val partSize = minOf(PART, size - start)
        if (partSize <= BLOCK) return null // eMule does not serve a part of one block either
        val out = ArrayList<Pair<Long, ByteArray>>()
        var n = Node.of(size)
        // Down to the part: write each sibling.
        while (!(n.offset == start && n.size == partSize)) {
            if (n.size <= n.base) return null // sanity: the part is always a node
            val (l, r) = n.children()
            n = if (start < l.offset + l.size) { out += r.ident to hashOf(r, blocks); l } else { out += l.ident to hashOf(l, blocks); r }
        }
        // Then every block of the part, left to right.
        fun leaves(x: Node) {
            if (x.isLeaf) { out += x.ident to blocks[blockIndex(x.offset)]; return }
            val (l, r) = x.children(); leaves(l); leaves(r)
        }
        leaves(n)
        val large = size > 0xFFFFFFFFL
        val b = ByteBuffer.allocate(4 + out.size * (HASH + if (large) 4 else 2)).order(ByteOrder.LITTLE_ENDIAN)
        if (large) {
            b.putShort(0).putShort(out.size.toShort())
            out.forEach { (id, h) -> b.putInt(id.toInt()).put(h) }
        } else {
            b.putShort(out.size.toShort())
            out.forEach { (id, h) -> b.putShort(id.toShort()).put(h) }
            b.putShort(0)
        }
        return b.array()
    }

    /**
     * Checks recovery data for [part] against the trusted [master] hash. Returns the block
     * hashes of the part, left to right, or null when the data is wrong or incomplete.
     */
    fun verifyRecovery(size: Long, master: ByteArray, part: Int, data: ByteBuffer): List<ByteArray>? = runCatching {
        if (size <= BLOCK || part < 0 || part >= partCount(size)) return null
        val d = data.order(ByteOrder.LITTLE_ENDIAN)
        val hashes = HashMap<Long, ByteArray>()
        val n16 = d.short.toInt() and 0xFFFF
        repeat(n16) { val id = (d.short.toInt() and 0xFFFF).toLong(); hashes[id] = ByteArray(HASH).also { d.get(it) } }
        if (n16 == 0 && d.remaining() >= 2) {
            val n32 = d.short.toInt() and 0xFFFF
            repeat(n32) { val id = d.int.toLong() and 0xFFFFFFFFL; hashes[id] = ByteArray(HASH).also { d.get(it) } }
        }
        if (hashes.isEmpty() || 1L in hashes) return null // never accept the root from the peer
        val start = part * PART
        val partSize = minOf(PART, size - start)
        val leaves = ArrayList<ByteArray>()
        fun partHash(x: Node): ByteArray? {
            if (x.isLeaf) return hashes[x.ident]?.also { leaves += it }
            val (l, r) = x.children()
            val lh = partHash(l) ?: return null
            val rh = partHash(r) ?: return null
            return sha1(lh, rh)
        }
        fun walk(x: Node): ByteArray? {
            if (x.offset == start && x.size == partSize) return partHash(x)
            if (x.size <= x.base) return null
            val (l, r) = x.children()
            return if (start < l.offset + l.size) sha1(walk(l) ?: return null, hashes[r.ident] ?: return null)
            else sha1(hashes[l.ident] ?: return null, walk(r) ?: return null)
        }
        val computed = walk(Node.of(size)) ?: return null
        if (!computed.contentEquals(master)) return null
        leaves.takeIf { it.size == ((partSize + BLOCK - 1) / BLOCK).toInt() }
    }.getOrNull()

    /** SHA-1 of every 180 KiB block of [part], read from [ch]. */
    fun hashPart(ch: FileChannel, size: Long, part: Int): List<ByteArray> {
        val start = part * PART
        val end = minOf(size, start + PART)
        val buf = ByteBuffer.allocate(BLOCK.toInt())
        val sha = MessageDigest.getInstance("SHA-1")
        val res = ArrayList<ByteArray>()
        var pos = start
        while (pos < end) {
            val n = minOf(BLOCK, end - pos).toInt()
            buf.clear(); buf.limit(n)
            while (buf.hasRemaining()) if (ch.read(buf, pos + buf.position()) < 0) break
            buf.flip()
            sha.reset(); sha.update(buf)
            res += sha.digest()
            pos += n
        }
        return res
    }
}

/**
 * Block hashes of shared files (eMule keeps them in known2_64.met): one file per eD2k
 * hash, the 20-byte hashes back to back. Needed to answer AICH requests.
 */
class AichStore(private val dir: File) {
    private fun file(md4Hex: String) = File(dir, "$md4Hex.aich")

    fun has(md4Hex: String): Boolean = file(md4Hex).isFile

    fun save(md4Hex: String, blocks: List<ByteArray>) {
        runCatching {
            dir.mkdirs()
            val tmp = File(dir, "$md4Hex.tmp")
            tmp.outputStream().buffered().use { o -> blocks.forEach { o.write(it) } }
            if (!tmp.renameTo(file(md4Hex))) { file(md4Hex).delete(); tmp.renameTo(file(md4Hex)) }
        }.onFailure { Journal.w("eMule", "Hachages AICH non enregistrés : ${it.message}") }
    }

    fun load(md4Hex: String, size: Long): List<ByteArray>? = runCatching {
        val b = file(md4Hex).readBytes()
        if (b.size != Aich.blockCount(size) * Aich.HASH) return null
        (0 until b.size / Aich.HASH).map { b.copyOfRange(it * Aich.HASH, (it + 1) * Aich.HASH) }
    }.getOrNull()

    /** Drops the files of hashes no longer shared. */
    fun retain(md4Hexes: Set<String>) {
        dir.listFiles()?.forEach { f -> if (f.name.removeSuffix(".aich") !in md4Hexes) f.delete() }
    }
}
