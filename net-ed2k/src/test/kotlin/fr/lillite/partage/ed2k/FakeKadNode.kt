package fr.lillite.partage.ed2k

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/**
 * eMule's Kad UDP obfuscation (EncryptedDatagramSocket.cpp), written again apart from jed2k so the
 * tests check our packets against eMule's layout, not against our own code: RC4 keyed with
 * MD5(key material, 2 random bytes), nothing discarded; marker bit 1 tells the receiver-key form.
 */
object EmuleKadCrypt {
    const val MAGIC = 0x395F2EC1

    class Plain(val packet: ByteArray, val receiverKey: Int, val senderKey: Int, val marker: Int)

    private class Rc4(key: ByteArray) {
        private val s = IntArray(256) { it }
        private var i = 0
        private var j = 0

        init {
            var jj = 0
            for (k in 0 until 256) {
                jj = (jj + s[k] + (key[k % key.size].toInt() and 0xFF)) and 0xFF
                swap(k, jj)
            }
        }

        fun next(): Int {
            i = (i + 1) and 0xFF
            j = (j + s[i]) and 0xFF
            swap(i, j)
            return s[(s[i] + s[j]) and 0xFF]
        }

        private fun swap(a: Int, b: Int) {
            val t = s[a]
            s[a] = s[b]
            s[b] = t
        }

        fun crypt(b: ByteArray, from: Int, to: Int) { for (k in from until to) b[k] = (b[k].toInt() xor next()).toByte() }
    }

    private fun md5(b: ByteArray) = MessageDigest.getInstance("MD5").digest(b)
    private fun le(v: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()
    private fun getLe(b: ByteArray, at: Int) = ByteBuffer.wrap(b, at, 4).order(ByteOrder.LITTLE_ENDIAN).int

    /** eMule's CPrefs::GetUDPVerifyKey for [ipOctets] (address order). */
    fun verifyKey(secret: Int, ipOctets: ByteArray): Int {
        val d = md5(ipOctets + le(secret))
        val x = getLe(d, 0) xor getLe(d, 4) xor getLe(d, 8) xor getLe(d, 12)
        return Integer.remainderUnsigned(x, -2) + 1
    }

    /** Decrypts [raw] keyed with a Kad ID ([idWire]) or, when null, with [verifyKey]; null when it does not fit. */
    fun decrypt(raw: ByteArray, idWire: ByteArray?, verifyKey: Int = 0): Plain? {
        if (raw.size <= 16) return null
        val material = (idWire ?: le(verifyKey)) + byteArrayOf(raw[1], raw[2])
        val rc4 = Rc4(md5(material))
        val b = raw.copyOf()
        rc4.crypt(b, 3, 8)
        if (getLe(b, 3) != MAGIC) return null
        val pad = b[7].toInt() and 0x0F
        rc4.crypt(b, 8, b.size)
        return Plain(b.copyOfRange(16 + pad, b.size), getLe(b, 8 + pad), getLe(b, 12 + pad), raw[0].toInt() and 0xFF)
    }

    /** Encrypts as eMule's EncryptSendClient for Kad: with [idWire] when given, else with [receiverKey] (marker bit 1). */
    fun encrypt(packet: ByteArray, idWire: ByteArray?, receiverKey: Int, senderKey: Int, random: Int = 0x1234, marker: Int = 0x40): ByteArray {
        val r1 = (random and 0xFF).toByte()
        val r2 = (random ushr 8).toByte()
        val material = (idWire ?: le(receiverKey)) + byteArrayOf(r1, r2)
        val out = byteArrayOf((marker and 0xFC or (if (idWire == null) 0x02 else 0)).toByte(), r1, r2) +
            le(MAGIC) + byteArrayOf(0) + le(receiverKey) + le(senderKey) + packet
        Rc4(md5(material)).crypt(out, 3, out.size)
        return out
    }
}

/** A fake eMule Kad node on UDP: its own Kad ID and verify-key secret, packets sent and awaited. */
class FakeKadNode(val address: String, val idWire: ByteArray = ByteArray(16) { (0x60 + it).toByte() }, val secret: Int = 0x5EC12E7) : AutoCloseable {
    val socket = DatagramSocket(InetSocketAddress(address, 0)).apply { soTimeout = 500 }
    val port: Int get() = socket.localPort
    val ipOctets: ByteArray = InetAddress.getByName(address).address

