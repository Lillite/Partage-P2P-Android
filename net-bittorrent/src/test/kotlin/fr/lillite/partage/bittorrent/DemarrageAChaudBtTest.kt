package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Files
import kotlin.random.Random

/**
 * Warm start of BitTorrent (cahier CX, lot 2): the « 0 » port drawn once then kept (CX-11), the
 * active downloads restored before the shares (CX-16), the DHT table saved early (CX-17).
 */
class DemarrageAChaudBtTest {
    private fun options(port: Int = 0, random: Boolean = false, limit: Int = 0) = BtSettings(
        listenPort = port, randomPortOnStart = random, dht = false, lsd = false, upnp = false, natpmp = false,
        addFallbackTrackers = false, addWebTorrentTrackers = false, downloadLimit = limit,
    )

    private fun waitFor(seconds: Int, what: String = "", condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < end) {
            if (runCatching(condition).getOrDefault(false)) return
            Thread.sleep(50)
        }
        error("Délai dépassé ($seconds s) $what")
    }

    /** Takes [port] in TCP and UDP, as another app would, or null when it is not free. */
    private fun takePort(port: Int): Triple<Int, ServerSocket, DatagramSocket>? {
        val tcp = runCatching { ServerSocket().apply { reuseAddress = false; bind(InetSocketAddress("0.0.0.0", port)) } }.getOrNull()
            ?: return null
        val udp = runCatching { DatagramSocket(InetSocketAddress("0.0.0.0", port)) }.getOrNull()
        if (udp == null) tcp.close()
        return udp?.let { Triple(port, tcp, it) }
    }

    // ---- CX-11 ----

    @Test fun randomPortIsDrawnOnceThenKept() {
        val root = Files.createTempDirectory("port").toFile()
        try {
            val ports = (1..3).map {
                val e = TorrentEngine(File(root, "data"), File(root, "dl"), options())
                try { e.start(); e.listenPort } finally { e.close() }
            }
            println("Mesure CX-11 : ports sur 3 démarrages avec « 0 » : $ports")
            assertTrue(ports.first() in RANDOM_PORT_FIRST..RANDOM_PORT_LAST)
            assertEquals("même port à chaque démarrage", 1, ports.toSet().size)
            assertEquals(ports.first().toString(), File(root, "data/port-ecoute").readText())
        } finally { root.deleteTree() }
    }

    // ---- CX-60 ----

    /** A port set from outside (the VPN's) and then given back: BitTorrent listens on its own kept port again, without a restart. */
    @Test fun cx60PortGivenBackReturnsToTheKeptPort() {
        val root = Files.createTempDirectory("port60").toFile()
        try {
            val e = TorrentEngine(File(root, "data"), File(root, "dl"), options())
            try {
                e.start()
                val own = e.listenPort
                val vpn = (RANDOM_PORT_FIRST..RANDOM_PORT_LAST).first { it != own && fr.lillite.partage.core.net.PortDraw.free(it) }
                e.apply(options(port = vpn))
                assertEquals(vpn, e.listenPort)
                waitFor(10, "écoute sur le port du VPN") { e.listenPort() == vpn }
                e.apply(options())
                assertEquals(own, e.listenPort)
                waitFor(10, "retour au port gardé") { e.listenPort() == own }
                assertEquals("le port gardé ne change pas", own.toString(), File(root, "data/port-ecoute").readText())
                // a late « listen succeeded » for the VPN's port is not a fallback of ours
                assertFalse("port du VPN repris pour un repli de libtorrent", e.adoptsListenPort(vpn))
                // libtorrent's fallback next to the VPN's port, when it is not also next to ours
                if (vpn + 1 - own !in 0..10) assertFalse("repli sur le port suivant celui du VPN", e.adoptsListenPort(vpn + 1))
                (own + 1..minOf(own + 10, RANDOM_PORT_LAST)).firstOrNull { it != vpn }?.let {
                    assertTrue("un vrai repli (port suivant le nôtre) reste adopté", e.adoptsListenPort(it))
                }
            } finally { e.close() }
        } finally { root.deleteTree() }
    }

    /** Ticket #257: the VPN's port typed in the automation, then removed, under the « 0 » setting: our kept port again. */
    @Test fun cx60VpnPortOffReturnsToTheKeptPort() {
        val root = Files.createTempDirectory("port257").toFile()
        try {
            val e = TorrentEngine(File(root, "data"), File(root, "dl"), options())
            try {
                e.start()
                val own = e.listenPort
                val vpn = (RANDOM_PORT_FIRST..RANDOM_PORT_LAST).first { it != own && fr.lillite.partage.core.net.PortDraw.free(it) }
                e.apply(options().copy(automation = BtAutomationSettings(vpnForwardedPort = vpn)))
                waitFor(20, "écoute sur le port du VPN") { e.listenPort() == vpn }
                e.apply(options())
                waitFor(20, "retour au port gardé après le VPN") { e.listenPort() == own }
                assertEquals(own, e.listenPort)
                assertEquals("le port gardé ne change pas", own.toString(), File(root, "data/port-ecoute").readText())
            } finally { e.close() }
        } finally { root.deleteTree() }
    }

    // ---- CX-61 ----

    @Test fun cx61DrawnPortAvoidsTheDynamicRangeAndOtherNetworks() {
        val root = Files.createTempDirectory("port61").toFile()
        try {
            val dynamic = fr.lillite.partage.core.net.PortDraw.dynamic
            // every port of the range but one is another network's: that one is drawn
            val free = (RANDOM_PORT_FIRST..RANDOM_PORT_LAST).first { fr.lillite.partage.core.net.PortDraw.allowed(it) && fr.lillite.partage.core.net.PortDraw.free(it) }
            val e = TorrentEngine(File(root, "data"), File(root, "dl"), options())
            e.otherNetworksPorts = { (RANDOM_PORT_FIRST..RANDOM_PORT_LAST).toSet() - free }
            try {
                e.start()
                assertEquals(free, e.listenPort)
                assertTrue("port ${e.listenPort} dans la plage dynamique $dynamic", e.listenPort !in dynamic)
            } finally { e.close() }
        } finally { root.deleteTree() }
    }

    /** « Port aléatoire à chaque démarrage » keeps its meaning, and a port the user typed stays his. */
    @Test fun otherPortSettingsAreUnchanged() {
        val root = Files.createTempDirectory("port2").toFile()
        try {
            val random = (1..4).map {
                val e = TorrentEngine(File(root, "r/data"), File(root, "r/dl"), options(random = true))
                try { e.start(); e.listenPort } finally { e.close() }
            }
            assertTrue("au hasard à chaque fois : $random", random.toSet().size > 1)
            assertFalse("rien mémorisé", File(root, "r/data/port-ecoute").exists())
            val fixed = TestPorts.free()
            val e = TorrentEngine(File(root, "f/data"), File(root, "f/dl"), options(port = fixed))
            try { e.start(); assertEquals(fixed, e.listenPort) } finally { e.close() }
            assertFalse(File(root, "f/data/port-ecoute").exists())
        } finally { root.deleteTree() }
    }

    /** The kept port is taken by another app: the port libtorrent really got (or a new one) is used and kept. */
    @Test fun busyKeptPortIsReplaced() {
        val root = Files.createTempDirectory("port3").toFile()
        var taken: Triple<Int, ServerSocket, DatagramSocket>? = null
        while (taken == null) taken = takePort((RANDOM_PORT_FIRST..65000).random())
        val (busy, tcp, udp) = taken
        File(root, "data").mkdirs()
        File(root, "data/port-ecoute").writeText(busy.toString())
        val e = TorrentEngine(File(root, "data"), File(root, "dl"), options())
        try {
            e.start()
            waitFor(20, "nouveau port") { e.listenPort != busy }
            val kept = File(root, "data/port-ecoute").readText().toInt()
            assertEquals(e.listenPort, kept)
            assertNotEquals(busy, kept)
        } finally { e.close()
            tcp.close()
            udp.close()
            root.deleteTree() }
    }

    /** A peer that knew our port before the restart finds us again, with no new announce. */
    @Test fun knownPeerReconnectsAfterRestart() = runBlocking {
        val root = Files.createTempDirectory("pair").toFile()
        val payload = Random(5).nextBytes(8 * 1024 * 1024)
        val seedDl = File(root, "seed/dl").apply { mkdirs() }
        File(seedDl, "film.bin").writeBytes(payload)
        val torrent = TorrentBuilder().path(File(seedDl, "film.bin")).generate().entry().bencode()
        var seeder = TorrentEngine(File(root, "seed/data"), seedDl, options())
        val leechDl = File(root, "leech/dl")
        val leecher = TorrentEngine(File(root, "leech/data"), leechDl, options(port = TestPorts.free(), limit = 1024 * 1024))
        try {
            seeder.start(); leecher.start()
            val id = seeder.addTorrentBytes(torrent)
            waitFor(60) { seeder.transfers.value.any { it.id == id && it.progress >= 1f } }
            val port = seeder.listenPort
            leecher.add(Links.parse("magnet:?xt=urn:btih:$id&x.pe=127.0.0.1:$port")!!)
            waitFor(60) { leecher.transfers.value.any { it.id == id && it.progress > 0.1f } }
            seeder.close()
            seeder = TorrentEngine(File(root, "seed/data"), seedDl, options())
            seeder.start()
            assertEquals("même port après le redémarrage", port, seeder.listenPort)
            leecher.apply(options(port = leecher.listenPort))
            waitFor(180, "téléchargement fini par le même pair") { leecher.transfers.value.any { it.id == id && it.progress >= 1f } }
            assertArrayEquals(payload, File(leechDl, "film.bin").readBytes())
        } finally { seeder.close()
            leecher.close()
            root.deleteTree() }
    }

    // ---- CX-16 ----

    @Test fun activeDownloadsAreRestoredFirst() = runBlocking {
        val root = Files.createTempDirectory("ordre").toFile()
        val dl = File(root, "dl").apply { mkdirs() }
        val data = File(root, "data")
        var e = TorrentEngine(data, dl, options())
        try {
            e.start()
            val seeds = (1..6).map { i ->
                File(dl, "partage$i.bin").writeBytes(Random(i).nextBytes(256 * 1024))
                e.addTorrentBytes(TorrentBuilder().path(File(dl, "partage$i.bin")).generate().entry().bencode())
            }
            // the files of these are elsewhere: they stay downloads with nothing yet
            val elsewhere = File(root, "ailleurs").apply { mkdirs() }
            val actives = (1..3).map { i ->
                File(elsewhere, "film$i.bin").writeBytes(Random(90 + i).nextBytes(512 * 1024))
                e.addTorrentBytes(TorrentBuilder().path(File(elsewhere, "film$i.bin")).generate().entry().bencode())
            }
            waitFor(60, "partages vérifiés") { seeds.all { s -> e.transfers.value.any { it.id == s && it.progress >= 1f } } }
            e.stop()
            waitFor(10) { (actives + seeds).all { File(data, "resume/$it.resume").isFile } }
            e.close()
            e = TorrentEngine(data, dl, options())
            e.start()
            println("Mesure CX-16 : ordre de reprise ${e.lastRestoreOrder.map { if (it in actives) "TÉLÉCHARGEMENT" else "partage" }}")
            assertEquals("les 3 téléchargements actifs passent avant les 6 partages", actives.toSet(), e.lastRestoreOrder.take(3).toSet())
            assertEquals(9, e.lastRestoreOrder.size)
        } finally { e.close()
            root.deleteTree() }
    }

    // ---- CX-17 ----

    @Test fun dhtTableIsSavedEarlyOnce() {
        val root = Files.createTempDirectory("dht").toFile()
        val e = TorrentEngine(File(root, "data"), File(root, "dl"), options())
        try {
            e.dhtEarlySaveNodes = 0 // no DHT here: the threshold is reached at once
            val t0 = System.currentTimeMillis()
            e.start()
            waitFor(15, "état enregistré tôt") { File(root, "data/session.state").isFile }
            val ms = System.currentTimeMillis() - t0
            println("Mesure CX-17 : état de session enregistré $ms ms après le démarrage (avant : 5 min)")
            assertTrue(ms < 15_000)
            Thread.sleep(3_000)
            assertEquals("une seule fois par démarrage", 1, e.dhtEarlySaves)
        } finally { e.close()
            root.deleteTree() }
    }

    // ---- CX-5 ----

    /** A network change asks libtorrent to map the ports again on the new box, and the session keeps listening. */
    @Test fun networkChangeMapsThePortsAgain() {
        val root = Files.createTempDirectory("carte").toFile()
        val e = TorrentEngine(File(root, "data"), File(root, "dl"), options().copy(upnp = true, natpmp = true))
        try {
            e.start()
            val port = e.listenPort
            e.networkChanged()
            assertEquals(1, e.reopenedWithMapping)
            assertEquals(port, e.listenPort)
        } finally { e.close()
            root.deleteTree() }
    }

    // ---- CX-39 ----

    /**
     * A restart of the box (seen by the registry of the ports) asks libtorrent to map its ports
     * again at once; the session keeps its sockets and port, and a stopped session is left alone.
     */
    @Test fun boxRestartMapsThePortsAgain() {
        val root = Files.createTempDirectory("redemarrage").toFile()
        val e = TorrentEngine(File(root, "data"), File(root, "dl"), options().copy(upnp = true, natpmp = true))
        try {
            e.remapPorts()
            assertEquals("session arrêtée : rien", 0, e.remappedAfterRestart)
            e.start()
            val port = e.listenPort
            e.remapPorts()
            assertEquals(1, e.remappedAfterRestart)
            assertEquals(port, e.listenPort)
            assertEquals("pas compté comme un changement de réseau", 0, e.reopenedWithMapping)
        } finally { e.close()
            root.deleteTree() }
    }
}
