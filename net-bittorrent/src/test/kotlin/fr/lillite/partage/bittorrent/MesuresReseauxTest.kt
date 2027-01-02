package fr.lillite.partage.bittorrent

import fr.lillite.partage.bittorrent.vuze.VuzeAsk
import fr.lillite.partage.bittorrent.vuze.VuzeNode
import fr.lillite.partage.bittorrent.vuze.VuzePeers
import fr.lillite.partage.bittorrent.vuze.VuzeService
import fr.lillite.partage.bittorrent.vuze.VuzeWire
import fr.lillite.partage.core.files.deleteTree
import fr.lillite.partage.i2p.I2pConfig
import fr.lillite.partage.i2p.I2pRouter
import fr.lillite.partage.tribler.Ipv8PrivateKey
import fr.lillite.partage.tribler.TriblerNode
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

/**
 * Bench of the networks around BitTorrent (verification notebook of 30 Dec. 2026), on the real
 * Internet. Runs only from mesures-sources.yml (MESURES=1, MESURES_BANC=reseaux). The app's
 * default settings, with one change: the built-in I2P router is turned on (it is off by default),
 * so that I2P is measured too. It says what the app reaches today, not what it could.
 *
 * One engine for [minutes] minutes: the libtorrent DHT (IPv4 and IPv6), the Vuze DHT, the built-in
 * I2P router with the I2P DHT and the I2P trackers, WebTorrent, and a Tribler node. A few public, legal torrents (the WebTorrent demo
 * films, Creative Commons) as bare magnets. Sampled every 30 s; the table gives the value at 1, 5,
 * 10, 20 and [minutes] minutes, then the peers of each torrent by where they came from.
 *
 * With MESURES_BANC=tableau, the dashboard of the single plan: the ten torrents and twenty searches of
 * config/mesures-fixes.txt, the same before and after each step; people found, reached and found by one
 * network only (BD-13), files found by Tribler, memory and processor.
 */
class MesuresReseauxTest {
    data class Sample(
        val minute: Double,
        val dhtV4: Int,
        val dhtV6: Int,
        val dhtTotal: Long,
        val vuze: Int,
        val vuzePeers: Long,
        val i2pRouters: Int,
        val i2pTunnels: String,
        val i2pReady: Boolean,
        val i2pDht: Int,
        val i2pFound: Int,
        val tribler: Int,
        val triblerKnown: Int,
        /** Raw counters that explain a zero: Tribler packets, I2P router state and traffic. */
        val why: String = "",
        /** IP-1/IP-3: the I2P catalogue (full scrapes, hashes heard, metadata read, torrents indexed). */
        val catalogue: fr.lillite.partage.bittorrent.i2p.I2pCatalogue.Status? = null,
    )

    /** Everything one run starts, stopped by [close]. */
    private class Run(val root: File, val s: BtSettings) : AutoCloseable {
        /** What the Vuze DHT says (its first lines), to explain a zero. */
        val notes = ArrayList<String>()
        val i2pStart: String? = runCatching {
            I2pRouter.start(
                File(root, "i2p").apply {
                    mkdirs()
                    // the certificates i2pd checks reseeds against, as I2pService copies them from the APK
                    I2P_CERTIFICATES?.copyRecursively(File(this, "certificates"), overwrite = true)
                },
                I2pConfig(samPort = BtSettings.I2P_SAM_PORT, bandwidthKBps = s.i2pBandwidthKBps, sharePercent = s.i2pSharePercent, transit = s.i2pTransit),
            )
        }.getOrElse { it.toString() }
        val e = TorrentEngine(File(root, "data"), File(root, "dl"), s).also { it.onCharger = { true } }
        private val vuzePort = TestPorts.free()
        val vuze = VuzeService(
            vuzePort,
            listOf(InetAddress.getByName("0.0.0.0")) + if (s.vuzeDhtIpv6) listOf(InetAddress.getByName("::")) else emptyList(),
            torrents = { e.vuzeTorrents() },
            ourValue = { e.listenPort().takeIf { it > 0 }?.let { VuzePeers.encode(it, it, vuzePort, false) } },
            onPeers = { id, peers -> peers.forEach { p -> runCatching { e.connectPeer(id, p.address.address.hostAddress.substringBefore('%'), p.address.port, PeerOrigin.VUZE) } } },
            log = { line -> synchronized(notes) { if (notes.size < MAX_NOTES) notes += line } },
        )
        val tribler = TriblerNode(Ipv8PrivateKey.generate(), maxPeers = s.triblerMaxPeers)