    /** Our verify key for an IP, as this node's eMule would compute it. */
    fun keyFor(ip: InetAddress) = EmuleKadCrypt.verifyKey(secret, ip.address)

    fun send(raw: ByteArray, to: InetSocketAddress) = socket.send(DatagramPacket(raw, raw.size, to))

    /** The next datagram, raw, or null after [timeoutMs]. */
    fun receive(timeoutMs: Long): Pair<ByteArray, InetSocketAddress>? {
        val until = System.currentTimeMillis() + timeoutMs
        val buf = ByteArray(9000)
        while (System.currentTimeMillis() < until) {
            val p = DatagramPacket(buf, buf.size)
            try {
                socket.receive(p)
            } catch (_: java.net.SocketTimeoutException) {
                continue
            }
            return buf.copyOf(p.length) to (p.socketAddress as InetSocketAddress)
        }
        return null
    }

    /**
     * The next Kad packet with [opcode], decrypted as this node would (its Kad ID, else its verify key
     * for the sender, else plain); others are skipped. Null after [timeoutMs].
     */
    fun expect(opcode: Int, timeoutMs: Long = 15_000): EmuleKadCrypt.Plain? {
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) {
            val (raw, from) = receive(until - System.currentTimeMillis()) ?: return null
            val p = open(raw, from.address)
            if (p != null && p.packet.size >= 2 && (p.packet[1].toInt() and 0xFF) == opcode) return p
        }
        return null
    }

    fun open(raw: ByteArray, from: InetAddress): EmuleKadCrypt.Plain? {
        val first = raw[0].toInt() and 0xFF
        if (first == 0xE4 || first == 0xE5 || first == 0xC5) return EmuleKadCrypt.Plain(raw, 0, 0, first)
        return if (first and 0x02 == 0) EmuleKadCrypt.decrypt(raw, idWire) else EmuleKadCrypt.decrypt(raw, null, keyFor(from))
    }

    override fun close() = socket.close()

    companion object {
        /** A Kad hello body (KADEMLIA2_HELLO_REQ / RES): ID, TCP port, version, then TAG_KADMISCOPTIONS when [misc] is set. */
        fun hello(opcode: Int, idWire: ByteArray, tcpPort: Int, version: Int, misc: Int? = null): ByteArray {
            val b = ByteBuffer.allocate(2 + 16 + 2 + 1 + 1 + 5).order(ByteOrder.LITTLE_ENDIAN)
            b.put(0xE4.toByte()).put(opcode.toByte()).put(idWire).putShort(tcpPort.toShort()).put(version.toByte())
            if (misc == null) b.put(0) else b.put(1).put(0x09).putShort(1).put(0xF2.toByte()).put(misc.toByte())
            return b.array().copyOf(b.position())
        }

        /** TAG_KADMISCOPTIONS of a hello packet (E4 op id port version count tags), null when absent. */
        fun miscOptions(packet: ByteArray): Int? {
            val b = ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN)
            b.position(2 + 16 + 2 + 1)
            val n = b.get().toInt() and 0xFF
            repeat(n) {
                val type = b.get().toInt() and 0xFF
                val len = b.short.toInt() and 0xFFFF
                val name = ByteArray(len).also { b.get(it) }
                check(type == 0x09 || type == 0x08 || type == 0x03) { "type de tag $type inattendu" }
                val v = when (type) {
                    0x09 -> b.get().toInt() and 0xFF
                    0x08 -> b.short.toInt() and 0xFFFF
                    else -> b.int
                }
                if (len == 1 && name[0] == 0xF2.toByte()) return v
            }
            return null
        }
    }
}
