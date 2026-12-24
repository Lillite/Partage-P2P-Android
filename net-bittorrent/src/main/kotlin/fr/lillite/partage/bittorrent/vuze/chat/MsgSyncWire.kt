package fr.lillite.partage.bittorrent.vuze.chat

import fr.lillite.partage.bittorrent.i2p.Bencode
import fr.lillite.partage.bittorrent.vuze.VuzeContact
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
    /** A contact as azmsgsync carries it (DHTTransportUDPImpl.exportContactToMap): v, p and a (4 or 16 bytes). */
    fun contactToMap(c: VuzeContact): Map<String, Any> = mapOf("v" to c.version.toLong(), "p" to c.address.port.toLong(), "a" to c.address.address.address)

    /** A contact from the network, or null: an address of 4 or 16 bytes and a real port only (never a host name). */
    fun contactOf(m: Any?): VuzeContact? {
        val map = m as? Map<*, *> ?: return null
        val port = (map["p"] as? Long)?.takeIf { it in 1..65_535 }?.toInt()
        val a = (map["a"] as? ByteArray)?.takeIf { it.size == 4 || it.size == 16 }
        val v = (map["v"] as? Long)?.takeIf { it in 0..255 }?.toInt()
        return if (port != null && a != null && v != null) VuzeContact(InetSocketAddress(InetAddress.getByAddress(a), port), v) else null
    }

    /**
     * « ip:port » as Java's InetAddress.getHostAddress writes it on BiglyBT's side (IPv6: eight groups in
     * lowercase hex, nothing shortened): part of the bloom keys, so Android's shorter IPv6 form is never used.
     */
    fun address(c: VuzeContact): String {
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
}
