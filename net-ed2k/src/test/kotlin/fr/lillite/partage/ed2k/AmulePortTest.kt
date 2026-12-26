package fr.lillite.partage.ed2k

import fr.lillite.partage.core.net.MapMethod
import fr.lillite.partage.core.net.PortMapper
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.TimeUnit

/** CX-36 against a real aMule: eMule behind a box that gives another public port (aMule helpers of [AmuleInteropTest]). */
class AmulePortTest {
    private val base = AmuleInteropTest()

    @Before fun setUp() = base.setUp()

    @After fun tearDown() = base.tearDown()

    /**
     * CX-36, checked against aMule: the box forwards public port B to our listening port A (NAT-PMP
     * gave another port than the one asked). eMule announces B at its server login; the server
     * gives aMule our address with the port of that login, and aMule downloads the whole file
     * through the forwarding, as from a box.
     */
    @Test fun amuleDownloadsThroughAnotherPublicPort() = runBlocking {
        // the upload side of our engine in the message of a failure (ticket #143)
        fr.lillite.partage.core.Journal.level = fr.lillite.partage.core.Journal.Level.DEBUG
        val ours = File(base.root, "nos-telechargements").apply { mkdirs() }
        val random = ByteArray(4_000_000).also { java.util.Random(45).nextBytes(it) }
        File(ours, "redirige.bin").writeBytes(random)
        val lan = base.lanAddress()
        assumeTrue("aucune adresse privée locale : test ignoré", lan != null)
        val port = base.freePort()
        val public = base.freePort()
        val nat = natPmpGiving(public)
        val forwarded = java.util.concurrent.atomic.AtomicLong()
        // as a box: to the local port the TCP mapping asked for (the engine moves off a port taken
        // meanwhile, CX-41, and maps the one it listens on: ticket #254)
        val forward = forwarder(lan!!, public, { natTcpInternal.get().takeIf { it > 0 } ?: port }, forwarded)
        var trail: AmuleSourceTrail? = null
        try {
            // the source the server gives is our address with the port of our own login (the first one:
            // aMule logs in to the same server later)
            val server = java.util.concurrent.atomic.AtomicReference<FakeEd2kServer>()
            val fake = FakeEd2kServer("faux", sources = { listOf(lan.address to (server.get()?.loginPorts?.firstOrNull() ?: 0)) }, bind = lan, plainSources = true)
            server.set(fake)
            base.fakes += fake
            val e = behindNatPmp(ours, port, nat.localPort, ServerEntry("faux", lan.hostAddress, fake.port, priority = ServerPriority.HIGH))
            e.start()
            val until0 = System.currentTimeMillis() + 60_000
            while ((e.shared.files.value.isEmpty() || e.advertisedTcpPort() != public) && System.currentTimeMillis() < until0) Thread.sleep(200)
            assertEquals("eMule annonce le port public donné par la box", public, e.advertisedTcpPort())
            while (fake.loginPorts.isEmpty() && System.currentTimeMillis() < until0) Thread.sleep(200)
            assertEquals("le serveur a reçu le port public à notre connexion", listOf(public), fake.loginPorts.toList())
            assertTrue("notre port local n'est pas annoncé", e.options.tcpPort != public)
            val k = e.shared.files.value.single().known
            val incoming = File(base.root, "amule-recus").apply { mkdirs() }
            val target = File(incoming, "redirige.bin")
            // aMule's connection ends at the box's public port (the forwarding), not at ours: that
            // is where its Asio stall shows (ticket #143: watched on our port, it was never seen)
            // #254: every attempt of aMule towards the source it was given, even one nothing answered
            trail = AmuleSourceTrail(public)
            val (ec, restarts) = amuleFetches(target, k.size, public, fake.port) {
                val (_, ec) = base.startAmule(incoming, listOf(ServerEntry("faux", lan.hostAddress, fake.port)))
                Thread.sleep(2_000)
                val logins = fake.logins.get()
                assertLogsIn(fake, logins, base.amulecmd(ec, "connect ${lan.hostAddress}:${fake.port}"))
                if (target.length() != k.size) base.amulecmd(ec, "add ed2k://|file|redirige.bin|${k.size}|${k.md4Hex}|/")
                ec
            }
            val journal = fr.lillite.partage.core.Journal.recent().takeLast(200).joinToString("\n")
            assertArrayEquals(
                listOf(
                    "redirige.bin reçu par aMule par le port public $public (redémarrages : $restarts)",
                    base.amulecmd(ec, "show dl") + base.amuleLog(),
                    "--- faux serveur ---", "paquets ${fake.packets}, sources demandées ${fake.sourceRequests}, ports ${fake.loginPorts}",
                    // ticket #254: aMule had the source and dropped it, nothing reached us; did it connect at all?
                    "--- redirection de la box ---", "octets transmis à aMule : ${forwarded.get()}", forwardLog.joinToString("\n").ifEmpty { "aucune connexion reçue" },
                    "--- sockets vers le port public $public ---", trail?.report(),
                    "--- notre journal ---", journal,
                ).joinToString("\n"),
                random, target.takeIf { it.isFile }?.readBytes(),
            )
            assertTrue("les octets sont passés par la redirection : ${forwarded.get()}", forwarded.get() >= random.size)
        } finally {
            trail?.close()
            runCatching { forward.close() }
            nat.close()
        }
    }

