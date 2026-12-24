package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.i18n.Texts

/** One connected peer in the « Pairs et envois » view: the peer and the torrent it is for (LA-5). */
data class GlobalPeer(
    val torrentId: String,
    val torrentName: String,
    val privateTorrent: Boolean,
    val address: String,
    val client: String,
    val flags: String,
    val source: String,
    val connection: String,
    val encryption: String,
    val progress: Float,
    val downRate: Int,
    val upRate: Int,
    val downloaded: Long,
    val uploaded: Long,
) {
    /** We are sending to it right now (flag U). */
    val uploading: Boolean get() = upRate > 0 || flags.split(' ').contains("U")

    /** It is sending to us right now (flag D). */
    val downloading: Boolean get() = downRate > 0 || flags.split(' ').contains("D")
    val i2p: Boolean get() = connection.startsWith("I2P") || address.endsWith(".i2p")
    val webTorrent: Boolean get() = connection.startsWith(PeerFlags.WEBTORRENT)
}

/** Filters and sort orders of the « Pairs et envois » view. */
object PeerView {
    enum class Filter(private val labelKey: String) {
        ALL("bt.btOverview.tous"), UPLOADS("bt.filter.uploads.label"), DOWNLOADS("bt.btOverview.receptions"), I2P("bt.filter.i2p.label"), WEBTORRENT("bt.filter.webtorrent.label");
        val label: String get() = Texts.get(labelKey)

        fun accepts(p: GlobalPeer): Boolean = when (this) {
            ALL -> true
            UPLOADS -> p.uploading
            DOWNLOADS -> p.downloading
            I2P -> p.i2p
            WEBTORRENT -> p.webTorrent
        }
    }

    enum class Sort(private val labelKey: String) {
        UP("bt.btOverview.debitEnvoi"), DOWN("bt.btOverview.debitReception"), CLIENT("bt.sort.client.label"), COUNTRY("bt.sort.country.label"), PROGRESS("bt.sort.progress.label"), TORRENT("bt.sort.torrent.label");
        val label: String get() = Texts.get(labelKey)

        fun comparator(country: (String) -> String): Comparator<GlobalPeer> = when (this) {
            UP -> compareByDescending<GlobalPeer> { it.upRate }.thenByDescending { it.uploaded }
            DOWN -> compareByDescending<GlobalPeer> { it.downRate }.thenByDescending { it.downloaded }
            CLIENT -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.client }
            COUNTRY -> compareBy<GlobalPeer> { country(it.address) }.thenByDescending { it.upRate + it.downRate }
            PROGRESS -> compareByDescending { it.progress }
            TORRENT -> compareBy<GlobalPeer, String>(String.CASE_INSENSITIVE_ORDER) { it.torrentName }.thenByDescending { it.upRate + it.downRate }
        }
    }

    data class Totals(
        val peers: Int, val uploading: Int, val downloading: Int, val torrents: Int, val upRate: Long, val downRate: Long,
        /** RS-28: share of the peers that came from browsers (WebRTC). */
        val webTorrent: WebTorrentShare = WebTorrentShare(0, 0),
    )

    fun totals(list: List<GlobalPeer>) = Totals(
        peers = list.size,
        uploading = list.count { it.uploading },
        downloading = list.count { it.downloading },
        torrents = list.map { it.torrentId }.distinct().size,
        upRate = list.sumOf { it.upRate.toLong() },
        downRate = list.sumOf { it.downRate.toLong() },
        webTorrent = WebTorrentShare.of(list.map { it.connection }),
    )

    /** [list] filtered, matched against [query] (address, client, torrent) and sorted. */
    fun apply(list: List<GlobalPeer>, filter: Filter, sort: Sort, query: String = "", country: (String) -> String = { "" }): List<GlobalPeer> {
        val q = query.trim()
        return list.asSequence()
            .filter { filter.accepts(it) }
            .filter { q.isEmpty() || it.address.contains(q, true) || it.client.contains(q, true) || it.torrentName.contains(q, true) }
            .sortedWith(sort.comparator(country))
            .toList()
    }
}

