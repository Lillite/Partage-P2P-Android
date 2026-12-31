package fr.lillite.partage.ed2k

import org.dkf.jed2k.protocol.SearchEntry
import org.dkf.jed2k.protocol.server.search.SearchRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** A fake server on 127.0.0.1 answers the UDP requests the way eMule servers do. */
class ServerUdpTest {
    private val events = LinkedBlockingQueue<Any>()
    private val listener = object : ServerUdpListener {
        override fun onStatus(serverId: String, status: ServerUdpStatus) { events.add(serverId to status) }
        override fun onDescription(serverId: String, name: String?, description: String?, version: String?) { events.add(listOf(serverId, name, description, version)) }
        override fun onSearchResults(serverId: String, entries: List<SearchEntry>) { events.add(entries) }
        override fun onSources(serverId: String, hash: ByteArray, sources: List<InetSocketAddress>) { events.add(hash to sources) }
    }

    private fun fakeServer(): Pair<DatagramSocket, ServerEntry> {
        // The server's UDP port is its TCP port + 4.
        val sock = DatagramSocket(0, InetAddress.getLoopbackAddress())
        sock.soTimeout = 5_000
        return sock to ServerEntry("Faux", "127.0.0.1", sock.localPort - 4, udpFlags = 0x7BB)
    }

    private fun DatagramSocket.next(): Pair<ByteBuffer, InetSocketAddress> {
        val p = DatagramPacket(ByteArray(4096), 4096)
        receive(p)
        return ByteBuffer.wrap(p.data, 0, p.length).order(ByteOrder.LITTLE_ENDIAN) to (p.socketAddress as InetSocketAddress)
    }

    private fun DatagramSocket.reply(to: InetSocketAddress, opcode: Int, body: ByteBuffer.() -> Unit) {
        val b = ByteBuffer.allocate(2048).order(ByteOrder.LITTLE_ENDIAN)
        b.put(0xE3.toByte()).put(opcode.toByte()); b.body()
        send(DatagramPacket(b.array(), b.position(), to))
    }

    @Test fun statusDescriptionSourcesAndSearch() {
        val (srv, entry) = fakeServer()
        ServerUdp(0, listener).use { udp ->
            udp.ping(entry)
            var (req, from) = srv.next()
            assertEquals(0xE3, req.get().toInt() and 0xFF)
            assertEquals(0x96, req.get().toInt() and 0xFF)
            val challenge = req.int
            srv.reply(from, 0x97) { putInt(challenge).putInt(1000).putInt(2000).putInt(5000).putInt(10).putInt(20).putInt(0x7BB).putInt(300).putShort(4730).putShort(4731).putInt(77) }
            @Suppress("UNCHECKED_CAST")
            val (id, st) = events.poll(5, TimeUnit.SECONDS) as Pair<String, ServerUdpStatus>
            assertEquals(entry.id, id)
            assertEquals(1000L, st.users); assertEquals(300L, st.lowIdUsers); assertEquals(4731, st.tcpObfuscationPort); assertEquals(77L, st.udpKey)

            // A forged answer (wrong challenge) is ignored.
            srv.reply(from, 0x97) { putInt(challenge).putInt(1) }

            udp.describe(entry)
            req = srv.next().first.also { it.position(2) }
            val dc = req.int
            srv.reply(from, 0xA3) {
                putInt(dc).putInt(2)
                Ed2kTags.write(this, Ed2kTag.of(0x01, "Nom"))
                Ed2kTags.write(this, Ed2kTag.of(0x0B, "Description"))
            }
            assertEquals(listOf(entry.id, "Nom", "Description", null), events.poll(5, TimeUnit.SECONDS))

            val hash = ByteArray(16) { (it + 1).toByte() }
            udp.getSources(entry, listOf(hash to 5_000_000_000L))
            req = srv.next().first
            assertEquals(0x94, req.get(1).toInt() and 0xFF)
            assertEquals(2 + 16 + 4 + 8, req.limit())
            srv.reply(from, 0x9B) {
                put(hash).put(2)
                put(byteArrayOf(10, 0, 0, 5)).putShort(4662) // high ID
                put(byteArrayOf(5, 0, 0, 0)).putShort(4662) // low ID: skipped
            }
            @Suppress("UNCHECKED_CAST")
            val (h, sources) = events.poll(5, TimeUnit.SECONDS) as Pair<ByteArray, List<InetSocketAddress>>
            assertTrue(h.contentEquals(hash))
            assertEquals(listOf(InetSocketAddress("10.0.0.5", 4662)), sources)

            udp.search(entry, SearchRequest.makeRequest(0, 0, 0, 0, "", "", "", 0, 0, "ubuntu"))
            req = srv.next().first
            assertEquals(0x90, req.get(1).toInt() and 0xFF) // large files + extended: REQ3
            srv.reply(from, 0x99) {
                put(ByteArray(16) { 7 }).putInt(0x0500000A).putShort(4662).putInt(2)
                Ed2kTags.write(this, Ed2kTag.of(0x01, "ubuntu.iso"))
                Ed2kTags.write(this, Ed2kTag.of(0x02, 123456L))
            }
            @Suppress("UNCHECKED_CAST")
            val res = events.poll(5, TimeUnit.SECONDS) as List<SearchEntry>
            assertEquals("ubuntu.iso", res.single().fileName)
            assertEquals(123456L, res.single().fileSize)
        }
        srv.close()
    }

