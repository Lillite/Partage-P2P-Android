package fr.lillite.partage.bittorrent.vuze

import fr.lillite.partage.core.i18n.Texts
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.security.MessageDigest

/** Ids and keys of the Vuze DHT (DHTUDPUtils.getNodeID, DHTControlImpl.encodeKey, DHTPluginStorageManager). */
object VuzeIds {
    const val SIZE = 20

    private fun sha1(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-1").digest(b)

    /**
     * A node's id is the SHA-1 of a text made from its address, so that one machine cannot take any
     * id it wants. IPv4 (version 50+): the last bits of the address and port are folded so that a
     * /24 holds at most 2 500 ids and a machine at most 5 (restriction against Sybil attacks).
     */
    fun nodeId(address: InetSocketAddress, version: Int = VuzeWire.VERSION): ByteArray {
        val ip = address.address ?: error(Texts.get("bt.vuzeIds.adresseNonResolue", address))
        val text = if (ip is Inet4Address && version >= RESTRICT_ID3) {
            val o = ip.address.map { it.toLong() and 0xff }
            var r = address.port.toLong() % 5
            r = ((o[3] shl 8) or r) % 50
            r = ((o[2] shl 16) or r) % 2_500
            r = (o[1] shl 24) or r
            r = (o[0] shl 32) or r
            r.toString()
        } else {
            // IPv6 (and the versions between 33 and 49): address and port modulo 8
            javaText(ip.address) + ":" + address.port % 8
        }
        return sha1(text.toByteArray(Charsets.ISO_8859_1))
    }

    /**
     * The address as Java SE writes it (Inet6Address.getHostAddress: eight groups, no « :: », no
     * leading zeros), which BiglyBT hashes. Android writes « 2001:db8::1 »: never used for an id.
     */
    internal fun javaText(ip: ByteArray): String = if (ip.size == 4) {
        ip.joinToString(".") { (it.toInt() and 0xff).toString() }
    } else {
        (0 until 8).joinToString(":") { g -> Integer.toHexString(((ip[2 * g].toInt() and 0xff) shl 8) or (ip[2 * g + 1].toInt() and 0xff)) }
    }

    /** The DHT key of a user key (an infohash): its SHA-1. */
    fun key(userKey: ByteArray): ByteArray = sha1(userKey)

    /** Key [i] (0..9) a diversified key spreads to: SHA-1(key + i). */
    fun diversified(key: ByteArray, i: Int): ByteArray = sha1(key + i.toByte())

    /** XOR distance order: negative when [a] is closer to [target] than [b]. */
    fun closer(target: ByteArray, a: ByteArray, b: ByteArray): Int {
        for (i in 0 until SIZE) {
            val da = (a[i].toInt() xor target[i].toInt()) and 0xff
            val db = (b[i].toInt() xor target[i].toInt()) and 0xff
            if (da != db) return da - db
        }
        return 0
    }

    /** Number of leading bits [a] and [b] share (0..160). */
    fun sharedBits(a: ByteArray, b: ByteArray): Int {
        for (i in 0 until SIZE) {
            val x = (a[i].toInt() xor b[i].toInt()) and 0xff
            if (x != 0) return i * 8 + Integer.numberOfLeadingZeros(x) - 24
        }
        return SIZE * 8
    }

    fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }

    private const val RESTRICT_ID3 = 50
}