/** Torrents that use one tracker host, and how many of them announce fine or fail (LA-9). */
data class TrackerTally(val host: String, val torrents: Int = 0, val working: Int = 0, val failing: Int = 0)

/** Statistics by category and by tracker (LA-9, BU-96). */
object BtBreakdown {
    data class Group(val name: String, val torrents: Int, val size: Long, val downloaded: Long, val uploaded: Long, val peers: Int, val seeds: Int) {
        val ratio: Float get() = if (downloaded <= 0) 0f else uploaded.toFloat() / downloaded
    }

    val NO_CATEGORY: String get() = Texts.get("bt.btOverview.sansCategorie")

    fun byCategory(list: List<BtTorrent>): List<Group> = list.groupBy { it.category.ifBlank { NO_CATEGORY } }
        .map { (name, ts) -> group(name, ts) }
        .sortedWith(compareByDescending<Group> { it.size }.thenBy { it.name })

    /** One line per tracker host: what our torrents exchange there (a torrent counts for each of its trackers). */
    fun byTracker(list: List<BtTorrent>, tallies: Map<String, TrackerTally>): List<Pair<Group, TrackerTally>> {
        val hosts = (list.flatMap { it.trackerHosts } + tallies.keys).distinct()
        return hosts.map { h ->
            val ts = list.filter { h in it.trackerHosts }
            group(h, ts) to (tallies[h] ?: TrackerTally(h, torrents = ts.size))
        }.sortedWith(compareByDescending<Pair<Group, TrackerTally>> { it.first.torrents }.thenBy { it.first.name })
    }

    private fun group(name: String, ts: List<BtTorrent>) = Group(
        name = name, torrents = ts.size, size = ts.sumOf { it.totalWanted },
        downloaded = ts.sumOf { it.downloadedTotal }, uploaded = ts.sumOf { it.uploadedTotal },
        peers = ts.sumOf { it.peers }, seeds = ts.sumOf { it.seeds },
    )
}

/** Pieces squeezed into a few cells for a small bar (LA-15). */
object PieceStrip {
    /** Share of the pieces of each of [cells] cells that [have]. */
    fun squeeze(pieces: Int, cells: Int, have: (Int) -> Boolean): FloatArray {
        if (pieces <= 0 || cells <= 0) return FloatArray(0)
        val c = minOf(cells, pieces)
        val got = IntArray(c)
        val count = IntArray(c)
        for (p in 0 until pieces) {
            val i = (p.toLong() * c / pieces).toInt()
            count[i]++
            if (have(p)) got[i]++
        }
        return FloatArray(c) { if (count[it] == 0) 0f else got[it].toFloat() / count[it] }
    }
}

/**
 * Which network a torrent's sources come from (LA-17, BU-173): I2P when its trackers end in
 * .i2p or its peers have .i2p addresses or come through I2P, public otherwise, both when it
 * takes sources from the two sides. With I2P off, every source is public.
 */
enum class NetBadge(val label: String) {
    PUBLIC("Public"), I2P("I2P"), MIXED("I2P + public");