        fun start(magnets: Map<String, String>): Map<String, String> {
            runBlocking { e.start() }
            val ids = magnets.mapValues { (_, h) -> runBlocking { e.addMagnet("magnet:?xt=urn:btih:$h", AddOptions(downloadLimit = 32 * 1024)).id } }
            vuze.start()
            Thread({ probeVuzeSeeds() }, "mesure-graines-vuze").apply {
                isDaemon = true
                start()
            }
            tribler.start()
            return ids
        }

        fun sample(minute: Double): Sample {
            runCatching { e.requestDhtStats() }
            Thread.sleep(500)
            val dht = e.insights.dht.value
            fun nodesOf(v6: Boolean) = dht.filter { (k, _) -> (k.count { it == ':' } > 1) == v6 }.values.sumOf { n -> n.buckets.sumOf { it.nodes } }
            val st = runCatching { I2pRouter.status() }.getOrNull()
            val i2pDht = e.i2pDhtStatus
            val vs = vuze.status()
            val ts = tribler.status()
            return Sample(
                minute, nodesOf(false), nodesOf(true), runCatching { e.dhtNodeCount().toLong() }.getOrDefault(0L), vs.contacts, vs.peersFound,
                st?.knownRouters ?: 0, "${st?.inboundTunnels ?: 0}/${st?.outboundTunnels ?: 0}", st?.ready == true,
                i2pDht.nodes, i2pDht.peersFound, ts.peers, ts.known,
                "Tribler reçus/envoyés ${ts.received}/${ts.sent} · I2P réseau ${st?.networkOk} erreur ${st?.error} " +
                    "v4 ${st?.statusV4} reçus/envoyés ${st?.received}/${st?.sent} SAM ${st?.samReady} · Vuze ${vs.running} " +
                    "reçus/envoyés ${vs.received}/${vs.sent} · graines Vuze ${runCatching { VuzeService.defaultSeeds().size }.getOrDefault(-1)}",
                runCatching { e.i2pCatalogue.status() }.getOrNull(),
            )
        }

        /**
         * Torrents that live on I2P: the full scrape of I2P's open trackers (those i2psnark ships), read
         * through the router's HTTP proxy once it is ready; the [keep] largest swarms, added with those
         * trackers. Without them the I2P DHT would only see the clearnet films, which have no I2P peers.
         */
        fun addI2pSwarms(keep: Int): Map<String, String> {
            val proxy = java.net.Proxy(java.net.Proxy.Type.HTTP, java.net.InetSocketAddress(Loopback, I2pConfig().httpProxyPort))
            val found = HashMap<String, FullScrape.Torrent>()
            // the first full scrape that answers is enough: each try through I2P can take minutes
            for (url in I2P_TRACKERS.flatMap { h -> listOf("http://$h/scrape", "http://$h/s") }) {
                if (found.isNotEmpty()) break
                runCatching {
                    val c = java.net.URI(url).toURL().openConnection(proxy) as java.net.HttpURLConnection
                    c.connectTimeout = 90_000
                    c.readTimeout = 90_000
                    c.inputStream.use { FullScrape.parse(it, 64L shl 20) { t -> found.merge(t.hash, t) { a, b -> if (a.seeds + a.peers >= b.seeds + b.peers) a else b } } }
                }
            }
            val tr = I2P_TRACKERS.joinToString("") { "&tr=" + java.net.URLEncoder.encode("http://$it/a", "UTF-8") }
            return found.values.sortedByDescending { it.seeds + it.peers }.take(keep).associate { t ->
                "I2P ${t.hash.take(8)} (${t.seeds}/${t.peers})" to runBlocking { e.addMagnet("magnet:?xt=urn:btih:${t.hash}$tr", AddOptions(downloadLimit = 32 * 1024)).id }
            }
        }

