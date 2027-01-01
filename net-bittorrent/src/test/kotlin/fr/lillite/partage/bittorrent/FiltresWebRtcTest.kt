package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.Links
import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/**
 * RS-48 : filtres d'adresses et de ports face aux pairs WebRTC, entre deux vraies sessions reliées
 * par le tracker WebTorrent local de [FermetureWebRtcTest] (TCP et uTP coupés : le seul chemin est
 * WebRTC).
 */
class FiltresWebRtcTest {
    /**
     * Le filtre d'IP s'applique aux pairs WebRTC (libtorrent 2.1.3, commit amont 4e0cd613). Le
     * seeder annonce d'abord, puis bloque toutes les adresses : l'offre du leecher lui arrive
     * encore par la connexion WebSocket déjà ouverte, mais la connexion WebRTC qui en sort doit
     * être refusée. Le leecher n'obtient donc pas les métadonnées, et le refus vient bien du
     * filtre : le seeder a répondu à l'offre (réponse relayée par le tracker) puis a émis une alerte
     * peer_blocked de raison ip_filter (journal « BitTorrent pairs », passé en détail le temps du test).
     */
    @Test fun unPairWebRtcDUneAdresseBloqueeEstRefuse() {
        val tracker = FermetureWebRtcTest.TrackerWebTorrent()
        val root = Files.createTempDirectory("filtre-rtc").toFile()
        val seedDir = File(root, "seed/dl").apply { mkdirs() }
        val file = File(seedDir, "f.bin").apply { writeBytes(Random(48).nextBytes(1024 * 1024)) }
        val torrent = TorrentBuilder().path(file).addTracker(tracker.url, 0).generate().entry().bencode()
        val seeder = TorrentEngine(File(root, "seed/data"), seedDir, reglages(ipFilterEnabled = true))
        val leecher = TorrentEngine(File(root, "leech/data"), File(root, "leech/dl").apply { mkdirs() }, reglages())
        val pairs = Journal.Category.of(TAG_PAIRS)
        Journal.setLevel(pairs, Journal.Level.DEBUG, 300_000)
        try {
            seeder.start()
            leecher.start()
            val id = runBlocking { seeder.addTorrentBytes(torrent) }
            assertTrue("le seeder n'a pas annoncé au tracker WebTorrent local", waitFor(60) { tracker.annonces >= 1 })
            waitFor(60) { seeder.transfers.value.any { it.id == id && it.progress >= 1f } }
            assertTrue("filtre non posé", seeder.setIpFilter("0.0.0.0/0\n::/0") == 2)
            Thread.sleep(1_000)
            val avant = Journal.ring().lastOrNull()?.seq ?: 0L
            runBlocking { leecher.add(Links.parse("magnet:?xt=urn:btih:$id&tr=${tracker.url}")!!) }
            assertTrue("l'offre du leecher n'a pas atteint le seeder\n" + tracker.releve(), waitFor(30) { tracker.offres >= 1 })
            // une connexion WebRTC acceptée donne les métadonnées (1 Mio, en local) en moins d'une seconde
            val recu = waitFor(20) { leecher.transfers.value.any { it.totalBytes > 0 } }
            assertTrue(
                "le leecher a reçu les métadonnées d'un seeder qui bloque son adresse : filtre d'IP contourné en WebRTC\n" +
                    tracker.releve(),
                !recu,
            )
            assertTrue("le seeder n'a pas répondu à l'offre WebRTC du leecher\n" + tracker.releve(), waitFor(10) { tracker.reponses >= 1 })
            assertTrue(
                "aucune alerte peer_blocked [ip_filter] du seeder : la connexion WebRTC a échoué pour une autre raison\n" + tracker.releve(),
                waitFor(10) { Journal.ring().any { it.seq > avant && it.tag == TAG_PAIRS && it.fields["alerte"] == "peer_blocked" && "[ip_filter]" in it.message } },
            )
        } finally {
            Journal.clearLevel(pairs)
            fermer(seeder)
            fermer(leecher)
            tracker.close()
            root.deleteTree()
        }
    }