    companion object {
        /**
         * [dhtOrPublicSources]: the DHT, PEX or LSD may bring public peers (false for a private
         * torrent, or when those are off).
         */
        fun of(trackers: Collection<String>, peers: Collection<String> = emptyList(), i2pOn: Boolean, dhtOrPublicSources: Boolean = true): NetBadge {
            if (!i2pOn) return PUBLIC
            val hosts = trackers.map { host(it) }.filter { it.isNotEmpty() }
            fun i2pPeer(p: String) = p.endsWith(".i2p") || p.startsWith("I2P")
            val onI2p = hosts.any { it.endsWith(".i2p") } || peers.any(::i2pPeer)
            val onPublic = hosts.any { !it.endsWith(".i2p") } || peers.any { !i2pPeer(it) } || dhtOrPublicSources
            return when {
                onI2p && onPublic -> MIXED
                onI2p -> I2P
                else -> PUBLIC
            }
        }

        /** Host of a tracker URL or the host itself, lower case. */
        fun host(t: String): String = t.substringAfter("://").substringBefore('/').substringBeforeLast(':').lowercase()

        /** The badge of a magnet link or of a list of trackers given as « tr= » values. */
        fun ofMagnet(magnet: String, i2pOn: Boolean): NetBadge {
            val trs = Regex("[?&]tr=([^&]+)").findAll(magnet).map { java.net.URLDecoder.decode(it.groupValues[1], "UTF-8") }.toList()
            // a magnet whose trackers are all on I2P was made for I2P: its other sources are not counted
            val i2pOnly = trs.isNotEmpty() && trs.all { host(it).endsWith(".i2p") }
            return of(trs, emptyList(), i2pOn, dhtOrPublicSources = !i2pOnly)
        }
    }
}

/**
 * The libtorrent counters shown in the statistics (LA-7, BU-94), grouped and explained in plain
 * words. Names are those of libtorrent 2.1 (session_stats_metrics); one that the engine does not
 * know is left out rather than shown as zero.
 */
object BtCounters {
    enum class Kind { COUNT, BYTES, GAUGE }

    data class Counter(val name: String, val label: String, val help: String, val kind: Kind = Kind.GAUGE)
    data class Group(val title: String, val counters: List<Counter>)

    /** Read each time: the labels follow the engine language (CF-62). */
    val groups: List<Group> get() = groupsNow()