        /** Asks BiglyBT's seeds directly (a ping, IPv4), to say whether they answer at all. */
        fun probeVuzeSeeds() {
            val seeds = runCatching { VuzeService.defaultSeeds() }.getOrDefault(emptyList()).filter { it.address is java.net.Inet4Address }
            if (seeds.isEmpty()) synchronized(notes) { notes += "graines de BiglyBT introuvables (DNS)" }
            java.net.DatagramSocket(0).use { s ->
                val n = VuzeNode(s)
                for (a in seeds) {
                    val r = runCatching { n.ask(a, VuzeAsk.Ping, 15_000).get(20, java.util.concurrent.TimeUnit.SECONDS) }
                    val said = r.getOrNull()?.let { "réponse ${it.answer::class.simpleName}" } ?: "aucune réponse ${r.exceptionOrNull()?.message.orEmpty()}"
                    synchronized(notes) { notes += "graine $a : $said" }
                }
                n.close()
            }
        }

        /**
         * IP-2: the I2P torrent indexes worth a search source: each page read through the router's
         * HTTP proxy, with its answer code, its size and the torrent links in it. Only measured here.
         */
        fun probeI2pIndexes(): List<String> {
            val proxy = java.net.Proxy(java.net.Proxy.Type.HTTP, java.net.InetSocketAddress(Loopback, I2pConfig().httpProxyPort))
            return I2P_INDEX_PAGES.map { url ->
                val t0 = System.currentTimeMillis()
                runCatching {
                    val c = java.net.URI(url).toURL().openConnection(proxy) as java.net.HttpURLConnection
                    c.connectTimeout = 90_000
                    c.readTimeout = 90_000
                    c.instanceFollowRedirects = false
                    val code = c.responseCode
                    val body = (if (code < 400) c.inputStream else c.errorStream)?.use { it.readNBytes(4 shl 20) } ?: ByteArray(0)
                    val text = String(body, Charsets.ISO_8859_1)
                    val links = Regex("""(?i)btih:[0-9a-z]{32,40}|\.torrent"|download\.php\?id=""").findAll(text).count()
                    "| $url | $code | ${body.size} | $links | ${(System.currentTimeMillis() - t0) / 1000} s |"
                }.getOrElse { "| $url | ${it.javaClass.simpleName} | — | — | ${(System.currentTimeMillis() - t0) / 1000} s |" }
            }
        }

        /**
         * Plan Vuze: why the Vuze DHT stays at 0 contacts. BiglyBT's seeds asked on the
         * Vuze network (0) and on BiglyBT's own (4), at our version (54) and BiglyBT's (55), then the
         * BiglyBT and Vuze peers of the swarms pinged on their port, as BiglyBT itself fills its table.
         * Only pings: one each, nothing announced. Lines for the report.
         */
        fun probeVuzePlan(): List<String> {
            val lines = ArrayList<String>()
            val seeds = listOf("dht.biglybt.com", "dht6tunnel.biglybt.com").flatMap { h ->
                runCatching { InetAddress.getAllByName(h).filterIsInstance<java.net.Inet4Address>().map { h to InetSocketAddress(it, 6881) } }
                    .getOrElse {
                        lines += "| $h | DNS | — | ${it.javaClass.simpleName} |"
                        emptyList()
                    }
            }
            for (network in listOf(VuzeWire.NETWORK_V4, NETWORK_BIGLYBT)) {
                lines += pingSeeds(network, seeds)
            }
            val peers = e.torrents.value.mapNotNull { t -> e.detail(t.id) }.flatMap { it.peers }
                .filter { p -> VUZE_CLIENTS.any { p.client.contains(it, ignoreCase = true) } }
                .mapNotNull { p -> endpoint(p.address)?.let { p.client to it } }.distinctBy { it.second }.take(MAX_VUZE_PEERS)
            java.net.DatagramSocket(0).use { sock ->
                val n = VuzeNode(sock)
                val asked = peers.map { (client, a) -> Triple(client, a, n.ask(a, VuzeAsk.Ping, 10_000)) }
                val answered = asked.count { runCatching { it.third.get(15, java.util.concurrent.TimeUnit.SECONDS) }.getOrNull() != null }
                lines += "| pairs BiglyBT/Vuze des essaims (${peers.groupingBy { it.first.substringBefore(' ') }.eachCount()}) | réseau 0 | v${VuzeWire.VERSION} | $answered sur ${peers.size} répondent |"
                n.close()
            }
            return lines
        }

