package fr.lillite.partage.core.net

import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer

/** STUN (RFC 5389) binding request: our public address as a server sees it. */
object Stun {
    private const val MAGIC = 0x2112A442

    /** Bytes before the attributes. */
    const val HEADER = 20

    fun request(txId: ByteArray): ByteArray =
        ByteBuffer.allocate(20).putShort(0x0001).putShort(0).putInt(MAGIC).put(txId).array()

    fun isStun(p: ByteArray, len: Int): Boolean =
        len >= 20 && (p[0].toInt() and 0xC0) == 0 && ByteBuffer.wrap(p, 4, 4).int == MAGIC

    /** XOR-MAPPED-ADDRESS (or MAPPED-ADDRESS) of a binding success for [txId]; null otherwise. */
    @Suppress("ReturnCount", "ComplexCondition") // each field checked in the order of the message
    fun parse(p: ByteArray, len: Int, txId: ByteArray): InetSocketAddress? {
        if (!isStun(p, len)) return null
        val b = ByteBuffer.wrap(p, 0, len)
        if (b.getShort(0).toInt() and 0xFFFF != 0x0101) return null
        if (!p.copyOfRange(8, 20).contentEquals(txId)) return null
        var pos = 20
        var plain: InetSocketAddress? = null
        while (pos + 4 <= len) {
            val type = b.getShort(pos).toInt() and 0xFFFF
            val l = b.getShort(pos + 2).toInt() and 0xFFFF
            val v = pos + 4
            if (v + l > len) break
            if ((type == 0x0020 || type == 0x0001) && l >= 8 && p[v + 1].toInt() == 1) {
                var port = b.getShort(v + 2).toInt() and 0xFFFF
                val ip = p.copyOfRange(v + 4, v + 8)
                if (type == 0x0020) {
                    port = port xor (MAGIC ushr 16)
                    val m = ByteBuffer.allocate(4).putInt(MAGIC).array()
                    for (i in 0..3) ip[i] = (ip[i].toInt() xor m[i].toInt()).toByte()
                    return InetSocketAddress(InetAddress.getByAddress(ip), port)
                }
                plain = InetSocketAddress(InetAddress.getByAddress(ip), port)
            }
            pos = v + ((l + 3) and 3.inv())
        }
        return plain
    }
}