    @Suppress("LongMethod") // one table of counters, read in one place
    private fun groupsNow(): List<Group> = listOf(
        Group(Texts.get("bt.btOverview.pairs"), listOf(
            Counter("peer.num_peers_connected", Texts.get("bt.btOverview.pairsConnectes"), Texts.get("bt.btOverview.connexionsBittorrentOuvertes")),
            Counter("peer.num_peers_half_open", "Connexions en cours d'ouverture", Texts.get("bt.btOverview.tentativesAttendentReponse")),
            Counter("peer.num_peers_up_interested", Texts.get("bt.btOverview.pairsVeulentNos"), "Ils attendent qu'on leur envoie"),
            Counter("peer.num_peers_down_interested", Texts.get("bt.btOverview.pairsOntNous"), "On attend qu'ils nous envoient"),
            Counter("peer.num_peers_up_unchoked", Texts.get("bt.btOverview.pairsServis"), Texts.get("bt.btOverview.ceuxEnvoieMoment")),
            Counter("peer.num_peers_down_unchoked", Texts.get("bt.btOverview.pairsNousServent"), Texts.get("bt.btOverview.ceuxNousEnvoient")),
            Counter("peer.num_peers_end_game", Texts.get("bt.btOverview.pairsFinTelechargement"), Texts.get("bt.btOverview.modeFinPartie")),
            Counter("peer.num_peers_up_disk", Texts.get("bt.btOverview.envoisAttendentDisque"), Texts.get("bt.btOverview.stockageLitAssez")),
            Counter("peer.num_peers_down_disk", Texts.get("bt.btOverview.receptionsAttendentDisque"), Texts.get("bt.btOverview.stockageEcritAssez")),
            Counter("peer.connect_timeouts", Texts.get("bt.btOverview.connexionsSansReponse"), Texts.get("bt.btOverview.depuisDemarrage"), Kind.COUNT),
            Counter("peer.error_peers", Texts.get("bt.btOverview.connexionsCoupeesErreur"), Texts.get("bt.btOverview.depuisDemarrage"), Kind.COUNT),
            Counter("peer.disconnected_peers", Texts.get("bt.btOverview.pairsDeconnectes"), Texts.get("bt.btOverview.depuisDemarrage"), Kind.COUNT),
            Counter("peer.num_banned_peers", Texts.get("bt.btOverview.pairsBannis"), Texts.get("bt.btOverview.envoiDonneesFausses"), Kind.COUNT),
            Counter("peer.banned_for_hash_failure", Texts.get("bt.btOverview.bannisPiecesFausses"), Texts.get("bt.btOverview.smartBanLibtorrent"), Kind.COUNT),
            Counter("peer.incoming_connections", Texts.get("bt.btOverview.connexionsEntrantesRecues"), Texts.get("bt.btOverview.preuvePortJoignable"), Kind.COUNT),
            Counter("peer.num_tcp_peers", Texts.get("bt.btOverview.pairsTcp"), ""),
            Counter("peer.num_utp_peers", Texts.get("bt.btOverview.pairs2"), ""),
            Counter("peer.num_i2p_peers", Texts.get("bt.btOverview.pairs3"), ""),
            Counter("peer.num_ssl_peers", Texts.get("bt.btOverview.pairsTls"), "Torrents SSL"),
            Counter("peer.num_http_proxy_peers", Texts.get("bt.btOverview.pairsProxyHttp"), ""),
            Counter("peer.num_socks5_peers", Texts.get("bt.btOverview.pairsProxySocks"), ""),
        )),
        Group(Texts.get("bt.btOverview.donneesRecuesEnvoyees"), listOf(
            Counter("net.recv_payload_bytes", Texts.get("bt.btOverview.donneesFichiersRecues"), Texts.get("bt.btOverview.depuisDemarrage"), Kind.BYTES),
            Counter("net.sent_payload_bytes", Texts.get("bt.btOverview.donneesFichiersEnvoyees"), Texts.get("bt.btOverview.depuisDemarrage"), Kind.BYTES),
            Counter("net.recv_bytes", Texts.get("bt.btOverview.toutRecu"), Texts.get("bt.btOverview.fichiersProtocole"), Kind.BYTES),
            Counter("net.sent_bytes", Texts.get("bt.btOverview.toutEnvoye"), Texts.get("bt.btOverview.fichiersProtocole"), Kind.BYTES),
            Counter("net.recv_ip_overhead_bytes", Texts.get("bt.btOverview.tetesRecus"), Texts.get("bt.btOverview.coutTransportLui"), Kind.BYTES),
            Counter("net.sent_ip_overhead_bytes", Texts.get("bt.btOverview.tetesEnvoyes"), "", Kind.BYTES),
            Counter("net.recv_tracker_bytes", Texts.get("bt.btOverview.recuTrackers"), Texts.get("bt.btOverview.annoncesScrapes"), Kind.BYTES),
            Counter("net.sent_tracker_bytes", Texts.get("bt.btOverview.envoyeTrackers"), "", Kind.BYTES),
            Counter("net.has_incoming_connections", Texts.get("bt.btOverview.joignableDepuisInternet"), Texts.get("bt.btOverview.pairConnecterNous")),
        )),
        Group("Gaspillage", listOf(
            Counter("net.recv_redundant_bytes", Texts.get("bt.btOverview.recuDouble"), Texts.get("bt.btOverview.memesBlocsEnvoyes"), Kind.BYTES),
            Counter("net.recv_failed_bytes", Texts.get("bt.btOverview.recuPuisJete"), Texts.get("bt.btOverview.donneesCorrompuesEmpoisonnees"), Kind.BYTES),
            Counter("picker.piece_picker_partial_loops", Texts.get("bt.btOverview.recherchesPiecesPartielles"), Texts.get("bt.btOverview.travailChoixPieces"), Kind.COUNT),
        )),
        Group("Disque", listOf(
            Counter("disk.queued_disk_jobs", Texts.get("bt.btOverview.travauxDisqueAttente"), Texts.get("bt.btOverview.lecturesEcrituresVerifications")),
            Counter("disk.num_running_disk_jobs", "Travaux disque en cours", ""),
            Counter("disk.queued_write_bytes", Texts.get("bt.btOverview.octetsAttenteEcriture"), Texts.get("bt.btOverview.fileGrossitSignale"), Kind.BYTES),
            Counter("disk.num_blocks_written", Texts.get("bt.btOverview.blocsEcrits"), Texts.get("bt.btOverview.depuisDemarrage"), Kind.COUNT),
            Counter("disk.num_blocks_read", "Blocs lus", Texts.get("bt.btOverview.depuisDemarrage"), Kind.COUNT),
            Counter("disk.num_blocks_hashed", Texts.get("bt.btOverview.blocsVerifies"), Texts.get("bt.btOverview.calculEmpreintes"), Kind.COUNT),
            Counter("disk.num_write_ops", Texts.get("bt.btOverview.ecritures"), Texts.get("bt.btOverview.depuisDemarrage"), Kind.COUNT),
            Counter("disk.num_read_ops", "Lectures", Texts.get("bt.btOverview.depuisDemarrage"), Kind.COUNT),
            Counter("disk.num_fenced_write", Texts.get("bt.btOverview.ecrituresRetenues"), Texts.get("bt.btOverview.attendentAutreTravail")),
            Counter("disk.disk_blocks_in_use", Texts.get("bt.btOverview.blocsMemoire"), Texts.get("bt.btOverview.tamponDisque")),
        )),
        Group("µTP", listOf(
            Counter("utp.num_utp_connected", "Connexions µTP", ""),
            Counter("utp.utp_packet_loss", "Paquets perdus", Texts.get("bt.btOverview.depuisDemarrage"), Kind.COUNT),
            Counter("utp.utp_timeout", Texts.get("bt.btOverview.delaisDepasses"), Texts.get("bt.btOverview.depuisDemarrage"), Kind.COUNT),
            Counter("utp.utp_packets_in", Texts.get("bt.btOverview.paquetsRecus"), "", Kind.COUNT),
            Counter("utp.utp_packets_out", Texts.get("bt.btOverview.paquetsEnvoyes"), "", Kind.COUNT),
            Counter("utp.utp_fast_retransmit", "Renvois rapides", "", Kind.COUNT),
            Counter("utp.utp_redundant_pkts_in", Texts.get("bt.btOverview.paquetsRecusDouble"), "", Kind.COUNT),
        )),
        Group("DHT", listOf(
            Counter("dht.dht_nodes", Texts.get("bt.btOverview.nudsConnus"), Texts.get("bt.btOverview.tailleNotreCarnet")),
            Counter("dht.dht_node_cache", Texts.get("bt.btOverview.nudsReserve"), Texts.get("bt.btOverview.pretsRemplacerNud")),
            Counter("dht.dht_torrents", Texts.get("bt.btOverview.torrentsAnnoncesChez"), Texts.get("bt.btOverview.autresNousOnt")),
            Counter("dht.dht_peers", Texts.get("bt.btOverview.pairsStockesAutres"), ""),
            Counter("dht.dht_immutable_data", Texts.get("bt.btOverview.elementsFixesStockes"), ""),
            Counter("dht.dht_mutable_data", Texts.get("bt.btOverview.elementsModifiablesStockes"), ""),
            Counter("dht.dht_allocated_observers", Texts.get("bt.btOverview.requetesDhtVol"), ""),
            Counter("dht.dht_messages_in", Texts.get("bt.btOverview.messagesRecus"), "", Kind.COUNT),
            Counter("dht.dht_messages_out", Texts.get("bt.btOverview.messagesEnvoyes"), "", Kind.COUNT),
            Counter("dht.dht_bytes_in", Texts.get("bt.btOverview.octetsRecus"), "", Kind.BYTES),
            Counter("dht.dht_bytes_out", Texts.get("bt.btOverview.octetsEnvoyes"), "", Kind.BYTES),
        )),
        Group(Texts.get("bt.btOverview.torrentsLimiteur"), listOf(
            Counter("ses.num_downloading_torrents", Texts.get("bt.btOverview.telechargement"), ""),
            Counter("ses.num_seeding_torrents", Texts.get("bt.btOverview.partage"), ""),
            Counter("ses.num_checking_torrents", Texts.get("bt.btOverview.verification"), ""),
            Counter("ses.num_stopped_torrents", Texts.get("bt.btOverview.arretes"), ""),
            Counter("ses.num_queued_download_torrents", Texts.get("bt.btOverview.fileTelechargement"), ""),
            Counter("ses.num_queued_seeding_torrents", Texts.get("bt.btOverview.filePartage"), ""),
            Counter("ses.num_error_torrents", Texts.get("bt.btOverview.erreur"), ""),
            Counter("net.limiter_up_queue", Texts.get("bt.btOverview.envoisRetenusLimite"), Texts.get("bt.btOverview.limiteEnvoiAtteinte")),
            Counter("net.limiter_down_queue", Texts.get("bt.btOverview.receptionsRetenuesLimite"), Texts.get("bt.btOverview.limiteReceptionAtteinte")),
            Counter("sock_bufs.socket_send_size3", "Petits envois", "Paquets de moins de 8 octets", Kind.COUNT),
        )),
    )