    /** Our engine on [port], opening its ports with the NAT-PMP « box » on [natPort], logging in to [server]. */
    private fun behindNatPmp(ours: File, port: Int, natPort: Int, server: ServerEntry): Ed2kEngine {
        val loopback = java.net.InetAddress.getLoopbackAddress()
        val list = ServerList(File(base.root, "ed2k/server.met"), { emptyList() }).apply { load(); add(server) }
        val e = Ed2kEngine(
            dataDir = File(base.root, "ed2k"),
            downloadDir = ours,
            serverList = list,
            bundledNodes = { null },
            options = Ed2kOptions(tcpPort = port, kad = false, portMapping = true, mapMethods = setOf(MapMethod.NAT_PMP)),
            gateway = { loopback },
        )
        e.mapper = PortMapper(gateway = { loopback }, natPort = natPort, methods = { setOf(MapMethod.NAT_PMP) })
        base.engine = e
        return e
    }

    /** Waits 30 s for aMule's login on [fake]; else says what amulecmd answered ([said]) and what reached the server. */
    private fun assertLogsIn(fake: FakeEd2kServer, logins: Int, said: String) {
        val until = System.currentTimeMillis() + 30_000
        while (fake.logins.get() == logins && System.currentTimeMillis() < until) Thread.sleep(200)
        // to tell a frozen aMule from a lost login (#254)
        assertTrue(
            listOf("aMule ne s'est pas connecté au faux serveur", said, "paquets reçus par le serveur : ${fake.packets}", base.amuleLog()).joinToString("\n"),
            fake.logins.get() > logins,
        )
    }

    /**
     * aMule downloads [target] ([size] bytes) from us through [port] (the one its connections end
     * at); [launch] starts it and returns its EC port.
     * Restarted on aMule's own Asio stall (see [AmuleStallWatch]); left to finish its « Completing ».
     * Returns the last EC port and the restarts made.
     */
    private fun amuleFetches(target: File, size: Long, port: Int, serverPort: Int, launch: () -> Int): Pair<Int, Int> {
        var ec = launch()
        // #254: its connection to the server freezes too, before the sources come: watched as well
        val watch = AmuleStallWatch(port, serverPort = serverPort, amulePid = { base.amule?.pid() })
        val nudge = AmuleCompletionNudge(target.parentFile, { base.amulecmd(ec, it) })
        var restarts = 0
        val until = System.currentTimeMillis() + 300_000
        while (System.currentTimeMillis() < until && target.length() != size) {
            Thread.sleep(1_000)
            nudge.check()
            if (restarts < 30 && watch.stalled()) {
                restarts++
                println("aMule ne lit plus ${watch.lastOn} (bogue Asio d'aMule 2.3.3) : redémarrage $restarts")
                base.amule?.let { p -> p.destroy(); if (!p.waitFor(20, TimeUnit.SECONDS)) p.destroyForcibly() }
                watch.reset()
                ec = launch()
            }
        }
        val until3 = System.currentTimeMillis() + 120_000
        while (System.currentTimeMillis() < until3 && target.length() != size && "Completing" in base.amulecmd(ec, "show dl")) Thread.sleep(2_000)
        return ec to restarts
    }

