package fr.lillite.partage.bittorrent.i2p

import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.bittorrent.ProxyType
import fr.lillite.partage.bittorrent.TestPorts
import fr.lillite.partage.bittorrent.TorrentEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.security.SecureRandom
import java.util.Collections
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The whole I2P DHT chain inside the app, against a simulated SAM 3.3 bridge (the real router
 * needs the I2P network): libtorrent's MASTER session and datagram subsessions (patch 0004), the
 * "i2p_dht" extension with an incoming I2P peer, the DHT queries through the SAM UDP port, and
 * the peers found handed back to libtorrent, which looks them up and connects to them.
 */
class I2pDhtSamTest {
    private val rnd = SecureRandom()

    /** A destination libtorrent accepts: 384 bytes of keys, then a 4-byte key certificate. */
    private fun fakeDest(): String = I2pAddr.encode64(ByteArray(384).also(rnd::nextBytes) + byteArrayOf(5, 0, 4, 0, 7, 0, 4))

    /** Remote I2P nodes, reached through the simulated bridge. */
    private inner class Remote(val dest: String, val dht: I2pDht)

    private inner class FakeSam(val ourDest: String, val sam33: Boolean = true) : AutoCloseable {
        val tcp = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val port = tcp.localPort
        val udp = DatagramSocket(InetSocketAddress(InetAddress.getLoopbackAddress(), port - 1))
        val commands: MutableList<String> = Collections.synchronizedList(ArrayList())
        val remotes = HashMap<String, Remote>() // by hash hex
        val accepts = LinkedBlockingQueue<Socket>()
        @Volatile var queryForward = 0
        @Volatile var replyForward = 0
        @Volatile var ourQueryPort = 0
        @Volatile var trackerForward = 0
        @Volatile var ourTrackerPort = 0
        val trackerSubsessions: MutableList<String> = Collections.synchronizedList(ArrayList())
        /** A UDP tracker at this name answers with these peers (destination hashes). */
        val trackerName = "tracker.example.i2p"
        @Volatile var trackerPeers: List<ByteArray> = emptyList()
        val trackerAnnounces: MutableList<ByteArray> = Collections.synchronizedList(ArrayList())
        val sock = DatagramSocket()

        fun byName(name: String): Remote? =
            if (name.endsWith(".b32.i2p")) remotes.values.firstOrNull { I2pAddr.b32(it.dht.myHash) == name }
            else I2pAddr.hashOf(name)?.let { remotes[it.hex()] }

        /** A remote node answers us the way i2pd forwards: signed with the destination line, raw bare. */
        fun linkFor(r: () -> Remote) = object : DatagramLink {
            override fun sendRepliable(dest: String, toPort: Int, payload: ByteArray) {
                byName(dest)?.let { t -> if (toPort == t.dht.queryPort) t.dht.onRepliable(r().dest, r().dht.queryPort, payload); return }
                assertEquals(ourQueryPort, toPort)
                val b = (r().dest + "\n").toByteArray() + payload
                sock.send(DatagramPacket(b, b.size, InetAddress.getLoopbackAddress(), queryForward))
            }
            override fun sendRaw(dest: String, toPort: Int, payload: ByteArray) {
                byName(dest)?.let { t -> if (toPort == t.dht.queryPort + 1) t.dht.onRaw(payload); return }
                assertEquals(ourQueryPort + 1, toPort)
                sock.send(DatagramPacket(payload, payload.size, InetAddress.getLoopbackAddress(), replyForward))
            }
        }

        fun addRemote(): Remote {
            val d = fakeDest()
            lateinit var me: Remote
            me = Remote(d, I2pDht(linkFor { me }, d, 20_000 + rnd.nextInt(30_000)))
            remotes[me.dht.myHash.hex()] = me
            return me
        }

        init {
            thread(isDaemon = true) {
                while (!tcp.isClosed) {
                    val s = runCatching { tcp.accept() }.getOrNull() ?: break
                    thread(isDaemon = true) { runCatching { serve(s) } }
                }
            }
            thread(isDaemon = true) {
                val buf = ByteArray(65_536)
                while (!udp.isClosed) {
                    val p = DatagramPacket(buf, buf.size)
                    runCatching { udp.receive(p) }.getOrNull() ?: break
                    val b = buf.copyOf(p.length)
                    val nl = b.indexOf('\n'.code.toByte())
                    val head = String(b, 0, nl).split(' ')
                    commands += "UDP " + head.joinToString(" ")
                    // "3.3 <id><q|r> <dest> FROM_PORT=n TO_PORT=n"
                    val sub = head[1].last()
                    val target = (if (head[2] == trackerName) remotes.values.firstOrNull() else byName(head[2])) ?: continue
                    val to = head.first { it.startsWith("TO_PORT=") }.substringAfter('=').toInt()
                    val from = head.first { it.startsWith("FROM_PORT=") }.substringAfter('=').toInt()
                    val payload = b.copyOfRange(nl + 1, b.size)
                    if (head[2] == trackerName) { tracker(sub, from, to, payload); continue }
                    if (sub == 'q' && to == target.dht.queryPort) target.dht.onRepliable(ourDest, from, payload)
                    if (sub == 'r' && to == target.dht.queryPort + 1) target.dht.onRaw(payload)
                }
            }
        }

        private fun line(i: InputStream): String {
            val sb = StringBuilder()
            while (true) { val c = i.read(); if (c < 0 || c == '\n'.code) break; sb.append(c.toChar()) }
            return sb.toString()
        }

        private fun serve(s: Socket) {
            val i = s.getInputStream(); val o = s.getOutputStream()
            fun say(x: String) { o.write((x + "\n").toByteArray()); o.flush() }
            while (true) {
                val l = line(i)
                if (l.isEmpty()) return
                commands += l
                when {
                    l.startsWith("HELLO") -> say(if ("MAX=3.3" in l && sam33) "HELLO REPLY RESULT=OK VERSION=3.3" else "HELLO REPLY RESULT=OK VERSION=3.1")
                    l.startsWith("SESSION CREATE") -> say("SESSION STATUS RESULT=OK DESTINATION=privkey")
                    l.startsWith("SESSION ADD") -> {
                        val kv = l.split(' ').mapNotNull { it.split('=', limit = 2).takeIf { p -> p.size == 2 }?.let { p -> p[0] to p[1] } }.toMap()
                        val sid = kv["ID"].orEmpty()
                        if (kv["STYLE"] == "DATAGRAM") { queryForward = kv["PORT"]!!.toInt(); ourQueryPort = kv["LISTEN_PORT"]!!.toInt() }
                        if (kv["STYLE"] == "RAW" && sid.endsWith("r")) replyForward = kv["PORT"]!!.toInt()
                        // the stream subsession's ID is random hex: tell them apart by style
                        if (kv["STYLE"] == "DATAGRAM2" || kv["STYLE"] == "DATAGRAM3" || (kv["STYLE"] == "RAW" && sid.endsWith("t"))) {
                            trackerSubsessions += "${kv["STYLE"]} $sid"
                            trackerForward = kv["PORT"]!!.toInt(); ourTrackerPort = kv["LISTEN_PORT"]!!.toInt()
                        }
                        say("SESSION STATUS RESULT=OK")
                    }
                    l.startsWith("NAMING LOOKUP") -> {
                        val name = l.substringAfter("NAME=").substringBefore(' ')
                        val v = if (name == "ME") ourDest else byName(name)?.dest
                        say(if (v != null) "NAMING REPLY RESULT=OK NAME=$name VALUE=$v" else "NAMING REPLY RESULT=KEY_NOT_FOUND NAME=$name")
                    }
                    l.startsWith("STREAM ACCEPT") -> { say("STREAM STATUS RESULT=OK"); accepts += s; return }
                    l.startsWith("STREAM CONNECT") -> { say("STREAM STATUS RESULT=CANT_REACH_PEER"); return }
                }
            }
        }

        /** A UDP tracker as zzzot answers: connect over Datagram2, announce over Datagram3, raw replies. */
        private fun tracker(sub: Char, from: Int, to: Int, p: ByteArray) {
            assertEquals(6969, to)
            assertEquals(ourTrackerPort, from)
            val bb = java.nio.ByteBuffer.wrap(p)
            val reply = when (sub) {
                '2' -> {
                    assertEquals(16, p.size)
                    assertEquals(0x41727101980L, bb.long); assertEquals(0, bb.int)
                    java.nio.ByteBuffer.allocate(18).putInt(0).putInt(bb.int).putLong(0x1234567890L).putShort(600).array()
                }
                '3' -> {
                    assertEquals(98, p.size)
                    assertEquals(0x1234567890L, bb.long); assertEquals(1, bb.int)
                    val tid = bb.int
                    // the port field must be the I2CP from-port
                    assertEquals(from, java.nio.ByteBuffer.wrap(p, 96, 2).short.toInt() and 0xFFFF)
                    trackerAnnounces += p
                    val peers = trackerPeers
                    java.nio.ByteBuffer.allocate(20 + 32 * (peers.size + 1)).putInt(1).putInt(tid).putInt(1800).putInt(3).putInt(7)
                        .apply { peers.forEach { put(it) }; put(ByteArray(32)) }.array()
                }
                else -> throw AssertionError("tracker : sous-session $sub")
            }
            sock.send(DatagramPacket(reply, reply.size, InetAddress.getLoopbackAddress(), trackerForward))
        }

        override fun close() { runCatching { tcp.close() }; runCatching { udp.close() }; runCatching { sock.close() } }
    }

