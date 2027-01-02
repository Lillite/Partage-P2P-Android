package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Chrono
import fr.lillite.partage.core.Links
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.core.net.MethodMemory
import fr.lillite.partage.core.net.PortMapper
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Connection and network-change speed of eMule (cahier CX, lot 1), against fake servers and a
 * fake box on this machine. Each measured test prints « Mesure CX-n » lines for the CI log.
 */
class ConnexionRapideTest {
    private val root: File = Files.createTempDirectory("cx").toFile()
    private val closers = CopyOnWriteArrayList<AutoCloseable>()
    private var engine: Ed2kEngine? = null

    @After fun tearDown() {
        engine?.close()
        closers.forEach { runCatching { it.close() } }
        root.deleteTree()
    }

    /**
     * The link opened after the network change is logged in and the state shows a server (ticket
     * #115). The state is taken every 500 ms and equal states are not published again: right after
     * the new login it may still be the one taken before the drop (old link, same server, same ID),
     * then one taken between the login and its ID (no server). The engine marks the new link's ID
     * in the network chrono; from then on every state taken shows the new link.
     */
    private fun newLinkShown(e: Ed2kEngine): Boolean =
        Chrono.snapshot()[Ed2kEngine.CHRONO_NETWORK]?.get("1re connexion serveur") != null && e.state.value.server != null

    /** The engine's last journal lines, joined to a failure message (ticket #202). */
    private fun journal() = fr.lillite.partage.core.Journal.recent().joinToString("\n")