    /** The groups with the value of each counter the engine knows, unknown counters left out. */
    fun read(values: Map<String, Long>): List<Pair<Group, List<Pair<Counter, Long>>>> = groups.mapNotNull { g ->
        val known = g.counters.mapNotNull { c -> values[c.name]?.let { c to it } }
        if (known.isEmpty()) null else g to known
    }

    /** All counter names used here. */
    val names: List<String> get() = groups.flatMap { g -> g.counters.map { it.name } }
}

/**
 * The BitTorrent part of the log (LA-11, BU-95): lines whose tag speaks of BitTorrent, and the
 * DHT, trackers and I2P categories, filtered by sub-category, level and text.
 */
object BtLog {
    enum class Part(private val labelKey: String) {
        ALL("bt.btAutomation.tout"), TRACKERS("bt.part.trackers.label"), DHT("bt.part.dht.label"), DISK("bt.part.disk.label"), NETWORK("bt.btOverview.reseau"), PEERS("bt.btOverview.pairs"), I2P("bt.part.i2p.label"), GENERAL("bt.btOverview.general");
        val label: String get() = Texts.get(labelKey)

        fun accepts(e: Journal.Event): Boolean {
            val t = e.tag.lowercase()
            return when (this) {
                ALL -> true
                TRACKERS -> e.category == Journal.Category.TRACKERS
                DHT -> e.category == Journal.Category.DHT
                DISK -> e.category == Journal.Category.DISK
                NETWORK -> e.category == Journal.Category.NETWORK
                PEERS -> "pairs" in t
                I2P -> e.category == Journal.Category.I2P
                GENERAL -> e.category == Journal.Category.BITTORRENT && "pairs" !in t
            }
        }
    }

