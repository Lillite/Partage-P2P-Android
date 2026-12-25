package fr.lillite.partage.bittorrent.vuze.chat

import fr.lillite.partage.bittorrent.i2p.Bencode
import fr.lillite.partage.bittorrent.i2p.I2pAddr
import fr.lillite.partage.bittorrent.i2p.I2pDht
import fr.lillite.partage.bittorrent.vuze.VuzeContact
import fr.lillite.partage.bittorrent.vuze.i2p.VuzeAz
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** LF-18: small readers and writers of azmsgsync's bencoded maps. */
internal object MsgSyncWire {
    /**
     * A contact as azmsgsync carries it: over UDP (DHTTransportUDPImpl.exportContactToMap) v, p and a (4 or
     * 16 bytes); LF-19, over I2P (DHTTransportI2PRealImpl.exportContactToMap) n (NID), p, h (destination
     * hash), v, and d (the whole destination) when known.
     */
    fun contactToMap(c: VuzeContact): Map<String, Any> {
        val ref = c.i2p ?: return mapOf("v" to c.version.toLong(), "p" to c.address.port.toLong(), "a" to c.address.address.address)
        val m = mutableMapOf<String, Any>("n" to ref.nidBytes, "p" to c.address.port.toLong(), "h" to ref.hashBytes, "v" to c.version.toLong())
        ref.dest?.let { d -> runCatching { I2pAddr.decode64(d) }.getOrNull()?.let { m["d"] = it } }
        return m
    }

    /** A contact from the network, or null: an address of 4 or 16 bytes and a real port only (never a host name), or an I2P node. */
    fun contactOf(m: Any?): VuzeContact? {
        val map = m as? Map<*, *> ?: return null
        if (map["n"] != null || map["h"] != null) return i2pContactOf(map)
        val port = (map["p"] as? Long)?.takeIf { it in 1..65_535 }?.toInt()
        val a = (map["a"] as? ByteArray)?.takeIf { it.size == 4 || it.size == 16 }
        val v = (map["v"] as? Long)?.takeIf { it in 0..255 }?.toInt()
        return if (port != null && a != null && v != null) VuzeContact(InetSocketAddress(InetAddress.getByAddress(a), port), v) else null
    }

    /**
     * LF-19: an I2P node: a secure NID matching its destination hash and port; its destination, when given,
     * kept only if its hash is that one.
     */
    @Suppress("ReturnCount") // each missing or out-of-range field ends the reading
    private fun i2pContactOf(map: Map<*, *>): VuzeContact? {
        val nid = (map["n"] as? ByteArray)?.takeIf { it.size == 20 } ?: return null
        val hash = (map["h"] as? ByteArray)?.takeIf { it.size == 32 } ?: return null
        val port = (map["p"] as? Long)?.takeIf { it in 1..65_534 }?.toInt() ?: return null
        val v = (map["v"] as? Long)?.takeIf { it in 0..255 }?.toInt() ?: return null
        if (!I2pDht.Node.valid(nid, hash, port)) return null
        val dest = (map["d"] as? ByteArray)?.takeIf { it.size in MIN_DEST..MAX_DEST && I2pAddr.sha256(it).contentEquals(hash) }?.let(I2pAddr::encode64)
        return VuzeAz.contactOf(nid, hash, port, v, dest)
    }

    /**
     * « ip:port » as Java's InetAddress.getHostAddress writes it on BiglyBT's side (IPv6: eight groups in
     * lowercase hex, nothing shortened): part of the bloom keys, so Android's shorter IPv6 form is never used.
     */
    fun address(c: VuzeContact): String {
        // an I2P node: « <b32>.b32.i2p:port », as MsgSyncHandler.getString writes an unresolved address
        if (c.address.isUnresolved) return "${c.address.hostString}:${c.address.port}"
        val ip = c.address.address
        val host = when (ip) {
            is Inet4Address -> ip.address.joinToString(".") { (it.toInt() and 0xff).toString() }
            is Inet6Address -> (0 until 8).joinToString(":") { i -> Integer.toHexString(((ip.address[2 * i].toInt() and 0xff) shl 8) or (ip.address[2 * i + 1].toInt() and 0xff)) }
            else -> ip.hostAddress
        }
        return "$host:${c.address.port}"
    }

    fun gzip(b: ByteArray): ByteArray = ByteArrayOutputStream(b.size).also { o -> GZIPOutputStream(o).use { it.write(b) } }.toByteArray()

    /** Inflates at most [max] bytes: a small packet never becomes megabytes in memory. */
    fun gunzip(b: ByteArray, max: Int): ByteArray? = runCatching {
        GZIPInputStream(ByteArrayInputStream(b)).use { z ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            while (true) {
                val n = z.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > max) return null
            }
            out.toByteArray()
        }
    }.getOrNull()

    fun decodeMap(b: ByteArray): Map<*, *>? = runCatching { Bencode.decode(b, MAX_DEPTH) as? Map<*, *> }.getOrNull()

    fun long(m: Map<*, *>, k: String): Long? = m[k] as? Long

    fun bytes(m: Map<*, *>, k: String): ByteArray? = m[k] as? ByteArray

    private const val MAX_DEPTH = 8

    /** An I2P destination: 387 bytes and its certificate, never more than a few hundred more. */
    private const val MIN_DEST = 387
    private const val MAX_DEST = 1024
}
