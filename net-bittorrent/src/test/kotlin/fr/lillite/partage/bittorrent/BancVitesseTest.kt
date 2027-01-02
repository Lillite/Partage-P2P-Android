package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.MeasureLog
import fr.lillite.partage.core.SpeedFloors
import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * VT-M1, VT-M3, VT-M4: BitTorrent speed against fake swarms, the same at every run, each value checked
 * against config/vitesse.txt. A value refused is measured once more, and only one refused
 * twice fails: the machine may have been busy, a real drop comes back. Minutes long, so only with BANCS_VITESSE=1 (performances.yml).
 */
class BancVitesseTest {
    @Before fun onlyWhenAsked() = assumeTrue("Banc de vitesse : BANCS_VITESSE=1", System.getenv("BANCS_VITESSE") == "1")

    /** VT-M1: one far but fast seeder. */
    @Test fun oneFarSeeder() = watched { swarm("lointaine", ramp = false) }

    /** VT-M1: 400 seeders of 100 KiB/s. */
    @Test fun largeSwarm() = watched { swarm("essaim") }

    /** VT-M1: the same, hidden among 1,000 peers that never answer. */
    @Test fun silentPeers() = watched { swarm("muets") }

    /** VT-M1: seeders fifty times faster than others. */
    @Test fun unequalSeeders() = watched { swarm("melange", ramp = false, extra = true) }

    /** VT-M3: two blocks in a hundred come late, as after a lost packet over TCP. */
    @Test fun lossyLinks() = watched { swarm("perte", ramp = false) }

    /** VT-M3: seeders on phones, of changing speed and cut again and again. */
    @Test fun mobileSeeders() = watched { swarm("mobiles", ramp = false) }

    /** VT-M3: uTP alone, over a link that loses packets. */
    @Test fun utpLosingPackets() = watched {
        val tcpOff = mapOf("enable_outgoing_tcp" to "false", "enable_incoming_tcp" to "false")
        // from one run to the next, uTP takes 0.5 to 2 MiB/s there: the middle of five
        val runs = List(5) { twoEngines(12, { RelaisUdp(it, lossPerThousand = 5, delayMs = 10) }) { it.copy(rawOverrides = tcpOff) } }.sorted()
        mapOf("vt_bt_utp_perte_moyenne_mio_s" to runs[2])
    }

    /** VT-M3: every byte encrypted, on both sides; as a part of the plain speed just before, for the machine not to matter. */
    @Test fun encryptedConnection() = watched {
        val parts = List(3) {
            val plain = twoEngines(1024) { it.copy(encryption = Encryption.DISABLED) }
            twoEngines(1024) { it.copy(encryption = Encryption.REQUIRED) } / plain * 100
        }.sorted()
        println("BANC chiffré, en % du clair : $parts")
        mapOf("vt_bt_chiffre_part_du_clair" to parts[1])
    }

    /** VT-M4: an engine slowed on purpose is refused, and by the values one expects. */
    @Test fun aSlowerEngineIsRefused() {
        val values = swarm("essaim", maxSeconds = 60) { it.copy(connectionsPerTorrent = 280) }
        val refused = SpeedFloors.ofTheRepository().refused(values)
        assertTrue("Ralentissement passé inaperçu : $refused", refused.any { it.startsWith("vt_bt_essaim_mio_s ") })
        assertTrue("Presque à l'arrêt, ce n'est plus un ralentissement : $values", values.getValue("vt_bt_essaim_mio_s") > 15)
    }

    /** Notes what [measure] finds for the public dashboard, and fails if it is worse than the reference twice. */
    private fun watched(measure: () -> Map<String, Double>) {
        val floors = SpeedFloors.ofTheRepository()
        var values = measure()
        val first = floors.refused(values)
        if (first.isNotEmpty()) {
            println("BANC à confirmer : $first")
            // each value keeps its own two chances: the second look only replaces what was refused
            val again = measure()
            values = values.mapValues { (name, v) -> if (floors.refused(mapOf(name to v)).isEmpty()) v else again.getValue(name) }
        }
        MeasureLog.note(*values.toList().toTypedArray())
        assertEquals("Vitesse en baisse, deux fois de suite (config/vitesse.txt)", emptyList<String>(), floors.refused(values))
    }

