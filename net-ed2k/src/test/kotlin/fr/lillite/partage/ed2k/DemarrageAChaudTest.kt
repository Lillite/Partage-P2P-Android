package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import org.dkf.jed2k.DhtInitialData
import org.dkf.jed2k.Utils
import org.dkf.jed2k.kad.NodeEntry
import org.dkf.jed2k.protocol.Container
import org.dkf.jed2k.protocol.Endpoint
import org.dkf.jed2k.protocol.Hash
import org.dkf.jed2k.protocol.kad.KadEndpoint
import org.dkf.jed2k.protocol.kad.KadEntry
import org.dkf.jed2k.protocol.kad.KadId
import org.dkf.jed2k.protocol.kad.KadNodesDat
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Warm start of eMule (cahier CX, lot 2): Kad state written atomically (CX-12), Kad joined when
 * every saved contact is dead (CX-13), last high-ID server first (CX-14). Measured tests print
 * « Mesure CX-n » lines for the CI log.
 */
class DemarrageAChaudTest {
    private val root: File = Files.createTempDirectory("cxchaud").toFile()
    private val closers = CopyOnWriteArrayList<AutoCloseable>()
    private val engines = CopyOnWriteArrayList<Ed2kEngine>()

    @After fun tearDown() {
        engines.forEach { runCatching { it.close() } }
        closers.forEach { runCatching { it.close() } }
        root.deleteTree()
    }