        /** Plan Vuze: each seed pinged on [network], at our version and BiglyBT's. */
        private fun pingSeeds(network: Int, seeds: List<Pair<String, InetSocketAddress>>): List<String> = java.net.DatagramSocket(0).use { sock ->
            val n = VuzeNode(sock, network)
            val out = seeds.flatMap { (host, a) ->
                listOf(VuzeWire.VERSION, VERSION_BIGLYBT).map { version ->
                    val r = runCatching { n.ask(a, VuzeAsk.Ping, 10_000, version).get(15, java.util.concurrent.TimeUnit.SECONDS) }
                    "| $host ${a.address.hostAddress} | réseau $network | v$version | ${r.getOrNull()?.let { "réponse" } ?: "aucune réponse"} |"
                }
            }
            n.close()
            out
        }

        private fun endpoint(address: String): InetSocketAddress? {
            val host = address.substringBeforeLast(':').trim('[', ']')
            val port = address.substringAfterLast(':').toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            return runCatching { InetSocketAddress(InetAddress.getByName(host), port) }.getOrNull()?.takeIf { it.address is java.net.Inet4Address }
        }

        @Volatile var vuzePlan: List<String> = emptyList()

        /** [addI2pSwarms] on its own thread, so that sampling goes on while I2P answers; [ids] gets them. */
        fun addI2pSwarmsLater(ids: MutableMap<String, String>) {
            Thread({
                runCatching { addI2pSwarms(5) }.onSuccess { synchronized(ids) { ids += it } }
            }, "mesure-i2p").apply {
                isDaemon = true
                start()
            }
        }

        override fun close() {
            runCatching { tribler.close() }
            runCatching { vuze.close() }
            runCatching { e.close() }
            runCatching { I2pRouter.stop() }
        }
    }

    private companion object {
        const val MAX_NOTES = 30

        /** IP-2: Postman's torrent index (the main one on I2P), its home page and a search. */
        val I2P_INDEX_PAGES = listOf(
            "http://tracker2.postman.i2p/",
            "http://tracker2.postman.i2p/index.php?view=Search&search=linux",
            "http://tracker2.postman.i2p/?search=linux",
        )

        // common words, to count what a search of the I2P catalogue finds at the end of a run (the list follows)

        /** BiglyBT's own DHT (DHT.NW_BIGLYBT_MAIN) and its protocol (PROTOCOL_VERSION_BIGLYBT). */
        const val NETWORK_BIGLYBT = 4
        const val VERSION_BIGLYBT = 55
        val VUZE_CLIENTS = listOf("BiglyBT", "Azureus", "Vuze")
        const val MAX_VUZE_PEERS = 40

        val CATALOGUE_WORDS = listOf("linux", "ubuntu", "debian", "i2p", "music", "film", "book", "2025")

        /** native/out/i2pd-assets/i2pd/certificates, next to the native libraries (build-native.sh). */
        val I2P_CERTIFICATES: File? = System.getProperty("libtorrent4j.jni.path")?.let { File(it).parentFile?.parentFile?.resolve("i2pd-assets/i2pd/certificates") }
            ?.takeIf { it.isDirectory }
        val Loopback: InetAddress = InetAddress.getByName("127.0.0.1")

        /** I2P's open trackers, as i2psnark ships them (SnarkManager.DEFAULT_TRACKERS). */
        val I2P_TRACKERS = listOf(
            "w7tpbzncbcocrqtwwm3nezhnnsw4ozadvi2hmvzdhrqzfxfum7wa.b32.i2p",
            "2rv2kch37xsn2fqdz6huyevq76njop4inumscnspklh3ufo7mkwa.b32.i2p",
        )
    }

    private val magnets = mapOf(
        "Sintel" to "08ada5a7a6183aae1e09d831df6748d566095a10",
        "Big Buck Bunny" to "dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c",
        "Tears of Steel" to "209c8226b299b308beaf2b9cd3fb49212dbd13ec",
        "Cosmos Laundromat" to "c9e15763f722f23e98a29decdfae341b98d53056",
    )