    /**
     * Correctif 0016 (amont ca0081dd) : « Ignorer les ports < 1024 » (no_connect_privileged_ports)
     * passe le filtre de ports sur la liste des pairs. Un pair WebRTC n'a pas de port d'écoute (0
     * dans la liste) : libtorrent 2.1.3 le prenait pour un port privilégié, coupait la connexion et
     * effaçait le pair, retrouvé seulement à l'annonce suivante (120 s ici). Le réglage activé en
     * plein transfert ne doit plus couper le pair WebRTC.
     */
    @Test fun ignorerLesPortsPrivilegiesNeCoupePasUnPairWebRtc() {
        val tracker = FermetureWebRtcTest.TrackerWebTorrent()
        val root = Files.createTempDirectory("ports-rtc").toFile()
        val seedDir = File(root, "seed/dl").apply { mkdirs() }
        val r = Random(16)
        val file = File(seedDir, "f.bin").apply { outputStream().use { o -> repeat(48) { o.write(r.nextBytes(1024 * 1024)) } } }
        val torrent = TorrentBuilder().path(file).addTracker(tracker.url, 0).generate().entry().bencode()
        // 2 Mio/s au plus, pairs locaux compris : le transfert dure encore une vingtaine de secondes
        // quand le réglage change
        val reglagesSeeder = reglages(uploadLimit = 2 * 1024 * 1024)
        val reglagesLeecher = reglages()
        val seeder = TorrentEngine(File(root, "seed/data"), seedDir, reglagesSeeder)
        val leecher = TorrentEngine(File(root, "leech/data"), File(root, "leech/dl").apply { mkdirs() }, reglagesLeecher)
        try {
            seeder.start()
            leecher.start()
            val id = runBlocking { seeder.addTorrentBytes(torrent) }
            waitFor(120) { seeder.transfers.value.any { it.id == id && it.progress >= 1f } }
            runBlocking { leecher.add(Links.parse("magnet:?xt=urn:btih:$id&tr=${tracker.url}")!!) }
            assertTrue(
                "aucun échange WebRTC entre les deux sessions\n" + tracker.releve(),
                waitFor(120) { leecher.transfers.value.any { it.progress >= 0.05f } },
            )
            seeder.apply(reglagesSeeder.copy(blockPrivilegedPorts = true))
            leecher.apply(reglagesLeecher.copy(blockPrivilegedPorts = true))
            // 5 s d'observation : tant que le fichier n'est pas complet, le pair WebRTC reste là
            val fin = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < fin) {
                val t = leecher.transfers.value.firstOrNull()
                assertTrue(
                    "pair WebRTC coupé après « Ignorer les ports < 1024 » (pairs ${t?.peers}, progression ${t?.progress})",
                    t != null && (t.peers >= 1 || t.progress >= 1f),
                )
                Thread.sleep(200)
            }
            assertTrue(
                "fichier incomplet 90 s après « Ignorer les ports < 1024 » (progression ${leecher.transfers.value.firstOrNull()?.progress})",
                waitFor(90) { leecher.transfers.value.any { it.progress >= 1f } },
            )
        } finally {
            fermer(seeder)
            fermer(leecher)
            tracker.close()
            root.deleteTree()
        }
    }

    private fun reglages(ipFilterEnabled: Boolean = false, uploadLimit: Int = 0) = BtSettings(
        listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false,
        addFallbackTrackers = false, addWebTorrentTrackers = false, harvestTrackers = false,
        webtorrent = true, webtorrentStunServer = "", utpOutgoing = false, utpIncoming = false,
        ipFilterEnabled = ipFilterEnabled, uploadLimit = uploadLimit, limitLanPeers = true,
        rawOverrides = mapOf("enable_outgoing_tcp" to "false", "enable_incoming_tcp" to "false"),
    )

    private fun waitFor(seconds: Int, condition: () -> Boolean): Boolean {
        val fin = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < fin) {
            if (condition()) return true
            Thread.sleep(100)
        }
        return condition()
    }

    private fun fermer(e: TorrentEngine) {
        val arret = Thread { e.close() }.apply {
            isDaemon = true
            start()
        }
        arret.join(60_000)
    }

    private companion object {
        /** Catégorie du journal des alertes de pairs ([AlertJournal]). */
        const val TAG_PAIRS = "BitTorrent pairs"
    }
}