    /** An I2P BitTorrent peer arriving on libtorrent's STREAM ACCEPT: handshake, extensions, our DHT ports. */
    private fun incomingPeer(s: Socket, from: Remote, infoHash: ByteArray): Map<String, Any> {
        val o: OutputStream = s.getOutputStream(); val i = s.getInputStream()
        o.write((from.dest + "\n").toByteArray())
        val reserved = ByteArray(8).also { it[5] = 0x10 }
        o.write(byteArrayOf(19) + "BitTorrent protocol".toByteArray() + reserved + infoHash + "-I2PSNARK-".toByteArray() + ByteArray(10))
        o.write(msg(20, byteArrayOf(0) + Bencode.encode(mapOf("m" to mapOf("i2p_dht" to 3)))))
        o.flush()
        s.soTimeout = 20_000
        val hs = ByteArray(68); readFully(i, hs)
        // libtorrent's extension handshake: it must offer i2p_dht
        while (true) {
            val len = ByteArray(4).also { readFully(i, it) }.let { java.nio.ByteBuffer.wrap(it).int }
            val body = ByteArray(len).also { readFully(i, it) }
            if (len > 1 && body[0] == 20.toByte() && body[1] == 0.toByte()) {
                @Suppress("UNCHECKED_CAST")
                val m = Bencode.decode(body.copyOfRange(2, body.size)) as Map<String, Any>
                val id = m.dict("m")!!.long("i2p_dht")!!.toInt()
                // our ports, as i2psnark sends them
                o.write(msg(20, byteArrayOf(id.toByte()) + Bencode.encode(mapOf("port" to from.dht.queryPort, "rport" to from.dht.queryPort + 1))))
                o.flush()
                return m
            }
        }
    }

