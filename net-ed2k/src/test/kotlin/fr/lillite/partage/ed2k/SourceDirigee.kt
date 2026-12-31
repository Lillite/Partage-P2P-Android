package fr.lillite.partage.ed2k

import org.dkf.jed2k.Constants
import org.dkf.jed2k.hash.MD4
import java.io.DataInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.zip.Deflater
import kotlin.random.Random

/** Un fichier inventé et son lien eMule ; [mou] : il se compresse bien. */
internal class FichierInvente(size: Int, mou: Boolean = false) {
    val data: ByteArray = Random(9).nextBytes(size).also { d -> if (mou) for (i in d.indices) d[i] = (d[i].toInt() and 0x0F).toByte() }
    val parts: List<ByteArray> = (0 until size step PART).map { from -> MD4().apply { update(data, from, minOf(PART, size - from)) }.digest() }
        .let { if (size % PART == 0) it + listOf(MD4().digest()) else it }
    val hash: ByteArray = if (parts.size == 1) parts[0] else MD4().apply { parts.forEach { update(it) } }.digest()
    val hex: String = hash.joinToString("") { "%02x".format(it) }

    fun link(from: List<SourceDirigee>): String =
        "ed2k://|file|vitesse.bin|${data.size}|$hex|/" + if (from.isEmpty()) "" else "|sources,${from.joinToString(",") { "${it.host}:${it.port}" }}|/"

    private companion object {
        val PART = Ed2kHasher.PART_SIZE.toInt()
    }
}

/**
 * Une source eMule complète, sur [host], dont le test décide de tout : [onAsk] reçoit chaque demande de
 * blocs, sur un fil à part, et envoie ce qu'il veut. Elle donne une place dès qu'on la lui demande.
 */
internal class SourceDirigee(
    val host: String,
    private val f: FichierInvente,
    private val id: Int,
    private val onAsk: (Lien, List<IntRange>) -> Unit,
) : AutoCloseable {
    private val server = ServerSocket().apply { bind(InetSocketAddress(host, 0)) }
    val port: Int = server.localPort

    /** Chaque plage demandée, dans l'ordre. */
    val asked = ConcurrentLinkedQueue<IntRange>()
    val links = ConcurrentLinkedQueue<Lien>()
    val connections: Int get() = links.size

    /** Une connexion avec nous. */
    inner class Lien(val socket: Socket) {
        @Volatile var closed = false
        private val todo = java.util.concurrent.LinkedBlockingQueue<List<IntRange>>()

        fun accept() = send(0xE3, byteArrayOf(0x55))
        fun endOfTurn(rank: Int) {
            send(0xE3, byteArrayOf(0x57))
            send(0xC5, byteArrayOf(0x60, rank.toByte(), 0) + ByteArray(10))
        }

        /** Les octets [r] du fichier, par paquets de 10 Kio, à [rate] octets par seconde (0 : sans limite). */
        fun plain(r: IntRange, rate: Int = 0) {
            for (at in r step PACKET) {
                val end = minOf(at + PACKET, r.last + 1)
                send(0xE3, head(0x46, at, end) + f.data.copyOfRange(at, end))
                if (rate > 0) Thread.sleep((end - at) * 1000L / rate)
            }
        }

        /** La plage [r] compressée d'un bloc ; seuls ses paquets [which] partent. */
        fun packed(r: IntRange, which: (Int) -> Boolean = { true }) {
            val z = ByteArray(r.last - r.first + 1025)
            val size = Deflater().run {
                setInput(f.data, r.first, r.last - r.first + 1)
                finish()
                deflate(z).also { end() }
            }
            (0 until size step PACKET).filterIndexed { i, _ -> which(i) }.forEach { at ->
                send(0xC5, head(0x40, r.first, size) + z.copyOfRange(at, minOf(at + PACKET, size)))
            }
        }

        private fun head(op: Int, a: Int, b: Int) =
            ByteBuffer.allocate(25).order(ByteOrder.LITTLE_ENDIAN).put(op.toByte()).put(f.hash).putInt(a).putInt(b).array()

        fun send(proto: Int, body: ByteArray) {
            val out = ByteBuffer.allocate(5 + body.size).order(ByteOrder.LITTLE_ENDIAN).put(proto.toByte()).putInt(body.size).put(body).array()
            synchronized(this) { socket.getOutputStream().write(out) }
        }

        internal fun serve() {
            thread { while (true) onAsk(this, todo.take()) }
            val input = DataInputStream(socket.getInputStream().buffered())
            while (true) {
                val proto = input.readUnsignedByte()
                val body = ByteArray(Integer.reverseBytes(input.readInt())).also { input.readFully(it) }
                when ((proto shl 8) or (body[0].toInt() and 0xFF)) {
                    0xE301 -> send(0xE3, byteArrayOf(0x4C) + hello(host, port, id))
                    0xE34C -> accept()
                    0xE358 -> send(0xE3, byteArrayOf(0x59) + f.hash + byteArrayOf(11, 0) + "vitesse.bin".toByteArray())
                    0xE34F -> send(0xE3, byteArrayOf(0x50) + f.hash + byteArrayOf(0, 0))
                    0xE351 -> send(0xE3, byteArrayOf(0x52) + f.hash + byteArrayOf(f.parts.size.toByte(), 0) + f.parts.reduce { a, b -> a + b })
                    0xE354 -> accept()
                    0xE347 -> ranges(body, 4)
                    0xC5A3 -> ranges(body, 8)
                }
            }
        }

        private fun ranges(body: ByteArray, width: Int) {
            val b = ByteBuffer.wrap(body, 17, 6 * width).order(ByteOrder.LITTLE_ENDIAN)
            val v = List(6) { if (width == 4) b.int else b.long.toInt() }
            val r = (0 until 3).filter { v[it + 3] > v[it] }.map { v[it] until v[it + 3] }
            asked += r
            todo += r
        }
    }

    init {
        thread { while (true) take(server.accept()) }
    }

    /**
     * La source se connecte à nous, depuis un port de passage, comme quand notre tour vient. Sans
     * identifiant de serveur, comme un client qui n'a que Kad.
     */
    fun callUs(us: InetSocketAddress) {
        val s = Socket().apply {
            bind(InetSocketAddress(host, 0))
            connect(us, 5_000)
        }
        take(s).send(0xE3, byteArrayOf(0x01, 16) + hello("0.0.0.0", port, id))
    }

    private fun take(s: Socket): Lien = Lien(s).also { l ->
        links += l
        thread {
            try { l.serve() } finally { l.closed = true }
        }
    }

    override fun close() {
        runCatching { server.close() }
        links.forEach { l -> runCatching { l.socket.close() } }
    }

    companion object {
        const val BLOCK = Constants.BLOCK_SIZE_INT
        private const val PACKET = 10_240

        fun userHash(id: Int) = ByteArray(16) { (it * 5 + id).toByte() }

        private fun thread(body: () -> Unit) = Thread { runCatching(body) }.apply { isDaemon = true }.start()

        /** Empreinte, adresse, port, aucune étiquette, aucun serveur. */
        private fun hello(host: String, port: Int, id: Int): ByteArray = ByteBuffer.allocate(16 + 4 + 2 + 4 + 6).order(ByteOrder.LITTLE_ENDIAN)
            .put(userHash(id)).put(InetAddress.getByName(host).address).putShort(port.toShort()).putInt(0).putInt(0).putShort(0).array()
    }
}