    @Test fun everyNetworkWithDefaults() {
        assumeTrue("banc sur le vrai réseau : seulement avec MESURES=1", System.getenv("MESURES") == "1")
        val dashboard = System.getenv("MESURES_BANC") == "tableau"
        assumeTrue("banc « reseaux » ou « tableau » non demandé", dashboard || System.getenv("MESURES_BANC") == "reseaux")
        val fixed = if (dashboard) MesuresFixes.torrents() else magnets
        val board = StringBuilder()
        val minutes = (System.getenv("MESURES_MINUTES")?.toIntOrNull() ?: 20).coerceIn(2, 60)
        val root = Files.createTempDirectory("mesure-reseaux").toFile()
        val samples = ArrayList<Sample>()
        val peers = LinkedHashMap<String, Map<String, Int>>()
        val trackers = ArrayList<String>()
        val hits = AtomicInteger()
        var i2pStart: String? = null
        var notes: List<String> = emptyList()
        var catalogueHits: Map<String, Int> = emptyMap()
        var indexPages: List<String> = emptyList()
        var vuzePlan: List<String> = emptyList()
        try {
            // IP-6: the number of I2P tunnels can be set for a run (MESURES_I2P_TUNNELS); their length stays at its default
            val tunnels = System.getenv("MESURES_I2P_TUNNELS")?.toIntOrNull()?.coerceIn(1, 16)
            // the ten fixed torrents all run at once: with five active at most, half of them would wait and count for zero
            val active = maxOf(BtSettings().activeDownloads, fixed.size)
            // BD-5: the number of Tribler peers can be set for a run (MESURES_TRIBLER_PEERS, 5 to 100)
            val triblerPeers = System.getenv("MESURES_TRIBLER_PEERS")?.toIntOrNull()?.coerceIn(5, 100)
            val base = BtSettings().copy(listenPort = TestPorts.free(), upnp = false, natpmp = false, i2pBuiltIn = true, activeDownloads = active)
            val withTunnels = tunnels?.let { base.copy(i2pInboundQuantity = it, i2pOutboundQuantity = it) } ?: base
            val settings = triblerPeers?.let { withTunnels.copy(triblerMaxPeers = it) } ?: withTunnels
            Run(root, settings).use { r ->
                i2pStart = r.i2pStart
                val ids = r.start(fixed).toMutableMap()
                samples += watch(r, ids, minutes, hits)
                vuzePlan = runCatching { r.probeVuzePlan() }.getOrElse { listOf("| sondage impossible | — | — | ${it.javaClass.simpleName} |") }
                if (dashboard) board.append(dashboard(r, ids, fixed.keys, minutes))
                synchronized(ids) { ids.toMap() }.forEach { (name, id) -> r.e.detail(id)?.let { d -> collect(name, d, peers, trackers) } }
                notes = synchronized(r.notes) { r.notes.toList() }
                // at the end: i2pd's address book (which knows « postman.i2p ») has had time to fill
                indexPages = runCatching { r.probeI2pIndexes() }.getOrDefault(emptyList())
                catalogueHits = CATALOGUE_WORDS.associateWith { w -> runCatching { r.e.i2pCatalogue.index.search(fr.lillite.partage.core.index.IndexQuery.of(fr.lillite.partage.core.SearchQuery(w))).size }.getOrDefault(-1) }
            }
        } finally {
            root.deleteTree()
        }
        val table = table(samples, minutes, i2pStart, peers, trackers, hits.get()) + catalogue(samples, minutes, catalogueHits, indexPages) + vuze(vuzePlan) + raw(samples, notes) + board
        println(table)
        File("build/mesures").apply { mkdirs() }.resolve("reseaux.md").writeText(table)
        System.getenv("GITHUB_STEP_SUMMARY")?.let { File(it).appendText(table) }
    }

    private fun vuze(lines: List<String>) = buildString {
        appendLine("### Plan Vuze : qui répond")
        appendLine()
        appendLine("| Contact | Réseau | Version | Résultat |")
        appendLine("| --- | --- | --- | --- |")
        lines.forEach { appendLine(it) }
        appendLine()
    }