    private fun waitFor(ms: Long = 20_000, what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond()) {
            if (System.currentTimeMillis() > end) throw AssertionError("délai dépassé : $what")
            Thread.sleep(50)
        }
    }

    private fun freeTcp() = ServerSocket(0).use { it.localPort }
    private fun freeUdp() = DatagramSocket(0).use { it.localPort }

    private fun engine(
        dir: String, kad: Boolean = false, kadPort: Int = 0, list: ServerList? = null,
        nodes: ByteArray? = null,
    ) = Ed2kEngine(
        File(root, "$dir/data"), File(root, "$dir/dl"),
        serverList = list ?: ServerList(File(root, "$dir/data/server.met"), { emptyList() }),
        bundledNodes = { nodes },
        options = Ed2kOptions(tcpPort = freeTcp(), kad = kad, kadPort = kadPort, kadLan = true, portMapping = false),
        serverPolicy = { ServerPolicy(secondary = 0, udpSources = false) },
        // no nodes.dat from the internet: only the contacts the test gives (CI has a network, the real Kad would answer)
        kadConfig = { KadConfig(nodesUrls = emptyList()) },
    ).also { engines += it }

    // ---- CX-12 ----

    /** A kill while kad.state was being written: the next start keeps its Kad id and contacts. */
    @Test fun kadStateSurvivesAKillDuringTheWrite() {
        val e = engine("a", kad = true, kadPort = freeUdp())
        e.start()
        waitFor(what = "Kad démarré") { e.kadDetails() != null }
        val id = e.kadDetails()!!.kadId
        e.saveKadNow()
        val state = File(root, "a/data/kad.state")
        val whole = state.readBytes()
        assertTrue("état Kad écrit", whole.isNotEmpty())
        // the next write is cut in the middle, as a kill by Android would
        e.kadWriteCut = { throw java.io.IOException("arrêt brutal simulé") }
        runCatching { e.saveKadNow() }
        assertTrue("kad.state intact après l'écriture coupée", whole.contentEquals(state.readBytes()))
        assertEquals("aucun morceau laissé", listOf("kad.state"), state.parentFile.list()!!.filter { it.startsWith("kad.state") })
        e.kadWriteCut = null
        e.close(); engines.remove(e)

        val again = engine("a", kad = true, kadPort = freeUdp())
        again.start()
        waitFor(what = "Kad redémarré") { again.kadDetails() != null }
        assertEquals("même identifiant Kad après l'arrêt brutal", id, again.kadDetails()!!.kadId)
        again.close(); engines.remove(again)

        // the « avant »: the old plain write left kad.state itself cut, and the id was lost
        state.writeBytes(whole.copyOf(whole.size / 2))
        val cut = engine("a", kad = true, kadPort = freeUdp())
        cut.start()
        waitFor(what = "Kad sur fichier coupé") { cut.kadDetails() != null }
        assertNotEquals("avant : fichier coupé = nouvel identifiant", id, cut.kadDetails()!!.kadId)
        println("Mesure CX-12 : identifiant Kad gardé après un arrêt brutal pendant l'écriture (avant : perdu)")
    }

    // ---- CX-13 ----

    /** nodes.dat (version 1) holding one contact, [ip]:[udp]. */
    private fun nodesDat(id: String, ip: String, udp: Int, tcp: Int): ByteArray {
        val n = KadNodesDat()
        n.contacts.add(KadEntry(KadId(Hash.fromString(id)), KadEndpoint(Utils.string2Ip(ip), udp, tcp), 8.toByte()))
        // bytesCount() leaves out the version header: room for it, then only what was written
        val buf = ByteBuffer.allocate(n.bytesCount() + 64).order(ByteOrder.LITTLE_ENDIAN)
        n.put(buf)
        val bytes = buf.array().copyOf(buf.position())
        // round trip: the file says what we meant
        val back = KadNodesDat().apply { get(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)) }
        assertEquals(Endpoint.fromString(ip, udp), back.contacts.single().kadEndpoint.endpoint)
        return bytes
    }

    /** kad.state whose 40 contacts are all dead (closed local ports). */
    private fun deadState(file: File, ip: String) {
        val entries = Container.makeInt(NodeEntry::class.java)
        repeat(40) { i ->
            entries.add(NodeEntry(KadId(Hash.random(false)), Endpoint.fromString(ip, freeUdp()), true, 4662 + i, 8.toByte()))
        }
        val d = DhtInitialData()
        d.target = KadId(Hash.random(false))
        d.entries = entries
        val buf = ByteBuffer.allocate(d.bytesCount()).order(ByteOrder.LITTLE_ENDIAN)
        d.put(buf)
        file.parentFile.mkdirs()
        file.writeBytes(buf.array())
    }

    /** A private address of this machine Kad accepts as a contact (loopback is refused as a bogon). */
    private fun kadLanAddress(): InetAddress? = java.net.NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback }.flatMap { it.inetAddresses.toList() }
        .filterIsInstance<java.net.Inet4Address>()
        .firstOrNull { a -> Utils.string2Ip(a.hostAddress).let { !org.dkf.jed2k.kad.KadGuard.isBogon(it) && org.dkf.jed2k.kad.KadGuard.isLan(it) } }

    /** Every saved contact is dead: Kad is joined through nodes.dat all the same, in seconds. */
    @Test fun deadSavedContactsStillJoinKad() {
        val lan = kadLanAddress()
        org.junit.Assume.assumeTrue("pas d'adresse privée acceptée par Kad sur cette machine", lan != null)
        val seedPort = freeUdp()
        val seed = engine("graine", kad = true, kadPort = seedPort)
        seed.start()
        waitFor(what = "Kad de la graine") { seed.kadDetails() != null }
        val seedId = seed.kadDetails()!!.kadId
        deadState(File(root, "b/data/kad.state"), lan!!.hostAddress)
        val b = engine("b", kad = true, kadPort = freeUdp(), nodes = nodesDat(seedId, lan.hostAddress, seedPort, 4662))
        val t0 = System.currentTimeMillis()
        b.start()
        waitFor(ms = 60_000, what = "Kad rejoint malgré des contacts morts") { (b.kadDetails()?.contacts ?: 0) > 0 }
        val ms = System.currentTimeMillis() - t0
        println("Mesure CX-13 : Kad rejoint en $ms ms avec 40 contacts enregistrés morts")
        fr.lillite.partage.core.MeasureLog.note("cx_kad_contacts_morts_ms" to ms)
        assertTrue("Kad rejoint en moins de 30 s ($ms ms)", ms < 30_000)
    }

    /** The 20 s fallback itself: saved contacts all silent, the nodes.dat contacts are added once. */
    @Test fun silentKadGetsNodesDatAfter20s() {
        val asked = java.util.concurrent.atomic.AtomicInteger()
        deadState(File(root, "f/data/kad.state"), "10.255.255.1")
        val e = Ed2kEngine(
            File(root, "f/data"), File(root, "f/dl"), serverList = ServerList(File(root, "f/data/server.met"), { emptyList() }),
            bundledNodes = { asked.incrementAndGet(); null },
            options = Ed2kOptions(tcpPort = freeTcp(), kad = true, kadPort = freeUdp(), kadLan = true, portMapping = false),
            serverPolicy = { ServerPolicy(secondary = 0, udpSources = false) },
            // hermetic: a nodes.dat fetched from the internet would fill the table and stop the fallback
            kadConfig = { KadConfig(nodesUrls = emptyList()) },
        ).also { engines += it }
        e.start()
        Thread.sleep(15_000)
        assertEquals("pas encore à 15 s", 0, e.kadFallbacks)
        val before = asked.get() // the start itself may already have asked once
        waitFor(ms = 15_000, what = "repli Kad à 20 s") { e.kadFallbacks == 1 }
        assertTrue("nodes.dat de l'appli demandé de nouveau à 20 s", asked.get() > before)
        Thread.sleep(2_000)
        assertEquals("une seule fois", 1, e.kadFallbacks)
    }

    // ---- CX-14 ----

    private fun twoServers(slow: FakeEd2kServer, good: FakeEd2kServer, dir: String, goodPriority: ServerPriority = ServerPriority.HIGH): ServerList {
        val list = ServerList(File(root, "$dir/data/server.met"), { emptyList() })
        list.load()
        list.add(ServerEntry("Serveur ${slow.name}", "127.0.0.1", slow.port, priority = ServerPriority.HIGH, users = 1000))
        list.add(ServerEntry("Serveur ${good.name}", "127.0.0.1", good.port, priority = goodPriority, users = 10))
        return list
    }

    /** A server that accepts the connection and never answers the login (a full or dying server). */
    private fun mute(): ServerSocket {
        val s = ServerSocket(0, 10, InetAddress.getLoopbackAddress()); closers += s
        kotlin.concurrent.thread(isDaemon = true) { while (!s.isClosed) runCatching { s.accept().also { c -> closers += c } } }
        return s
    }

    @Test fun lastHighIdServerGoesFirst() {
        // before: the usual order tries the busiest server first, which never answers
        val silent = mute()
        fun run(dir: String, remember: Boolean): Pair<Long, String> {
            val good = FakeEd2kServer("B").also { closers += it }
            val list = ServerList(File(root, "$dir/data/server.met"), { emptyList() }).apply { load() }
            list.add(ServerEntry("Serveur muet", "127.0.0.1", silent.localPort, priority = ServerPriority.HIGH, users = 1000))
            list.add(ServerEntry("Serveur B", "127.0.0.1", good.port, priority = ServerPriority.HIGH, users = 10))
            if (remember) File(root, "$dir/data/dernier-serveur-id-haute").writeText("127.0.0.1:${good.port}\t${System.currentTimeMillis()}")
            val e = engine(dir, list = list)
            val t0 = System.currentTimeMillis()
            e.start()
            waitFor(ms = 60_000, what = "première connexion") { e.state.value.server?.highId == true }
            val ms = System.currentTimeMillis() - t0
            val name = e.state.value.server!!.server.name
            e.close()
            return ms to name
        }
        val (before, _) = run("avant", remember = false)
        val (after, name) = run("apres", remember = true)
        println("Mesure CX-14 : 1re connexion serveur avant $before ms (serveur muet essayé d'abord), après $after ms")
        fr.lillite.partage.core.MeasureLog.note("cx_serveur_premier_ms" to after)
        assertEquals("Serveur B", name)
        assertTrue("après : tout de suite ($after ms)", after < 5_000)
        assertTrue("avant : le serveur muet coûtait son délai ($before ms)", before > after + 5_000)
    }

    @Test fun highIdServerIsRemembered() {
        val srv = FakeEd2kServer("A").also { closers += it }
        val list = ServerList(File(root, "m/data/server.met"), { emptyList() }).apply { load() }
        list.add(ServerEntry("Serveur A", "127.0.0.1", srv.port, priority = ServerPriority.HIGH))
        val e = engine("m", list = list)
        e.start()
        waitFor(what = "ID haute") { e.state.value.server?.highId == true }
        val f = File(root, "m/data/dernier-serveur-id-haute")
        waitFor(what = "serveur mémorisé") { f.isFile }
        assertTrue(f.readText().startsWith("127.0.0.1:${srv.port}\t"))
    }

    /** The user's priorities win: a remembered server of lower priority waits its turn. */
    @Test fun userPriorityStillWins() {
        val a = FakeEd2kServer("A").also { closers += it }
        val b = FakeEd2kServer("B").also { closers += it }
        val list = twoServers(a, b, "p", goodPriority = ServerPriority.LOW)
        File(root, "p/data/dernier-serveur-id-haute").writeText("127.0.0.1:${b.port}\t${System.currentTimeMillis()}")
        val e = engine("p", list = list)
        e.start()
        waitFor(what = "connexion") { e.state.value.server != null }
        assertEquals("Serveur A", e.state.value.server!!.server.name)
        assertEquals(0, b.logins.get())
    }

    /** A memory older than a week is ignored. */
    @Test fun oldMemoryIsIgnored() {
        val a = FakeEd2kServer("A").also { closers += it }
        val b = FakeEd2kServer("B").also { closers += it }
        val list = twoServers(a, b, "o")
        File(root, "o/data/dernier-serveur-id-haute").writeText("127.0.0.1:${b.port}\t${System.currentTimeMillis() - 8 * 24 * 3_600_000L}")
        val e = engine("o", list = list)
        e.start()
        waitFor(what = "connexion") { e.state.value.server != null }
        assertNotNull(e.state.value.server)
        assertEquals("Serveur A", e.state.value.server!!.server.name)
    }
}
