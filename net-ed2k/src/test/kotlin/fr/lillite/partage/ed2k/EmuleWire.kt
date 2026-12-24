package fr.lillite.partage.ed2k

import java.io.DataInputStream
import java.net.InetAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.zip.Inflater

/**
 * The client-to-client TCP stream of a fake eMule, for tests: packets read in the background
 * (compressed ones, 0xD4, inflated back to 0xC5), sent and awaited by protocol and opcode.
 */
class EmuleWire(val socket: Socket) : AutoCloseable {
    class Packet(val proto: Int, val op: Int, val body: ByteArray) {
        val key: Int get() = (proto shl 8) or op
        override fun toString() = "%02X:%02X(%d)".format(proto, op, body.size)
    }

    private val queue = LinkedBlockingQueue<Packet>()

    /** Every packet received, in order. */
    val seen = java.util.concurrent.CopyOnWriteArrayList<Packet>()

    @Volatile var closed = false

    init {
        Thread {
            runCatching {
                val input = DataInputStream(socket.getInputStream())
                while (true) {
                    var proto = input.readUnsignedByte()
                    val size = Integer.reverseBytes(input.readInt())
                    val raw = ByteArray(size).also { input.readFully(it) }
                    var body = raw.copyOfRange(1, raw.size)
                    if (proto == 0xD4) {
                        body = inflate(body)
                        proto = 0xC5
                    }
                    val p = Packet(proto, raw[0].toInt() and 0xFF, body)
                    seen += p
                    queue.add(p)
                }
            }
            closed = true
        }.apply { isDaemon = true }.start()
    }

    fun send(proto: Int, op: Int, body: ByteArray) {
        val out = ByteBuffer.allocate(6 + body.size).order(ByteOrder.LITTLE_ENDIAN)
            .put(proto.toByte()).putInt(body.size + 1).put(op.toByte()).put(body).array()
        synchronized(this) {
            socket.getOutputStream().write(out)
            socket.getOutputStream().flush()
        }
    }

    /** The next packet [proto]:[op], others skipped; fails after [timeoutMs]. */
    fun expect(proto: Int, op: Int, timeoutMs: Long = 15_000): Packet =
        next(proto, op, timeoutMs) ?: throw AssertionError("%02X:%02X attendu, reçu : %s%s".format(proto, op, seen, if (closed) " (connexion fermée)" else ""))

    fun next(proto: Int, op: Int, timeoutMs: Long): Packet? {
        val until = System.currentTimeMillis() + timeoutMs
        while (true) {
            val left = until - System.currentTimeMillis()
            if (left <= 0) return null
            val p = queue.poll(left, TimeUnit.MILLISECONDS) ?: return null
            if (p.proto == proto && p.op == op) return p
        }
    }

    override fun close() { runCatching { socket.close() } }

    companion object {
        const val EDONKEY = 0xE3
        const val EMULE = 0xC5

        /** eMule 0.50+ options: AICH v1, unicode, SX1 v4, extended requests v1 (as it reads ours), comments. */
        const val MISC1 = (1 shl 29) or (1 shl 28) or (4 shl 12) or (1 shl 8) or (1 shl 4)

        /** Large files (4), SX2 (10), file identifiers (13). */
        const val MISC2_EXT2 = (1 shl 4) or (1 shl 10) or (1 shl 13)
        const val MISC2_OLD = (1 shl 4) or (1 shl 10)

        private fun inflate(b: ByteArray): ByteArray {
            val i = Inflater().apply { setInput(b) }
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(65536)
            while (!i.finished()) {
                val n = i.inflate(buf)
                if (n == 0 && (i.needsInput() || i.needsDictionary())) break
                out.write(buf, 0, n)
            }
            i.end()
            return out.toByteArray()
        }

        /** OP_HELLO ([answer] false, with the hash size byte) or OP_HELLOANSWER body: user hash, address, port, tags, no server. */
        fun hello(answer: Boolean, userHash: ByteArray, address: String, port: Int, misc2: Int): ByteArray {
            val name = "fake eMule".toByteArray()
            val tags = ByteBuffer.allocate(4 + name.size + 4 * 6).order(ByteOrder.LITTLE_ENDIAN)
                .put(0x82.toByte()).put(0x01).putShort(name.size.toShort()).put(name) // CT_NAME
                .put(0x83.toByte()).put(0x11).putInt(0x3C) // CT_VERSION
                .put(0x83.toByte()).put(0xFB.toByte()).putInt(72 shl 10) // CT_EMULE_VERSION 0.72
                .put(0x83.toByte()).put(0xFA.toByte()).putInt(MISC1)
                .put(0x83.toByte()).put(0xFE.toByte()).putInt(misc2)
                .array()
            val b = ByteBuffer.allocate((if (answer) 0 else 1) + 16 + 6 + 4 + tags.size + 6).order(ByteOrder.LITTLE_ENDIAN)
            if (!answer) b.put(16)
            b.put(userHash).put(InetAddress.getByName(address).address).putShort(port.toShort())
            b.putInt(5).put(tags).putInt(0).putShort(0)
            return b.array()
        }

        /** Numeric tags of a Hello or HelloAnswer body (after the user hash, address and port), by id. */
        fun helloTags(body: ByteArray, answer: Boolean): Map<Int, Long> {
            val b = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN)
            b.position((if (answer) 0 else 1) + 16 + 6)
            val n = b.int
            val out = HashMap<Int, Long>()
            repeat(n) {
                var type = b.get().toInt() and 0xFF
                var id = -1
                if (type and 0x80 != 0) {
                    type = type and 0x7F
                    id = b.get().toInt() and 0xFF
                } else {
                    val len = b.short.toInt() and 0xFFFF
                    val nm = ByteArray(len).also { b.get(it) }
                    if (len == 1) id = nm[0].toInt() and 0xFF
                }
                val v = tagValue(type, b)
                if (id >= 0 && v != null) out[id] = v
            }
            return out
        }

        /** The value of a tag of [type] (numbers only; the others are skipped). */
        private fun tagValue(type: Int, b: ByteBuffer): Long? {
            val skip = when (type) {
                0x01 -> 16
                0x02 -> b.short.toInt() and 0xFFFF
                0x04 -> 4
                0x05 -> 1
                0x07 -> b.int
                in 0x11..0x20 -> type - 0x10
                else -> -1
            }
            if (skip >= 0) {
                b.position(b.position() + skip)
                return null
            }
            return when (type) {
                0x03 -> b.int.toLong() and 0xFFFFFFFFL
                0x08 -> b.short.toLong() and 0xFFFF
                0x09 -> b.get().toLong() and 0xFF
                0x0B -> b.long
                else -> throw AssertionError("type de tag $type inconnu")
            }
        }

        /** eMule's file identifier: desc, MD4, uint64 size if desc bit 1, AICH root if bit 2. */
        fun ident(md4: ByteArray, size: Long, aich: ByteArray? = null, desc: Int = if (aich != null) 0x07 else 0x03): ByteArray {
            val withSize = desc and 0x02 != 0
            val withAich = desc and 0x04 != 0 && aich != null
            val b = ByteBuffer.allocate(17 + (if (withSize) 8 else 0) + (if (withAich) 20 else 0)).order(ByteOrder.LITTLE_ENDIAN)
            b.put(desc.toByte()).put(md4)
            if (withSize) b.putLong(size)
            if (withAich) b.put(aich)
            return b.array()
        }

        fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}