    /** IP-1/IP-3/IP-4: what the I2P catalogue gathered, and the answers it gives to a few common words. */
    private fun catalogue(samples: List<Sample>, minutes: Int, hits: Map<String, Int>, indexPages: List<String>) = buildString {
        appendLine()
        appendLine("### Catalogue I2P (tunnels : ${System.getenv("MESURES_I2P_TUNNELS") ?: "par défaut"})")
        appendLine()
        appendLine("| Minute | Trackers lus | Torrents de leurs listes | Empreintes reçues des listes | Entendues sur la DHT I2P | Lectures demandées | Lues | Ajoutées | Dans le catalogue | DHT I2P nœuds |")
        appendLine("| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |")
        for (m in listOf(1.0, 5.0, 10.0, 20.0, minutes.toDouble()).distinct().filter { it <= minutes }) {
            val x = samples.firstOrNull { it.minute >= m - 0.01 } ?: samples.lastOrNull() ?: continue
            val c = x.catalogue
            val cells = if (c == null) "— | — | — | — | — | — | — | —" else "${c.trackers} | ${c.trackerTorrents} | ${c.scraped} | ${c.heard} | ${c.asked} | ${c.got} | ${c.added} | ${c.indexed}"
            appendLine("| ${"%.1f".format(x.minute)} | $cells | ${x.i2pDht} |")
        }
        appendLine()
        appendLine("Réponses du catalogue : " + hits.entries.joinToString(" · ") { "« ${it.key} » ${it.value}" })
        appendLine()
        appendLine("| Tracker I2P (scrape complet) | Résultat |")
        appendLine("| --- | --- |")
        samples.lastOrNull()?.catalogue?.answers?.forEach { (h, r) -> appendLine("| ${h.take(60)} | $r |") }
        appendLine()
        appendLine("| Index de torrents I2P (IP-2) | Code | Octets | Liens de torrents | Durée |")
        appendLine("| --- | --- | --- | --- | --- |")
        if (indexPages.isEmpty()) appendLine("| (pas lu : I2P pas prêt à temps) | — | — | — | — |")
        indexPages.forEach { appendLine(it) }
        appendLine()
    }

    /** Samples every 30 s for [minutes]; the I2P swarms once I2P is ready, a Tribler search at half time. */
    private fun watch(r: Run, ids: MutableMap<String, String>, minutes: Int, hits: AtomicInteger): List<Sample> {
        val samples = ArrayList<Sample>()
        val t0 = System.currentTimeMillis()
        var searched = false
        var i2pAdded = false
        while (System.currentTimeMillis() < t0 + minutes * 60_000L) {
            Thread.sleep(30_000)
            val minute = (System.currentTimeMillis() - t0) / 60_000.0
            val x = r.sample(minute)
            samples += x
            if (!i2pAdded && (x.i2pReady || minute >= minutes / 2.0)) {
                i2pAdded = true
                r.addI2pSwarmsLater(ids)
            }
            if (!searched && minute >= minutes / 2.0) {
                searched = true
                // Tribler's remote search (Content Discovery), on a common word
                runCatching { r.tribler.discovery.search("ubuntu") { _, list -> hits.addAndGet(list.size) } }
            }
        }
        return samples
    }

    private fun dashboard(r: Run, ids: Map<String, String>, fixed: Set<String>, minutes: Int) = buildString {
        val f = r.e.peerFinds
        val memory = MesuresFixes.memoryMb()
        val cpu = MesuresFixes.cpuSeconds()
        val found = MesuresFixes.searches().associateWith { q ->
            val files = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
            runCatching { r.tribler.discovery.search(q) { _, list -> list.forEach { files += it.infohash.joinToString("") { b -> "%02x".format(b) } } } }
            Thread.sleep(10_000)
            files.size
        }
        appendLine()
        appendLine("### Tableau de bord BitTorrent (${fixed.size} torrents fixes, $minutes min)")
        appendLine()
        appendLine("| Torrent | Pairs trouvés | Joints |")
        appendLine("| --- | --- | --- |")
        val sums = fixed.associateWith { f.peers(ids.getValue(it)) }
        sums.forEach { (name, p) -> appendLine("| $name | ${p.first} | ${p.second} |") }
        appendLine()
        appendLine("| Réseau | Trouvés | Joints | Trouvés par lui seul | Joints par lui seul |")
        appendLine("| --- | --- | --- | --- | --- |")
        val byOrigin = fixed.flatMap { f.of(ids.getValue(it)) }.groupBy { it.origin }
        byOrigin.forEach { (o, l) -> appendLine("| ${o.label} | ${l.sumOf { it.found }} | ${if (o.reachKnown) l.sumOf { it.reached } else "?"} | ${l.sumOf { it.alone }} | ${l.sumOf { it.aloneReached }} |") }
        appendLine()
        appendLine("Tribler, ${found.size} recherches : ${found.values.sum()} résultats (" + found.entries.joinToString { "${it.key} ${it.value}" } + ")")
        appendLine("Mémoire : $memory Mo ; processeur : $cpu s en $minutes min")
        MesuresFixes.note(
            "bt_pairs_trouves" to sums.values.sumOf { it.first }, "bt_pairs_joints" to sums.values.sumOf { it.second },
            "bt_tribler_resultats" to found.values.sum(), "bt_memoire_mo" to memory, "bt_processeur_s" to cpu,
            *byOrigin.map { (o, l) -> "bt_seul_${o.name.lowercase()}" to l.sumOf { it.alone } }.toTypedArray(),
        )
    }