    private fun msg(id: Int, payload: ByteArray): ByteArray =
        java.nio.ByteBuffer.allocate(5 + payload.size).putInt(1 + payload.size).put(id.toByte()).put(payload).array()

    private fun readFully(i: InputStream, b: ByteArray) {
        var n = 0
        while (n < b.size) { val r = i.read(b, n, b.size - n); if (r < 0) error("fin du flux"); n += r }
    }

    private fun waitFor(what: String, timeoutMs: Long = 30_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            if (System.currentTimeMillis() > end) throw AssertionError("délai dépassé : $what")
            Thread.sleep(100)
        }
    }

    /** A router older than SAM 3.3 keeps the plain stream session: I2P torrents work, without the DHT. */
    @Test fun olderRoutersKeepThePlainSession() = runBlocking<Unit> {
        FakeSam(fakeDest(), sam33 = false).use { sam ->
            val root = Files.createTempDirectory("i2pdht").toFile()
            val engine = TorrentEngine(File(root, "data"), File(root, "dl"), BtSettings(
                listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false,
                proxyType = ProxyType.I2P, proxyHost = "127.0.0.1", proxyPort = sam.port, i2pDht = true,
            ))
            try {
                engine.start()
                waitFor("session I2P") { synchronized(sam.commands) { sam.commands.toList() }.any { it.startsWith("NAMING LOOKUP NAME=ME") } }
                val cmds = synchronized(sam.commands) { sam.commands.toList() }
                assertTrue(cmds.toString(), cmds.any { it.startsWith("SESSION CREATE STYLE=STREAM ") })
                assertTrue(cmds.none { it.startsWith("SESSION ADD") })
                waitFor("état refusé") { engine.i2pDhtStatus.state.startsWith("refusée") }
            } finally {
                engine.close()
                root.deleteRecursively()
            }
        }
    }

    @Test fun torrentFindsPeersThroughTheI2pDht() = runBlocking<Unit> {
        val ourDest = fakeDest()
        FakeSam(ourDest).use { sam ->
            val root = Files.createTempDirectory("i2pdht").toFile()
            val src = File(root, "src").apply { mkdirs() }
            val file = File(src, "f.bin").apply { writeBytes(ByteArray(300_000).also(rnd::nextBytes)) }
            val torrent = TorrentBuilder().path(file).generate().entry().bencode()
            val engine = TorrentEngine(File(root, "data"), File(root, "dl"), BtSettings(
                listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false,
                proxyType = ProxyType.I2P, proxyHost = "127.0.0.1", proxyPort = sam.port, i2pDht = true,
            ))
            try {
                engine.start()
                val id = engine.addTorrentBytes(torrent)
                // the v1 info hash (i2psnark's DHT knows no other), also for a hybrid torrent
                val ih = engine.detail(id)!!.v1Hash!!.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

                // 1. libtorrent opened a MASTER session with the stream and both datagram subsessions
                waitFor("sous-sessions SAM") { sam.replyForward != 0 }
                val cmds = synchronized(sam.commands) { sam.commands.toList() }
                assertTrue(cmds.toString(), cmds.any { it.startsWith("SESSION CREATE STYLE=MASTER ") })
                assertTrue(cmds.any { it.startsWith("SESSION ADD STYLE=STREAM ") })
                assertTrue(cmds.any { it.startsWith("SESSION ADD STYLE=DATAGRAM ") && "FROM_PORT=${sam.ourQueryPort} LISTEN_PORT=${sam.ourQueryPort} HOST=127.0.0.1" in it })
                assertTrue(cmds.any { it.startsWith("SESSION ADD STYLE=RAW ") && "LISTEN_PORT=${sam.ourQueryPort + 1} PROTOCOL=18" in it })
                waitFor("DHT I2P démarrée") { engine.i2pDht.dht != null }

                // 2. a remote node R knows a peer P of our torrent
                val r = sam.addRemote()
                val p = sam.addRemote()
                p.dht.addNodeHint(r.dht.myHash, r.dht.queryPort)
                assertTrue(p.dht.getPeers(ih, announce = true, seed = true, maxWaitMs = 5_000).announcedTo == 1)

                // 3. R connects to us as an I2P peer and gives its DHT ports through the extension
                val accept = sam.accepts.poll(30, TimeUnit.SECONDS) ?: throw AssertionError("pas de STREAM ACCEPT")
                val theirHandshake = incomingPeer(accept, r, ih)
                assertTrue("i2p_dht absent de la poignée de main : $theirHandshake", theirHandshake.dict("m")!!.containsKey("i2p_dht"))

                // 4. our DHT pings R, finds P and hands it to libtorrent, which looks it up to connect
                waitFor("recherche de P par libtorrent", 60_000) { synchronized(sam.commands) { sam.commands.toList() }.any { it.startsWith("NAMING LOOKUP NAME=${I2pAddr.b32(p.dht.myHash)}") } }
                waitFor("annonce chez R", 30_000) { r.dht.stats().storedPeers >= 2 }
                // every datagram left from our query port with the right subsession
                val udp = synchronized(sam.commands) { sam.commands.toList() }.filter { it.startsWith("UDP ") }
                assertTrue(udp.isNotEmpty())
                assertTrue(udp.toString(), udp.all { "FROM_PORT=${sam.ourQueryPort} " in it })
                runCatching { accept.close() }
            } finally {
                engine.close()
                root.deleteRecursively()
            }
        }
    }

    /** P-5: a udp://name.i2p tracker, announced to by our client (libtorrent cannot), with the DHT off. */
    @Test fun torrentFindsPeersThroughAnI2pUdpTracker() = runBlocking<Unit> {
        FakeSam(fakeDest()).use { sam ->
            val root = Files.createTempDirectory("i2ptracker").toFile()
            val src = File(root, "src").apply { mkdirs() }
            val file = File(src, "f.bin").apply { writeBytes(ByteArray(300_000).also(rnd::nextBytes)) }
            val torrent = TorrentBuilder().path(file).generate().entry().bencode()
            val engine = TorrentEngine(File(root, "data"), File(root, "dl"), BtSettings(
                listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false,
                proxyType = ProxyType.I2P, proxyHost = "127.0.0.1", proxyPort = sam.port, i2pDht = false,
            ))
            try {
                val peer = sam.addRemote()
                sam.trackerPeers = listOf(peer.dht.myHash)
                engine.start()
                val id = engine.addTorrentBytes(torrent)
                assertTrue(engine.addTracker(id, "udp://${sam.trackerName}:6969/announce"))

                runCatching { waitFor("sous-sessions du tracker") { sam.trackerSubsessions.size == 3 } }
                    .onFailure { throw AssertionError("sous-sessions du tracker : " + synchronized(sam.commands) { sam.commands.toList() }) }
                assertEquals(listOf("DATAGRAM2", "DATAGRAM3", "RAW"), sam.trackerSubsessions.map { it.substringBefore(' ') })
                assertTrue(sam.ourTrackerPort != sam.ourQueryPort && sam.ourTrackerPort != sam.ourQueryPort + 1)

                // started, then libtorrent looks the peer up to connect to it
                waitFor("annonce au tracker", 60_000) { sam.trackerAnnounces.isNotEmpty() }
                val a = java.nio.ByteBuffer.wrap(sam.trackerAnnounces.first())
                // the v1 info hash (20 bytes), also for a hybrid torrent
                val ih = engine.detail(id)!!.v1Hash!!.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
                assertTrue(ih.contentEquals(sam.trackerAnnounces.first().copyOfRange(16, 36)))
                assertEquals(2, a.getInt(80)) // started
                waitFor("recherche du pair par libtorrent", 60_000) {
                    synchronized(sam.commands) { sam.commands.toList() }.any { it.startsWith("NAMING LOOKUP NAME=${I2pAddr.b32(peer.dht.myHash)}") }
                }
                // the tracker list shows our client's result, not libtorrent's refusal
                val row = engine.detail(id)!!.trackers.single { it.url.contains(sam.trackerName) }
                assertTrue(row.toString(), row.working && row.fails == 0 && "1 pair" in row.message)
                assertTrue(row.toString(), (row.nextAnnounceIn ?: 0) in 1700..1800)
                // the DHT stayed off: no DHT datagram was sent
                assertTrue(synchronized(sam.commands) { sam.commands.toList() }.filter { it.startsWith("UDP ") }.all { "FROM_PORT=${sam.ourTrackerPort} " in it })
            } finally {
                engine.close()
                root.deleteRecursively()
            }
        }
    }
}