    @Test fun strangersAreIgnored() {
        ServerUdp(0, listener).use { udp ->
            DatagramSocket().use { s ->
                val b = byteArrayOf(0xE3.toByte(), 0x9B.toByte()) + ByteArray(17)
                s.send(DatagramPacket(b, b.size, InetAddress.getLoopbackAddress(), udp.localPort))
            }
            assertEquals(null, events.poll(500, TimeUnit.MILLISECONDS))
        }
    }

    /** TM-1: the obfuscated status request, whose answer always holds the server's key; and its low IDs. */
    @Test fun obfuscatedPingGivesTheKeyAndLowIdSourcesAreKept() {
        // the TCP port + 12 this time
        val srv = DatagramSocket(0, InetAddress.getLoopbackAddress()).apply { soTimeout = 5_000 }
        val entry = ServerEntry("Faux", "127.0.0.1", srv.localPort - 12, udpFlags = 0x7BB)
        val low = LinkedBlockingQueue<List<Int>>()
        val l = object : ServerUdpListener by listener {
            override fun onLowIdSources(serverId: String, hash: ByteArray, lowIds: List<Int>) { low += lowIds }
        }
        ServerUdp(0, l).use { udp ->
            udp.cryptPing(entry)
            val (req, from) = srv.next()
            assertTrue(req.limit() in 4..19)
            val challenge = req.int
            val b = ByteBuffer.allocate(46).order(ByteOrder.LITTLE_ENDIAN)
            b.put(0xE3.toByte()).put(0x97.toByte()).putInt(challenge).putInt(1).putInt(2).putInt(3).putInt(4).putInt(5)
                .putInt(0x1007BB).putInt(6).putShort(4730).putShort(4731).putInt(0x12345678)
            val d = org.dkf.jed2k.crypt.UdpObfuscation.encryptFromServer(b.array(), challenge, java.util.Random(2))
            srv.send(DatagramPacket(d, d.size, from))
            @Suppress("UNCHECKED_CAST")
            val (id, st) = events.poll(5, TimeUnit.SECONDS) as Pair<String, ServerUdpStatus>
            assertEquals(entry.id, id)
            assertEquals(0x12345678L, st.udpKey); assertEquals(4730, st.udpObfuscationPort)
            assertEquals(InetSocketAddress("127.0.0.1", entry.port), udp.addressOf(entry.id))
            // a source with a low ID, given by the same server
            srv.reply(from, 0x9B) { put(ByteArray(16) { 7 }).put(1).putInt(77).putShort(4662) }
            assertEquals(listOf(77), low.poll(5, TimeUnit.SECONDS))
        }
        srv.close()
    }
}