    private fun swarm(name: String, ramp: Boolean = true, extra: Boolean = false, maxSeconds: Int = 120, change: (BtSettings) -> BtSettings = { it }): Map<String, Double> {
        val (pieces, options) = SWARMS.getValue(name)
        return Essaim(pieces, options).use { swarm ->
            val speed = measured(change(settings())) { e -> Suivi(swarm.mebibytes).follow(maxSeconds, follow(e, runBlocking { e.addTorrentBytes(swarm.torrent) })) }
            val more = (swarm.stop() / (speed.mean * speed.seconds) - 1) * 100
            println("BANC $name : $speed, ${"%.1f".format(more)} % reçu en trop")
            buildMap {
                put("vt_bt_${name}_mio_s", speed.steady)
                put("vt_bt_${name}_moyenne_mio_s", speed.mean)
                if (ramp) put("vt_bt_${name}_montee_s", speed.rampSeconds)
                if (extra) put("vt_bt_${name}_en_trop_pct", more)
            }
        }
    }

    /** MiB/s between two of our engines, [link] in between if given. */
    private fun twoEngines(mebibytes: Int, link: ((Int) -> RelaisUdp)? = null, change: (BtSettings) -> BtSettings): Double {
        val torrent = Essaim.torrentOfZeros(mebibytes / 4, "http://127.0.0.1:9/annonce")
        return measured(change(settings()), fileOf = mebibytes / 4) { seeder ->
            val id = runBlocking { seeder.addTorrentBytes(torrent) }
            val check = follow(seeder, id)
            val end = System.nanoTime() + 60_000_000_000
            while (check().second < 1) {
                check(System.nanoTime() < end) { "La source n'a pas fini de vérifier son fichier" }
                Thread.sleep(50)
            }
            val door = link?.invoke(TestPorts.listening(seeder))
            try {
                measured(change(settings())) { e ->
                    val magnet = checkNotNull(Links.parse("magnet:?xt=urn:btih:$id&x.pe=127.0.0.1:${door?.port ?: TestPorts.listening(seeder)}"))
                    runBlocking { e.add(magnet) }
                    Suivi(mebibytes.toDouble()).follow(120, follow(e, id)).also {
                        println("BANC deux moteurs : $it")
                        if (door != null) check(door.relayed.get() >= it.mean * it.seconds * Essaim.MIB) { "Le relais a été contourné" }
                    }.mean
                }
            } finally {
                door?.close()
            }
        }
    }

    private fun follow(e: TorrentEngine, id: String): () -> Pair<Double, Double> = {
        val finished = e.havePieces(id)?.let { p -> p.isNotEmpty() && p.all { it } } == true
        val (rate, part) = e.transfers.value.firstOrNull { it.id == id }?.let { it.downRate / Essaim.MIB to it.progress.toDouble() } ?: (0.0 to 0.0)
        rate to if (finished) 1.0 else part.coerceAtMost(0.999)
    }

    private fun <T> measured(settings: BtSettings, fileOf: Int = 0, use: (TorrentEngine) -> T): T {
        val root = Files.createTempDirectory("banc").toFile()
        val files = File(root, "dl").apply { mkdirs() }
        if (fileOf > 0) File(files, "banc.bin").outputStream().use { o -> repeat(fileOf) { o.write(ByteArray(Essaim.PIECE)) } }
        val e = TorrentEngine(File(root, "data"), files, settings)
        try {
            e.start()
            return use(e)
        } finally {
            e.close()
            // only plain files of ours in there: nothing else writes in this folder
            root.deleteTree()
        }
    }

    /** The app's fastest profile, without what would look for peers elsewhere. */
    private fun settings() = BtSettings.preset(BtProfile.MAX_SPEED).copy(
        listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false, webtorrent = false, autoUploadLimit = false,
    )

    companion object {
        /** The swarms, by name: pieces of 4 MiB, options of essaim.c. */
        val SWARMS = mapOf(
            "lointaine" to (64 to "debit=20480 rtt=100"),
            "essaim" to (150 to "semeurs=400 debit=100 rtt=100 attente=300"),
            "muets" to (150 to "semeurs=400 muets=1000 debit=100 rtt=100 attente=300"),
            "melange" to (128 to "semeurs=90 melange=1 debit=100 rtt=100"),
            "perte" to (100 to "semeurs=40 debit=1024 rtt=60 perte=20"),
            "mobiles" to (100 to "semeurs=60 debit=512 rtt=150 mobile=1"),
        )
    }
}
