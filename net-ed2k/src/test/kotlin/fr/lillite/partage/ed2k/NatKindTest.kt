package fr.lillite.partage.ed2k

import fr.lillite.partage.core.net.Stun
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer

/** CX-62: the kind of NAT, from fake STUN servers that each report a chosen public address. */
class NatKindTest {
    private val lo = InetAddress.getByName("127.0.0.1")
    private val closers = mutableListOf<AutoCloseable>()

    @After fun tearDown() { closers.forEach { runCatching { it.close() } } }

    /**
     * A STUN server on 127.0.0.1 that answers a binding request with [mapped] (null: the sender's
     * own address and port), or never answers when [silent].
     */
    private fun server(mapped: InetSocketAddress? = null, silent: Boolean = false): String {
        val s = DatagramSocket(0, lo)
        closers += s
        Thread {
            val buf = ByteArray(512)
            while (!s.isClosed) {
                val p = DatagramPacket(buf, buf.size)
                runCatching { s.receive(p) }.onFailure { return@Thread }
                if (silent || !Stun.isStun(buf, p.length)) continue
                val tx = buf.copyOfRange(8, 20)
                val answer = response(tx, mapped ?: p.socketAddress as InetSocketAddress)
                runCatching { s.send(DatagramPacket(answer, answer.size, p.socketAddress)) }
            }
        }.apply { isDaemon = true }.start()
        return "127.0.0.1:${s.localPort}"
    }

    /** A binding success with XOR-MAPPED-ADDRESS (RFC 5389 §15.2). */
    private fun response(tx: ByteArray, a: InetSocketAddress): ByteArray {
        val magic = 0x2112A442
        val ip = a.address.address.copyOf()
        val m = ByteBuffer.allocate(4).putInt(magic).array()
        for (i in 0..3) ip[i] = (ip[i].toInt() xor m[i].toInt()).toByte()
        return ByteBuffer.allocate(32).putShort(0x0101).putShort(12).putInt(magic).put(tx)
            .putShort(0x0020).putShort(8).put(0).put(1).putShort((a.port xor (magic ushr 16)).toShort()).put(ip).array()
    }

    private val pub = InetAddress.getByName("203.0.113.7")

    @Test fun cx62SamePublicPortFromBothServersIsACone() {
        val a = server(InetSocketAddress(pub, 40_000))
        val b = server(InetSocketAddress(pub, 40_000))
        assertEquals(NatKind.CONE, NatKindProbe.probe(listOf(a, b), emptySet()))
    }

    @Test fun cx62AnotherPortPerServerIsSymmetric() {
        val a = server(InetSocketAddress(pub, 40_000))
        val b = server(InetSocketAddress(pub, 40_001))
        assertEquals(NatKind.SYMMETRIC, NatKindProbe.probe(listOf(a, b), emptySet()))
    }

    @Test fun cx62PhoneAddressSeenMeansNoTranslation() {
        // the servers report the sender as it is: an address of the phone
        val a = server()
        val b = server()
        assertEquals(NatKind.NONE, NatKindProbe.probe(listOf(a, b), setOf(lo)))
    }

    @Test fun cx62SilentServerIsSkippedAndOneAnswerIsUnknown() {
        val quiet = server(silent = true)
        val a = server(InetSocketAddress(pub, 40_000))
        assertEquals(NatKind.UNKNOWN, NatKindProbe.probe(listOf(quiet, a), emptySet(), timeoutMs = 300))
        // a silent server, then two that answer: the next ones are asked
        val b = server(InetSocketAddress(pub, 40_000))
        assertEquals(NatKind.CONE, NatKindProbe.probe(listOf(quiet, a, "pas-de-port", b), emptySet(), timeoutMs = 300))
    }

    @Test fun cx62KindOfTheAnswers() {
        val x = InetSocketAddress(pub, 1)
        assertEquals(NatKind.UNKNOWN, NatKindProbe.kindOf(emptyList(), emptySet()))
        assertEquals(NatKind.UNKNOWN, NatKindProbe.kindOf(listOf(x), emptySet()))
        assertEquals(NatKind.NONE, NatKindProbe.kindOf(listOf(x), setOf(pub)))
    }
}