    /** A line about BitTorrent: its tag names it, or it is in the DHT, trackers or I2P categories. */
    fun isBitTorrent(e: Journal.Event): Boolean {
        val t = e.tag.lowercase()
        return "torrent" in t || e.category in setOf(Journal.Category.DHT, Journal.Category.TRACKERS, Journal.Category.I2P)
    }

    /** Newest first, at most [max]. */
    fun filter(events: List<Journal.Event>, part: Part, errorsOnly: Boolean, query: String, max: Int = 300): List<Journal.Event> {
        val q = query.trim()
        return events.asReversed().asSequence()
            .filter { isBitTorrent(it) && part.accepts(it) }
            .filter { !errorsOnly || it.level.ordinal >= Journal.Level.WARN.ordinal }
            .filter { q.isEmpty() || it.message.contains(q, true) || it.tag.contains(q, true) }
            .take(max)
            .toList()
    }

    /** The categories that « Plus de détails » turns to the detailed level for a while. */
    val detailCategories = listOf(Journal.Category.BITTORRENT, Journal.Category.DHT, Journal.Category.TRACKERS)
}

/**
 * The state shown by the banner and the connection window (LA-2, LA-3, BU-21, BU-63): what we
 * know of our reachability from the engine itself, and the advice that goes with it.
 */