    /** What explains a zero: i2pd's certificates, the raw counters of the last sample, the Vuze DHT's lines. */
    private fun raw(samples: List<Sample>, notes: List<String>) = buildString {
        appendLine()
        appendLine("Certificats d'i2pd : ${I2P_CERTIFICATES?.list()?.size ?: "absents"}")
        appendLine("Compteurs bruts (dernier relevé) : ${samples.lastOrNull()?.why.orEmpty()}")
        appendLine()
        notes.forEach { appendLine("- DHT Vuze : $it") }
    }

    private fun collect(name: String, d: BtDetail, peers: MutableMap<String, Map<String, Int>>, trackers: MutableList<String>) {
        val bySource = d.peers.groupingBy { p -> if (p.connection.startsWith(PeerFlags.WEBTORRENT)) "WebRTC" else p.source }.eachCount()
        peers[name] = bySource + ("connus (candidats)" to d.connectCandidates)
        d.trackers.filter { it.url.contains(".i2p") || it.url.startsWith("ws") }.forEach { t ->
            val msg = t.message.take(60).replace('|', '/')
            trackers += "| $name | ${t.url.take(60)} | ${if (t.working) "oui" else "non"} | $msg | ${t.complete} / ${t.incomplete} |"
        }
    }

    private fun table(samples: List<Sample>, minutes: Int, i2pStart: String?, peers: Map<String, Map<String, Int>>, trackers: List<String>, hits: Int) = buildString {
        appendLine("### Banc des réseaux autour de BitTorrent ($minutes min, réglages par défaut)")
        appendLine()
        appendLine("Démarrage du routeur I2P : ${i2pStart ?: "lancé"}")
        appendLine()
        appendLine(
            "| Minute | DHT IPv4 | DHT IPv6 | DHT total | Vuze contacts | Vuze pairs | I2P routeurs connus | I2P tunnels (entrants/sortants) " +
                "| I2P prêt | DHT I2P nœuds | DHT I2P pairs | Tribler pairs | Tribler torrents connus |",
        )
        appendLine("| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |")
        for (m in listOf(1.0, 5.0, 10.0, 20.0, minutes.toDouble()).distinct().filter { it <= minutes }) {
            val x = samples.firstOrNull { it.minute >= m - 0.01 } ?: samples.lastOrNull() ?: continue
            appendLine(
                "| ${"%.1f".format(x.minute)} | ${x.dhtV4} | ${x.dhtV6} | ${x.dhtTotal} | ${x.vuze} | ${x.vuzePeers} | ${x.i2pRouters} | ${x.i2pTunnels} " +
                    "| ${if (x.i2pReady) "oui" else "non"} | ${x.i2pDht} | ${x.i2pFound} | ${x.tribler} | ${x.triblerKnown} |",
            )
        }
        appendLine()
        appendLine("Recherche Tribler « ubuntu » : $hits réponses")
        appendLine()
        appendLine("| Torrent | Pairs par origine |")
        appendLine("| --- | --- |")
        for ((name, m) in peers) appendLine("| $name | ${m.entries.joinToString(" · ") { "${it.key} ${it.value}" }} |")
        appendLine()
        appendLine("| Torrent | Tracker I2P ou WebTorrent | Marche | Message | Complets / incomplets |")
        appendLine("| --- | --- | --- | --- | --- |")
        trackers.forEach { appendLine(it) }
    }
}
