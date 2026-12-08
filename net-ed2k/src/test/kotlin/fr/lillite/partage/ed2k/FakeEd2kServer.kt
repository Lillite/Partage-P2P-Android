package fr.lillite.partage.ed2k

import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A minimal eD2k server on 127.0.0.1 for tests: login (high ID), status, welcome
 * message, an announced server list, and sources from [sources] (by file hash).
 */
class FakeEd2kServer(
    val name: String,
    private val announce: ByteArray? = null,
    private val sources: (String) -> List<Pair<ByteArray, Int>> = { listOf(byteArrayOf(10, 1, 2, 3) to 4662) },
    bind: InetAddress = InetAddress.getLoopbackAddress(),
    /** Announces obfuscation (TCP flag 0x400) and answers OP_GETSOURCES_OBFU with this user hash. */
    private val obfuscatedSourceHash: ByteArray? = null,
) : AutoCloseable {
    private val server = ServerSocket(0, 10, bind)
    val port get() = server.localPort
    val logins = java.util.concurrent.atomic.AtomicInteger()
    val sourceRequests = ConcurrentHashMap.newKeySet<String>()
    /** Opcodes received, in order ("zlib:15" for a compressed OP_OFFERFILES). */
    val packets = CopyOnWriteArrayList<String>()
    /** Number of files in the last OP_OFFERFILES. */
    @Volatile var offered = -1
    private val clients = CopyOnWriteArrayList<Socket>()
    @Volatile private var closed = false

    init {
        Thread({
            while (!closed) {
                val c = runCatching { server.accept() }.getOrNull() ?: break
                clients += c
                Thread({ serve(c) }, "fake-$name").apply { isDaemon = true; start() }
            }
        }, "fake-$name-accept").apply { isDaemon = true; start() }
    }

    private fun send(out: OutputStream, opcode: Int, body: ByteBuffer.() -> Unit) {
        val b = ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN)
        b.put(0xE3.toByte()).putInt(0).put(opcode.toByte()); b.body()
        b.putInt(1, b.position() - 5)
        out.write(b.array(), 0, b.position()); out.flush()
    }

    private fun serve(c: Socket) = runCatching {
        val input = DataInputStream(c.getInputStream())
        val out = c.getOutputStream()
        while (true) {
            val proto = input.readUnsignedByte()
            if (proto != 0xE3 && proto != 0xD4 && proto != 0xC5) return@runCatching
            val len = Integer.reverseBytes(input.readInt())
            if (len !in 1..2_000_000) return@runCatching
            val data = ByteArray(len).also { input.readFully(it) }
            if (proto == 0xD4) packets += "zlib:" + "%02x".format(data[0].toInt() and 0xFF)
            if (proto != 0xE3) continue
            packets += "%02x".format(data[0].toInt() and 0xFF)
            when (data[0].toInt() and 0xFF) {
                0x01 -> { // OP_LOGINREQUEST
                    logins.incrementAndGet()
                    send(out, 0x38) { val m = "Bienvenue sur $name".toByteArray(); putShort(m.size.toShort()).put(m) }
                    send(out, 0x40) { putInt(0x0A0A0A0A).putInt(if (obfuscatedSourceHash != null) 0x400 else 0).putInt(0) } // OP_IDCHANGE, high ID
                    send(out, 0x34) { putInt(1234).putInt(56789) } // OP_SERVERSTATUS
                    announce?.let { a -> send(out, 0x32) { put(1).put(a).putShort(4661) } } // OP_SERVERLIST
                }
                0x15 -> offered = ByteBuffer.wrap(data, 1, 4).order(ByteOrder.LITTLE_ENDIAN).int // OP_OFFERFILES
                0x19 -> { // OP_GETSOURCES
                    val hash = data.copyOfRange(1, 17)
                    sourceRequests += hash.joinToString("") { "%02x".format(it) }
                    send(out, 0x42) { put(hash).put(1).put(byteArrayOf(10, 1, 2, 3)).putShort(4662) }
                }
                0x23 -> { // OP_GETSOURCES_OBFU: hash + size (u32, or 0 + u64)
                    val hash = data.copyOfRange(1, 17)
                    sourceRequests += hash.joinToString("") { "%02x".format(it) }
                    packets += "obfu"
                    val list = sources(hash.joinToString("") { "%02x".format(it) })
                    send(out, 0x44) { // OP_FOUNDSOURCES_OBFU
                        put(hash).put(list.size.toByte())
                        for ((ip, port) in list) {
                            put(ip).putShort(port.toShort())
                            val h = obfuscatedSourceHash
                            if (h != null) put(0x83.toByte()).put(h) else put(0)
                        }
                    }
                }
                else -> Unit
            }
        }
    }

    fun dropClients() { clients.forEach { runCatching { it.close() } }; clients.clear() }

    override fun close() { closed = true; runCatching { server.close() }; dropClients() }
}