object BtReach {
    enum class Level(private val labelKey: String) {
        STOPPED("bt.btOverview.bittorrentArrete"),
        PAUSED("bt.level.paused.label"),
        STARTING("bt.btOverview.demarrage"),
        OPEN("bt.btOverview.joignablePairsConnectent"),
        UNKNOWN("bt.btOverview.portOuvertEncore"),
        CLOSED("bt.btOverview.portFermeMoins"),
        ;

        val label: String get() = Texts.get(labelKey)
    }

    data class Input(
        val running: Boolean,
        val paused: Boolean,
        val listenPort: Int,
        val incomingConnections: Boolean,
        val mappings: Collection<BtInsights.Mapping>,
        val externalIps: Collection<String>,
        val dhtNodes: Long,
        /** Result of the port test, when one was asked: true open, false closed. */
        val portTest: Boolean? = null,
        val vpn: Boolean = false,
        val cgnat: Boolean = false,
        val upnpOn: Boolean = true,
        val natpmpOn: Boolean = true,
        /** Minutes since the session started: before 10 min, no incoming connection says nothing yet. */
        val runningMinutes: Long = 0,
    )

    fun level(i: Input): Level = when {
        !i.running -> Level.STOPPED
        i.paused -> Level.PAUSED
        i.listenPort <= 0 -> Level.STARTING
        i.incomingConnections || i.portTest == true -> Level.OPEN
        i.portTest == false -> Level.CLOSED
        i.mappings.isNotEmpty() && i.mappings.none { it.ok } && i.runningMinutes >= 10 -> Level.CLOSED
        else -> Level.UNKNOWN
    }

    /** Plain advice, most useful first. */
    fun advice(i: Input): List<String> {
        val out = ArrayList<String>()
        when (level(i)) {
            Level.OPEN -> out += Texts.get("bt.btOverview.portRecoitConnexions", i.listenPort)

            Level.STOPPED, Level.PAUSED, Level.STARTING -> out += Texts.get("bt.btOverview.rienVerifierTant")

            else -> {
                if (i.vpn) out += Texts.get("bt.btOverview.vpnSeuleRedirection")
                else if (i.cgnat) out += Texts.get("bt.btOverview.tonOperateurPartage")
                else {
                    out += Texts.get("bt.btOverview.ouvrePortTcp", i.listenPort)
                    if (!i.upnpOn && !i.natpmpOn) out += Texts.get("bt.btOverview.ouvertureAutomatiqueCoupee")
                    if (i.mappings.any { !it.ok }) out += Texts.get("bt.btOverview.boxRefuseOuverture")
                }
                out += Texts.get("bt.btOverview.sansPortOuvert")
            }
        }
        if (i.running && i.dhtNodes == 0L) out += Texts.get("bt.btOverview.dhtEncoreAucun")
        return out
    }

    /** « UPnP TCP : port 51413 » / « NAT-PMP UDP : refusé (…) ». */
    fun mappingLine(m: BtInsights.Mapping): String = "${m.transport} ${m.protocol} : " + if (m.ok) Texts.get("bt.btOverview.portOuvertBox", m.externalPort) else Texts.get("bt.btOverview.refuse", m.error)
}

/**
 * Which torrents just finished (LA-4): those whose completion date appears during this run.
 * A torrent already complete when first seen (restart, recheck, added complete) is never
 * announced, whatever its progress does while it is being checked.
 */
class FinishWatch {
    private val known = HashMap<String, Long>()

    fun newlyFinished(list: List<BtTorrent>): List<BtTorrent> {
        val out = ArrayList<BtTorrent>()
        for (t in list) {
            val before = known.put(t.id, t.completedAt)
            val wasUnfinished = before == 0L // null: first sight, never announced
            if (wasUnfinished && t.completedAt > 0L && t.totalWanted > 0) out += t
        }
        if (known.size > list.size * 2 + 64) known.keys.retainAll(list.map { it.id }.toSet())
        return out
    }
}