    private fun waitFor(ms: Long = 20_000, what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond()) {
            // the engine's last journal lines with the failure: a CI case can be read without a rerun (ticket #202)
            if (System.currentTimeMillis() > end) {
                throw AssertionError("délai dépassé : $what\n" + journal())
            }
            Thread.sleep(50)
        }
    }

    /**
     * A box answering PCP after [delayMs] (a real box takes a moment), on [address]:[port] (0 = any
     * free port). [mapped] turns true once it answered; [requests] counts what it received.
     */
    private class FakeBox(address: InetAddress, port: Int = 0, private val delayMs: Long) : AutoCloseable {
        val socket = DatagramSocket(InetSocketAddress(address, port))
        val mapped = AtomicBoolean(false)
        val requests = AtomicInteger()

        /** CX-32: seconds since the box started, sent in every answer; it moves on like a real box's. */
        @Volatile private var epochBase = 1L

        @Volatile private var epochSetAt = System.currentTimeMillis()

        /** CX-35: silent until then (a box still starting). */
        val silentUntil = java.util.concurrent.atomic.AtomicLong(0)

        /** CX-31: lease of the last MAP request, seconds. */
        val lastLease = java.util.concurrent.atomic.AtomicLong(-1)

        /** CX-36: public TCP port given for any TCP port asked; 0 = the one suggested. */
        val tcpPublic = AtomicInteger(0)

        fun setEpoch(v: Long) { epochBase = v; epochSetAt = System.currentTimeMillis() }

        fun epochNow(): Int = (epochBase + (System.currentTimeMillis() - epochSetAt) / 1000).toInt()

        init {
            thread(isDaemon = true) {
                val buf = ByteArray(1500)
                while (!socket.isClosed) {
                    val p = DatagramPacket(buf, buf.size)
                    runCatching { socket.receive(p) }.onFailure { return@thread }
                    val req = buf.copyOf(p.length)
                    requests.incrementAndGet()
                    if (req[0].toInt() == 2 && System.currentTimeMillis() >= silentUntil.get()) answer(req, p.socketAddress)
                }
            }
        }

        private fun answer(req: ByteArray, from: java.net.SocketAddress) {
            if (req[1].toInt() == 0) { // ANNOUNCE: the epoch only
                val r = ByteBuffer.allocate(24).put(2).put(0x80.toByte()).put(0).put(0).putInt(0).putInt(epochNow()).array()
                runCatching { socket.send(DatagramPacket(r, r.size, from)) }
                return
            }
            lastLease.set(ByteBuffer.wrap(req).getInt(4).toLong())
            thread(isDaemon = true) {
                Thread.sleep(delayMs)
                val r = ByteBuffer.allocate(60)
                r.put(2).put(0x81.toByte()).put(0).put(0).putInt(3600).putInt(epochNow()).put(ByteArray(12))
                r.put(req, 24, 12).put(req[36]).put(ByteArray(3)).put(req, 40, 2)
                val pub = tcpPublic.get()
                if (req[36].toInt() == 6 && pub > 0) r.putShort(pub.toShort()) else r.put(req, 42, 2)
                r.put(ByteArray(10)).put(-1).put(-1).put(byteArrayOf(203.toByte(), 0, 113, 7))
                mapped.set(true)
                runCatching { socket.send(DatagramPacket(r.array(), 60, from)) }
            }
        }

        val port: Int get() = socket.localPort
        override fun close() = socket.close()
    }

    private fun silentUdp(): InetSocketAddress {
        val s = DatagramSocket(0, InetAddress.getLoopbackAddress()); closers += s
        return InetSocketAddress(InetAddress.getLoopbackAddress(), s.localPort)
    }

    private fun engine(list: ServerList, mapping: Boolean, gateway: () -> InetAddress?, live: () -> Set<InetAddress> = { Ed2kEngine.interfaceAddresses() }) =
        Ed2kEngine(
            File(root, "data"), File(root, "dl"), serverList = list, bundledNodes = { null },
            options = Ed2kOptions(tcpPort = ServerSocket(0).use { it.localPort }, kad = false, portMapping = mapping),
            serverPolicy = { ServerPolicy(secondary = 0, udpSources = false) },
            gateway = gateway, liveAddresses = live,
        ).also { engine = it }

    private fun serverList(vararg servers: FakeEd2kServer, host: String = "127.0.0.1"): ServerList {
        val list = ServerList(File(root, "data/server.met"), { emptyList() })
        list.load()
        servers.forEach { list.add(ServerEntry("Serveur ${it.name}", host, it.port, priority = ServerPriority.HIGH)) }
        return list
    }

    /** Each « Tout arrêter » kept the closed server connections in memory, and the whole old session with them (VE-17). */
    @Test fun aStopKeepsNoServerConnection() {
        val srv = FakeEd2kServer("A", lowIdFor = { null }).also { closers += it }
        val e = engine(serverList(srv), mapping = false, gateway = { null })
        repeat(2) {
            e.start()
            waitFor(what = "connexion au serveur") { e.state.value.server != null && e.serverNatT.tracked > 0 }
            // this server says nothing of IPv6: an answer of it, as a real one gives
            e.serverIpv6.ident(Any(), 0, 0, null) { _, _ -> }
            assertEquals(1, e.serverIpv6.tracked)
            e.stop()
            assertEquals(0, e.serverNatT.tracked)
            assertEquals(0, e.serverIpv6.tracked)
        }
    }

    /**
     * Runs one start against a box that opens the ports after 1.5 s and a server that gives a low ID
     * until then; returns the ID of the first login, the ms to the first high ID and the logins made.
     */
    private fun firstLogin(waitMs: Long): Triple<Boolean, Long, Int> {
        val box = FakeBox(InetAddress.getLoopbackAddress(), delayMs = 1_500).also { closers += it }
        val firstHigh = CopyOnWriteArrayList<Boolean>()
        val srv = FakeEd2kServer("A", lowIdFor = { if (box.mapped.get()) null else 77 }).also { closers += it }
        val e = engine(serverList(srv), mapping = true, gateway = { InetAddress.getLoopbackAddress() })
        e.mapper = PortMapper(gateway = { InetAddress.getLoopbackAddress() }, natPort = box.port, ssdpTarget = silentUdp())
        e.portsWaitMs = waitMs
        val t0 = System.currentTimeMillis()
        e.start()
        waitFor(what = "première connexion") { e.state.value.server != null }
        firstHigh += e.state.value.server!!.highId
        waitFor(what = "ID haute") { e.state.value.server?.highId == true }
        val ms = System.currentTimeMillis() - t0
        val logins = srv.logins.get()
        e.close(); engine = null
        srv.close(); box.close()
        return Triple(firstHigh.single(), ms, logins)
    }

    /** CX-7 (wait for the ports) and CX-8 (one reconnection for a high ID), before / after. */
    @Test fun highIdFromTheFirstLogin() {
        val before = firstLogin(waitMs = 0)
        val after = firstLogin(waitMs = Ed2kEngine.PORTS_WAIT_MS)
        println("Mesure CX-7 : 1re connexion en ID ${if (before.first) "haute" else "basse"} sans attente, ${if (after.first) "haute" else "basse"} avec attente des ports")
        println("Mesure CX-7/8 : ID haute obtenue en ${before.second} ms (${before.third} connexion(s)) sans attente, ${after.second} ms (${after.third}) avec")
        fr.lillite.partage.core.MeasureLog.note("cx_id_haute_ms" to after.second)
        // Without waiting: a low ID first, then exactly one reconnection gives the high ID (CX-8).
        assertFalse(before.first)
        assertEquals(2, before.third)
        // Waiting for the ports: the high ID at the first login, with a single login (CX-7).
        assertTrue(after.first)
        assertEquals(1, after.third)
    }

    /** CX-8: never a second reconnection for a high ID within 2 minutes. */
    @Test fun neverTwoReconnectionsForAHighId() {
        val box = FakeBox(InetAddress.getLoopbackAddress(), delayMs = 300).also { closers += it }
        val srv = FakeEd2kServer("A", lowIdFor = { 77 }).also { closers += it } // never reachable
        val e = engine(serverList(srv), mapping = true, gateway = { InetAddress.getLoopbackAddress() })
        e.mapper = PortMapper(gateway = { InetAddress.getLoopbackAddress() }, natPort = box.port, ssdpTarget = silentUdp())
        e.portsWaitMs = 0
        e.start()
        waitFor(what = "reconnexion pour l'ID haute") { e.relogsForHighId == 1 && srv.logins.get() == 2 && e.state.value.server != null }
        e.portsOpenedAgainForTest()
        Thread.sleep(3_000)
        assertEquals(1, e.relogsForHighId)
        assertEquals(2, srv.logins.get())
    }

    /**
     * Coupures du 26 déc.: a low ID got with the ports already open (a box that says yes but does not
     * forward) is left alone when the automatic port test opens them again; « Réessayer » by the
     * user still gives its one reconnection.
     */
    @Test fun portsOpenedAgainByTheAutomaticTestReconnectNothing() {
        val box = FakeBox(InetAddress.getLoopbackAddress(), delayMs = 50).also { closers += it }
        val srv = FakeEd2kServer("A", lowIdFor = { 77 }).also { closers += it } // never reachable
        val e = engine(serverList(srv), mapping = true, gateway = { InetAddress.getLoopbackAddress() })
        e.mapper = PortMapper(gateway = { InetAddress.getLoopbackAddress() }, natPort = box.port, ssdpTarget = silentUdp())
        e.start()
        waitFor(what = "connexion en ID basse, ports déjà ouverts") { e.state.value.server != null && e.state.value.portStatus == PortStatus.OPEN }
        Thread.sleep(1_000)
        assertEquals("connexion après l'ouverture des ports : pas de reconnexion", 1, srv.logins.get())
        val before = box.requests.get()
        assertTrue(e.retryPortMapping(byUser = false))
        waitFor(what = "ports rouverts par le test automatique") { box.requests.get() > before && e.state.value.portStatus == PortStatus.OPEN }
        Thread.sleep(3_000)
        assertEquals("test automatique : aucune reconnexion", 1, srv.logins.get())
        assertEquals(0, e.relogsForHighId)
        assertTrue(e.retryPortMapping())
        waitFor(what = "« Réessayer » : une reconnexion pour l'ID haute") { srv.logins.get() == 2 && e.state.value.server != null }
        assertEquals(1, e.relogsForHighId)
    }

    /** Review of the 26 Dec.: on a new box (server link kept), its first port opening may relog for a high ID. */
    @Test fun aNewBoxMayGiveTheHighIdAgain() {
        val port = DatagramSocket(0, InetAddress.getLoopbackAddress()).use { it.localPort }
        val boxA = FakeBox(InetAddress.getByName("127.0.0.1"), port, delayMs = 50).also { closers += it }
        val boxB = runCatching { FakeBox(InetAddress.getByName("127.0.0.2"), port, delayMs = 50) }.getOrNull()
        assumeTrue("127.0.0.2 indisponible sur cette machine", boxB != null)
        closers += boxB!!
        val gw = java.util.concurrent.atomic.AtomicReference(InetAddress.getByName("127.0.0.1"))
        val srv = FakeEd2kServer("A", lowIdFor = { 77 }).also { closers += it }
        val e = engine(serverList(srv), mapping = true, gateway = { gw.get() })
        e.mapper = PortMapper(gateway = { gw.get() }, natPort = port, ssdpTarget = silentUdp())
        e.start()
        waitFor(what = "connexion en ID basse sur la box A") { boxA.mapped.get() && e.state.value.server != null }
        Thread.sleep(1_000)
        assertEquals(1, srv.logins.get())
        gw.set(InetAddress.getByName("127.0.0.2"))
        e.networkChanged()
        waitFor(what = "ports ouverts sur la box B, puis une reconnexion pour l'ID haute") { boxB.mapped.get() && srv.logins.get() == 2 }
        assertEquals(1, e.relogsForHighId)
    }

    /** CX-7 bound: a box that never answers delays the first login by [Ed2kEngine.PORTS_WAIT_MS] at most. */
    @Test fun aSilentBoxDelaysTheLoginBoundedly() {
        val srv = FakeEd2kServer("A").also { closers += it }
        val silent = silentUdp()
        val e = engine(serverList(srv), mapping = true, gateway = { InetAddress.getLoopbackAddress() })
        e.mapper = PortMapper(gateway = { InetAddress.getLoopbackAddress() }, natPort = silent.port, ssdpTarget = silentUdp())
        val t0 = System.currentTimeMillis()
        e.start()
        waitFor(what = "connexion malgré la box muette") { e.state.value.server != null }
        val ms = System.currentTimeMillis() - t0
        println("Mesure CX-7 : box muette, 1re connexion après $ms ms (borne ${Ed2kEngine.PORTS_WAIT_MS} ms)")
        assertTrue("$ms ms", ms < Ed2kEngine.PORTS_WAIT_MS + 3_000)
    }

    /** A non-loopback IPv4 of this machine: the old network's address in the tests below. */
    private fun lanAddress(): InetAddress? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
    }.getOrNull()

    /** CX-1 and CX-3: the old network's server link and client links are closed and taken up again at once. */
    @Test fun networkChangeReconnectsAtOnce() {
        val lan = lanAddress()
        assumeTrue("pas d'adresse réseau autre que la boucle locale", lan != null)
        val srv = FakeEd2kServer("A", bind = lan!!).also { closers += it }
        val gone = AtomicBoolean(false)
        val e = engine(serverList(srv, host = lan.hostAddress), mapping = false, gateway = { null },
            live = { if (gone.get()) setOf(InetAddress.getLoopbackAddress()) else Ed2kEngine.interfaceAddresses() },)
        e.start()
        waitFor(what = "connexion") { e.state.value.server != null }
        val hex = "0123456789abcdef0123456789abcdef"
        runBlocking { e.add(Links.parse("ed2k://|file|test.bin|1000000|$hex|/")!!) }

        // A change that leaves our address in place (new IPv6 privacy address): nothing is cut.
        e.networkChanged()
        Thread.sleep(1_500)
        assertEquals(1, srv.logins.get())

        // The address is gone (Wi-Fi to mobile data): the server is logged in to again at once.
        gone.set(true)
        val t0 = System.currentTimeMillis()
        e.networkChanged()
        waitFor(what = "nouvelle connexion au même serveur") { srv.logins.get() == 2 && newLinkShown(e) }
        val ms = System.currentTimeMillis() - t0
        println("Mesure CX-1 : serveur reconnecté $ms ms après le changement de réseau (avant : attente de l'expiration du lien mort)")
        assertTrue("$ms ms", ms < 5_000)
        assertEquals("Serveur A", e.state.value.server!!.server.name)
        // Not a failure of the server, and the download is never put in error (CX-3).
        assertEquals(0, serverListOf(e).get("${lan.hostAddress}:${srv.port}")!!.fails)
        assertTrue(e.transfers.value.none { it.state == TransferState.ERROR })
        assertEquals(2, e.networkChanges)
        assertNotNull(Chrono.snapshot()[Ed2kEngine.CHRONO_NETWORK]?.get("1re connexion serveur"))
    }

    private fun serverListOf(e: Ed2kEngine) = e.serverList

    /** CX-2: after a change of box, the ports are opened on the new box and the old one is left alone. */
    @Test fun portsMoveToTheNewBox() {
        val port = DatagramSocket(0, InetAddress.getLoopbackAddress()).use { it.localPort }
        val boxA = FakeBox(InetAddress.getByName("127.0.0.1"), port, delayMs = 50).also { closers += it }
        val boxB = runCatching { FakeBox(InetAddress.getByName("127.0.0.2"), port, delayMs = 50) }.getOrNull()
        assumeTrue("127.0.0.2 indisponible sur cette machine", boxB != null)
        closers += boxB!!
        val gw = java.util.concurrent.atomic.AtomicReference(InetAddress.getByName("127.0.0.1"))
        val srv = FakeEd2kServer("A").also { closers += it }
        val e = engine(serverList(srv), mapping = true, gateway = { gw.get() })
        e.mapper = PortMapper(gateway = { gw.get() }, natPort = port, ssdpTarget = silentUdp())
        e.start()
        waitFor(what = "ports ouverts sur la box A") { boxA.mapped.get() && e.state.value.portMapping?.startsWith("Ports ouverts") == true }
        val fromA = boxA.requests.get()
        gw.set(InetAddress.getByName("127.0.0.2"))
        e.networkChanged()
        waitFor(what = "ports ouverts sur la box B") { boxB.mapped.get() }
        Thread.sleep(500)
        assertEquals("aucune demande à l'ancienne box", fromA, boxA.requests.get())
        assertTrue(boxB.requests.get() >= 2) // TCP and UDP
    }

    /**
     * Diagnostic of 10 Dec. (build 514): on mobile data eMule started with port mapping, then
     * restarted 2 s later to turn it off, losing its server. Port mapping now changes live.
     */
    @Test fun portMappingChangesWithoutRestart() {
        val box = FakeBox(InetAddress.getLoopbackAddress(), delayMs = 50).also { closers += it }
        val srv = FakeEd2kServer("A").also { closers += it }
        val e = engine(serverList(srv), mapping = true, gateway = { InetAddress.getLoopbackAddress() })
        e.mapper = PortMapper(gateway = { InetAddress.getLoopbackAddress() }, natPort = box.port, ssdpTarget = silentUdp())
        e.start()
        waitFor(what = "connexion") { e.state.value.server != null && box.mapped.get() }
        e.reconfigure(e.options.copy(portMapping = false, noMappingReason = "données mobiles"))
        Thread.sleep(1_500)
        assertEquals(1, srv.logins.get())
        assertTrue(e.state.value.server != null)
        assertEquals("données mobiles", e.state.value.portMapping)
        val before = box.requests.get()
        e.reconfigure(e.options.copy(portMapping = true, noMappingReason = null))
        waitFor(what = "ports rouverts") { box.requests.get() > before && e.state.value.portMapping?.startsWith("Ports ouverts") == true }
        assertEquals(1, srv.logins.get())
    }

    /** Review of lot 1: an empty address list (unknown network) cuts nothing. */
    @Test fun unknownAddressesCutNothing() {
        val lan = lanAddress()
        assumeTrue("pas d'adresse réseau autre que la boucle locale", lan != null)
        val srv = FakeEd2kServer("A", bind = lan!!).also { closers += it }
        val e = engine(serverList(srv, host = lan.hostAddress), mapping = false, gateway = { null }, live = { emptySet() })
        e.start()
        waitFor(what = "connexion") { e.state.value.server != null }
        e.networkChanged()
        Thread.sleep(1_500)
        assertEquals(1, srv.logins.get())
        assertEquals(0, e.networkChanges)
    }

    /** Review of lot 1 (anti-ban): a flapping network logs in to the same server again once a minute at most. */
    @Test fun flappingNetworkDoesNotHammerTheServer() {
        val lan = lanAddress()
        assumeTrue("pas d'adresse réseau autre que la boucle locale", lan != null)
        val srv = FakeEd2kServer("A", bind = lan!!).also { closers += it }
        val gone = AtomicBoolean(false)
        val e = engine(serverList(srv, host = lan.hostAddress), mapping = false, gateway = { null },
            live = { if (gone.get()) setOf(InetAddress.getLoopbackAddress()) else Ed2kEngine.interfaceAddresses() },)
        e.start()
        waitFor(what = "connexion") { e.state.value.server != null }
        gone.set(true)
        e.networkChanged()
        waitFor(what = "1re reprise") { srv.logins.get() == 2 && newLinkShown(e) }
        e.networkChanged()
        Thread.sleep(3_000)
        assertEquals("pas de 3e connexion dans la minute", 2, srv.logins.get())
        assertEquals(0, serverListOf(e).get("${lan.hostAddress}:${srv.port}")!!.fails)
    }

    /** Review of lot 1: same router address but a new local address (DHCP, or another box): ports mapped again. */
    @Test fun newLocalAddressMapsAgain() {
        val box = FakeBox(InetAddress.getLoopbackAddress(), delayMs = 50).also { closers += it }
        val srv = FakeEd2kServer("A").also { closers += it }
        val local = java.util.concurrent.atomic.AtomicReference(InetAddress.getByName("10.0.0.5"))
        val e = engine(serverList(srv), mapping = true, gateway = { InetAddress.getLoopbackAddress() },
            live = { setOf(local.get(), InetAddress.getLoopbackAddress()) },)
        e.mapper = PortMapper(gateway = { InetAddress.getLoopbackAddress() }, natPort = box.port, ssdpTarget = silentUdp())
        e.start()
        waitFor(what = "ports ouverts") { e.state.value.portMapping?.startsWith("Ports ouverts") == true }
        val before = box.requests.get()
        e.networkChanged() // same box, same address: nothing to redo
        Thread.sleep(800)
        assertEquals(before, box.requests.get())
        local.set(InetAddress.getByName("10.0.0.6"))
        e.networkChanged()
        waitFor(what = "ports rouverts pour la nouvelle adresse") { box.requests.get() >= before + 2 }
        assertEquals(1, srv.logins.get()) // the server link (loopback) was never cut
    }

    /** CX-9: the box's method is kept in a file across starts. */
    @Test fun boxMemoryOutlivesTheEngine() {
        val f = File(root, "box.tsv")
        MethodMemory.InFile(f).put("192.168.1.1|wlan0", fr.lillite.partage.core.net.MapMethod.UPNP)
        assertEquals(fr.lillite.partage.core.net.MapMethod.UPNP, MethodMemory.InFile(f).get("192.168.1.1|wlan0"))
    }

    // ---- Lot 2, for the « eMule prêt à l'emploi » screen: structured port state and its two buttons ----

    @Test fun portStatusAndRetryButton() {
        val box = FakeBox(InetAddress.getLoopbackAddress(), delayMs = 50).also { closers += it }
        val srv = FakeEd2kServer("A").also { closers += it }
        val e = engine(serverList(srv), mapping = true, gateway = { InetAddress.getLoopbackAddress() })
        e.mapper = PortMapper(gateway = { InetAddress.getLoopbackAddress() }, natPort = box.port, ssdpTarget = silentUdp())
        assertEquals(PortStatus.UNKNOWN, e.state.value.portStatus)
        e.start()
        waitFor(what = "ports ouverts") { e.state.value.portStatus == PortStatus.OPEN }
        assertEquals(listOf(fr.lillite.partage.core.net.MapMethod.PCP), e.state.value.portMethods)
        waitFor(what = "connexion") { e.state.value.server != null }
        val before = box.requests.get()
        assertTrue(e.retryPortMapping())
        waitFor(what = "ports rouverts") { box.requests.get() > before && e.state.value.portStatus == PortStatus.OPEN }
        assertEquals("aucune reconnexion pour une ID déjà haute", 1, srv.logins.get())
        e.reconfigure(e.options.copy(portMapping = false, noMappingReason = "données mobiles"))
        waitFor(what = "état coupé") { e.state.value.portStatus == PortStatus.OFF }
        assertFalse("rien à réessayer, réglage coupé", e.retryPortMapping())
    }

    @Test fun reconnectButtonKeepsTheTwoMinuteRule() {
        val srv = FakeEd2kServer("A").also { closers += it }
        val e = engine(serverList(srv), mapping = false, gateway = { null })
        e.start()
        waitFor(what = "connexion") { e.state.value.server != null }
        val wait = e.reconnectServer()
        assertTrue("trop tôt : délai restant renvoyé ($wait ms)", wait in 1..Ed2kServers.RETRY_DELAY)
        Thread.sleep(1_000)
        assertEquals("aucune nouvelle connexion", 1, srv.logins.get())
        // with no server at all, the button simply connects
        e.disconnectServers()
        waitFor(what = "déconnecté") { e.state.value.server == null }
        // EM-14: the automatic repair must leave a by-hand disconnection alone
        assertTrue("déconnexion à la main non signalée", e.serversStoppedByUser)
        assertEquals(0L, e.reconnectServer())
        waitFor(what = "reconnecté") { e.state.value.server != null }
        assertFalse("le bouton « Reconnecter » rend la main à la connexion automatique", e.serversStoppedByUser)
    }

    /**
     * Ticket #202: a primary link opened again on the same server while the previous one is still
     * open (the server picked twice, or the button and the automatic reconnection at the same time)
     * closes that previous link: its close must never be taken for a failure of the new link, which
     * would leave eMule without a server for 2 minutes.
     */
    @Test fun sameServerOpenedTwiceStaysConnected() {
        val srv = FakeEd2kServer("A").also { closers += it }
        val list = serverList(srv)
        val e = engine(list, mapping = false, gateway = { null })
        e.start()
        waitFor(what = "connexion") { e.state.value.server != null }
        val a = list.candidates().first()
        e.connect(a)
        e.connect(a)
        waitFor(what = "nouvelle connexion") { srv.logins.get() >= 2 }
        waitFor(what = "reconnecté au même serveur") { e.state.value.server != null }
        Thread.sleep(2_000)
        assertTrue("toujours connecté après la fermeture des anciens liens\n" + journal(), e.state.value.server != null)
    }

    /**
     * Ticket #202: the button runs on another thread than the engine loop, which also connects
     * (tick, ports opened). Calls at the same time open the server once, and it stays connected.
     */
    @Test fun reconnectionsAtTheSameTimeOpenTheServerOnce() {
        val srv = FakeEd2kServer("A").also { closers += it }
        val e = engine(serverList(srv), mapping = false, gateway = { null })
        e.start()
        waitFor(what = "connexion") { e.state.value.server != null }
        e.disconnectServers()
        waitFor(what = "déconnecté") { e.state.value.server == null }
        val go = java.util.concurrent.CountDownLatch(1)
        val pressers = List(8) { Thread { go.await(); e.reconnectServer() }.apply { start() } }
        go.countDown()
        pressers.forEach { it.join(10_000) }
        waitFor(what = "reconnecté") { e.state.value.server != null }
        Thread.sleep(2_000)
        assertEquals("une seule nouvelle connexion", 2, srv.logins.get())
        assertTrue("toujours connecté", e.state.value.server != null)
    }

    /**
     * Coupures « Serveur eMule perdu » (26 déc.): a server link that drops and comes back by itself
     * says nothing; a server still lost after the wait is told once.
     */
    @Test fun serverLostIsToldOnlyWhenItLasts() {
        val srv = FakeEd2kServer("A").also { closers += it }
        val list = serverList(srv)
        val e = engine(list, mapping = false, gateway = { null })
        e.serverLostGraceMs = 3_000
        val got = java.util.concurrent.CopyOnWriteArrayList<Ed2kEvent>()
        val watch = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch { e.events.collect { got += it } }
        try {
            e.start()
            waitFor(what = "connexion") { e.state.value.server != null }
            // the same server picked again: its link closes and opens at once
            e.connect(list.candidates().first())
            waitFor(what = "reconnecté") { srv.logins.get() >= 2 && e.state.value.server != null }
            Thread.sleep(4_000)
            assertTrue("coupure brève réparée seule : rien à dire ($got)", got.none { it is Ed2kEvent.ServerLost })
            // the only server goes away for good
            srv.close()
            waitFor(what = "serveur perdu") { e.state.value.server == null }
            waitFor(15_000, "perte durable signalée") { got.any { it is Ed2kEvent.ServerLost } }
            Thread.sleep(2_000)
            assertEquals("signalée une fois", 1, got.count { it is Ed2kEvent.ServerLost })
        } finally { watch.cancel() }
    }

    /** CX-31: a method turned off is never asked; the lease asked is the setting, applied without a restart. */
    @Test fun methodsAndLeaseFollowTheSettings() {
        val box = FakeBox(InetAddress.getLoopbackAddress(), delayMs = 20).also { closers += it }
        val srv = FakeEd2kServer("A").also { closers += it }
        val e = engine(serverList(srv), mapping = true, gateway = { InetAddress.getLoopbackAddress() })
        e.mapper = PortMapper(gateway = { InetAddress.getLoopbackAddress() }, natPort = box.port, ssdpTarget = silentUdp(), methods = { e.options.mapMethods })
        e.reconfigure(e.options.copy(portLeaseSeconds = 1_800))
        e.start()
        waitFor(what = "ports ouverts") { e.state.value.portStatus == PortStatus.OPEN }
        assertEquals("bail demandé = réglage", 1_800L, box.lastLease.get())
        e.reconfigure(e.options.copy(portLeaseSeconds = 3_600))
        waitFor(what = "nouveau bail demandé") { box.lastLease.get() == 3_600L && e.state.value.portStatus == PortStatus.OPEN }
        // PCP off: the box (PCP only) is never asked again, the ports stay closed
        e.reconfigure(e.options.copy(mapMethods = setOf(fr.lillite.partage.core.net.MapMethod.NAT_PMP, fr.lillite.partage.core.net.MapMethod.UPNP)))
        waitFor(what = "ports fermés sans PCP") { e.state.value.portStatus == PortStatus.CLOSED || e.state.value.portStatus == PortStatus.PARTIAL }
        val pcpBefore = box.lastLease.get()
        Thread.sleep(1_000)
        assertEquals("aucune demande PCP de plus", pcpBefore, box.lastLease.get())
    }

    /** CX-32: a box that restarts (its epoch goes back, announced on 5350) gets every port again in under 2 s. */
    @Test fun restartedBoxGetsItsPortsBack() {
        val box = FakeBox(InetAddress.getLoopbackAddress(), delayMs = 20).also { closers += it }
        box.setEpoch(50_000)
        val srv = FakeEd2kServer("A").also { closers += it }
        val e = engine(serverList(srv), mapping = true, gateway = { InetAddress.getLoopbackAddress() })
        e.mapper = PortMapper(gateway = { InetAddress.getLoopbackAddress() }, natPort = box.port, ssdpTarget = silentUdp())
        e.announcePort = DatagramSocket(0).use { it.localPort }
        e.start()
        waitFor(what = "ports ouverts") { e.state.value.portStatus == PortStatus.OPEN }
        Thread.sleep(300) // the listener is up
        val before = box.requests.get()
        box.setEpoch(3)
        val announce = ByteBuffer.allocate(24).put(2).put(0x80.toByte()).put(0).put(0).putInt(0).putInt(3).put(ByteArray(12)).array()
        val t0 = System.currentTimeMillis()
        DatagramSocket(0, InetAddress.getLoopbackAddress()).use { it.send(DatagramPacket(announce, announce.size, InetSocketAddress(InetAddress.getLoopbackAddress(), e.announcePort))) }
        waitFor(ms = 2_000, what = "ports rouverts après le redémarrage de la box") { box.requests.get() >= before + 2 }
        val reopened = System.currentTimeMillis() - t0
        println("Mesure CX-32 : ports rouverts $reopened ms après l'annonce du redémarrage de la box")
        fr.lillite.partage.core.MeasureLog.note("cx_box_redemarree_ms" to reopened)
        assertTrue(reopened < 2_000)
        waitFor(what = "ports ouverts de nouveau") { e.state.value.portStatus == PortStatus.OPEN }
    }

    /** CX-33: at the check, a box that lost its state (epoch gone back) gets the ports again; nothing more when all is well. */
    @Test fun checkFindsLostPorts() {
        val box = FakeBox(InetAddress.getLoopbackAddress(), delayMs = 20).also { closers += it }
        box.setEpoch(50_000)
        val srv = FakeEd2kServer("A").also { closers += it }
        val e = engine(serverList(srv), mapping = true, gateway = { InetAddress.getLoopbackAddress() })
        e.mapper = PortMapper(gateway = { InetAddress.getLoopbackAddress() }, natPort = box.port, ssdpTarget = silentUdp())
        e.announcePort = DatagramSocket(0).use { it.localPort }
        e.start()
        waitFor(what = "ports ouverts") { e.state.value.portStatus == PortStatus.OPEN }
        val lease = box.lastLease.get()
        box.lastLease.set(-1)
        // all well: the check asks the epoch only, no port is asked again
        e.checkPortsNowForTest()
        Thread.sleep(4_000)
        assertEquals("aucune nouvelle demande de port", -1L, box.lastLease.get())
        box.setEpoch(4)
        e.checkPortsNowForTest()
        waitFor(ms = 6_000, what = "ports rouverts après la vérification") { box.lastLease.get() == lease }
    }

    /** CX-35: a box silent at first (Wi-Fi just up) opens the ports on a later try, without any touch. */
    @Test fun silentBoxIsTriedAgain() {
        assertEquals(listOf(5_000L, 30_000L, 120_000L, 600_000L, 1_800_000L), Ed2kEngine.PORT_RETRY_DELAYS_MS.toList())
        val box = FakeBox(InetAddress.getLoopbackAddress(), delayMs = 20).also { closers += it }
        val srv = FakeEd2kServer("A").also { closers += it }
        val e = engine(serverList(srv), mapping = true, gateway = { InetAddress.getLoopbackAddress() })
        e.mapper = PortMapper(gateway = { InetAddress.getLoopbackAddress() }, natPort = box.port, ssdpTarget = silentUdp())
        e.portRetryDelaysMs = longArrayOf(200, 200, 200)
        // silent through the first try and the second (each waits for PCP, NAT-PMP and UPnP)
        box.silentUntil.set(System.currentTimeMillis() + 9_000)
        e.start()
        waitFor(ms = 9_000, what = "premier échec, nouvel essai annoncé") { e.state.value.portMapping.orEmpty().contains("nouvel essai") }
        assertTrue(e.state.value.portStatus != PortStatus.OPEN)
        waitFor(ms = 40_000, what = "ports ouverts sans geste") { e.state.value.portStatus == PortStatus.OPEN }
        val after = box.requests.get()
        Thread.sleep(2_000)
        assertEquals("plus d'essai une fois tout ouvert", after, box.requests.get())
    }

    /**
     * CX-36: the box gives another public TCP port (14662 for the local one): eMule announces it at
     * the first login (high ID, one login), in its state, and the port test asks for it.
     */
    @Test fun publicPortIsAnnounced() {
        val box = FakeBox(InetAddress.getLoopbackAddress(), delayMs = 300).also { closers += it }
        box.tcpPublic.set(14662)
        val srv = FakeEd2kServer("A").also { closers += it }
        val e = engine(serverList(srv), mapping = true, gateway = { InetAddress.getLoopbackAddress() })
        e.mapper = PortMapper(gateway = { InetAddress.getLoopbackAddress() }, natPort = box.port, ssdpTarget = silentUdp())
        val local = e.currentOptions.tcpPort
        e.start()
        waitFor(what = "connexion avec l'ID haute") { e.state.value.server?.highId == true }
        assertEquals(14662, e.advertisedTcpPort())
        assertEquals("le serveur reçoit le port public dès la 1re connexion", listOf(14662), srv.loginPorts)
        waitFor(what = "port public dans l'état") { e.state.value.externalTcpPort == 14662 }
        assertEquals("le port local reste celui d'écoute", local, e.state.value.ports.tcp)
        assertEquals(local, e.runningTcpPort)
    }

    /**
     * CX-36: the public port changes while logged in (the box restarted and gave another one): one
     * new login with it, after the 2-minute anti-ban wait, never a second one, and never one with
     * the local port while the box is asked again.
     */
    @Test fun publicPortChangeLogsInAgain() {
        val box = FakeBox(InetAddress.getLoopbackAddress(), delayMs = 400).also { closers += it }
        box.setEpoch(50_000)
        box.tcpPublic.set(14662)
        val srv = FakeEd2kServer("A").also { closers += it }
        val ahead = java.util.concurrent.atomic.AtomicLong(0)
        val e = Ed2kEngine(
            File(root, "data"), File(root, "dl"), serverList = serverList(srv), bundledNodes = { null },
            options = Ed2kOptions(tcpPort = ServerSocket(0).use { it.localPort }, kad = false, portMapping = true),
            serverPolicy = { ServerPolicy(secondary = 0, udpSources = false) },
            gateway = { InetAddress.getLoopbackAddress() }, serverClock = { System.currentTimeMillis() + ahead.get() },
        ).also { engine = it }
        e.mapper = PortMapper(gateway = { InetAddress.getLoopbackAddress() }, natPort = box.port, ssdpTarget = silentUdp())
        e.announcePort = DatagramSocket(0).use { it.localPort }
        val local = e.currentOptions.tcpPort
        e.start()
        waitFor(what = "connexion") { e.state.value.server?.highId == true }
        Thread.sleep(300) // the listener is up
        assertEquals(listOf(14662), srv.loginPorts.toList())
        assertTrue(local != 14662)
        // the box restarts and now gives 24662: announced at once on 5350
        box.tcpPublic.set(24662)
        box.setEpoch(3)
        val announce = ByteBuffer.allocate(24).put(2).put(0x80.toByte()).put(0).put(0).putInt(0).putInt(3).put(ByteArray(12)).array()
        DatagramSocket(0, InetAddress.getLoopbackAddress()).use { it.send(DatagramPacket(announce, announce.size, InetSocketAddress(InetAddress.getLoopbackAddress(), e.announcePort))) }
        waitFor(what = "nouveau port public") { e.advertisedTcpPort() == 24662 }
        Thread.sleep(1_500)
        assertEquals("pas de reconnexion avant 2 min (anti-ban)", 1, srv.logins.get())
        ahead.set(Ed2kServers.RETRY_DELAY + 1_000)
        waitFor(what = "nouvelle connexion avec le port public") { srv.loginPorts.lastOrNull() == 24662 }
        waitFor(what = "ID haute de nouveau") { e.state.value.server?.highId == true }
        Thread.sleep(2_000)
        assertEquals("une seule nouvelle connexion, jamais avec le port local", listOf(14662, 24662), srv.loginPorts.toList())
    }
}