    /** A NAT-PMP « box » on the loopback that gives [public] for any TCP port asked (the UDP ones as asked). */
    private fun natPmpGiving(public: Int): java.net.DatagramSocket {
        val nat = java.net.DatagramSocket(0, java.net.InetAddress.getLoopbackAddress())
        Thread({
            val buf = ByteArray(64)
            while (!nat.isClosed) {
                val pk = java.net.DatagramPacket(buf, buf.size)
                if (runCatching { nat.receive(pk) }.isFailure) break
                natPmpAnswer(buf.copyOf(pk.length), public)?.let { answer ->
                    runCatching { nat.send(java.net.DatagramPacket(answer, answer.size, pk.socketAddress)) }
                }
            }
        }, "faux-nat-pmp").apply { isDaemon = true; start() }
        return nat
    }

    private fun natPmpAnswer(req: ByteArray, public: Int): ByteArray? {
        if (req[0].toInt() != 0) return null
        if (req.size == 2) return java.nio.ByteBuffer.allocate(12).put(0).put(128.toByte()).putShort(0).putInt(5).put(byteArrayOf(198.toByte(), 51, 100, 9)).array()
        val b = java.nio.ByteBuffer.wrap(req)
        // a mapping, not its removal (lifetime 0): that is where the forwarding goes
        if (req[1].toInt() == 2 && b.getInt(8) != 0) natTcpInternal.set(b.getShort(4).toInt() and 0xFFFF)
        val ext = if (req[1].toInt() == 2) public.toShort() else b.getShort(6)
        return java.nio.ByteBuffer.allocate(16).put(0).put((128 + req[1]).toByte()).putShort(0).putInt(5).putShort(b.getShort(4)).putShort(ext).putInt(7200).array()
    }

    /** The local port of the box's last TCP mapping (0: none yet), where its forwarding goes. */
    private val natTcpInternal = java.util.concurrent.atomic.AtomicInteger()

    /** What the box's forwarding saw (ticket #254: did aMule's connection ever reach it, and us?). */
    private val forwardLog = java.util.concurrent.ConcurrentLinkedQueue<String>()

    /** The box's forwarding: [lan]:[public] to [lan]:[port] (read at each connection); [count] adds the bytes sent back (our upload). */
    private fun forwarder(lan: java.net.InetAddress, public: Int, port: () -> Int, count: java.util.concurrent.atomic.AtomicLong): ServerSocket {
        val forward = ServerSocket(public, 10, lan)
        Thread({
            while (!forward.isClosed) {
                val inside = runCatching { forward.accept() }.getOrNull() ?: break
                val at = java.time.LocalTime.now().withNano(0)
                val target = port()
                val to = runCatching { java.net.Socket(lan, target) }
                to.onSuccess { forwardLog += "$at connexion de ${inside.remoteSocketAddress} transmise au port $target" }
                    .onFailure { forwardLog += "$at connexion de ${inside.remoteSocketAddress} NON transmise au port $target : $it" }
                val ok = to.getOrNull()
                if (ok == null) inside.close() else { pump(inside, ok, null); pump(ok, inside, count) }
            }
        }, "redirection-accept").apply { isDaemon = true; start() }
        return forward
    }

    private fun pump(a: java.net.Socket, b: java.net.Socket, count: java.util.concurrent.atomic.AtomicLong?) = Thread({
        runCatching {
            val buf = ByteArray(65536)
            var n = a.getInputStream().read(buf)
            while (n >= 0) {
                b.getOutputStream().write(buf, 0, n)
                count?.addAndGet(n.toLong())
                n = a.getInputStream().read(buf)
            }
        }
        runCatching { a.close() }; runCatching { b.close() }
    }, "redirection").apply { isDaemon = true; start() }
}
