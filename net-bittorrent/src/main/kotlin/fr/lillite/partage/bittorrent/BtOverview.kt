package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.TransferState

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
    val webTorrent: Boolean get() = connection.startsWith("WebTorrent")
}

/** Filters and sort orders of the « Pairs et envois » view. */
object PeerView {
    enum class Filter(val label: String) {
        ALL("Tous"), UPLOADS("Envois"), DOWNLOADS("Réceptions"), I2P("I2P"), WEBTORRENT("WebTorrent");

        fun accepts(p: GlobalPeer): Boolean = when (this) {
            ALL -> true
            UPLOADS -> p.uploading
            DOWNLOADS -> p.downloading
            I2P -> p.i2p
            WEBTORRENT -> p.webTorrent
        }
    }

    enum class Sort(val label: String) {
        UP("Débit d'envoi"), DOWN("Débit de réception"), CLIENT("Client"), COUNTRY("Pays"), PROGRESS("Progression"), TORRENT("Torrent");

        fun comparator(country: (String) -> String): Comparator<GlobalPeer> = when (this) {
            UP -> compareByDescending<GlobalPeer> { it.upRate }.thenByDescending { it.uploaded }
            DOWN -> compareByDescending<GlobalPeer> { it.downRate }.thenByDescending { it.downloaded }
            CLIENT -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.client }
            COUNTRY -> compareBy<GlobalPeer> { country(it.address) }.thenByDescending { it.upRate + it.downRate }
            PROGRESS -> compareByDescending { it.progress }
            TORRENT -> compareBy<GlobalPeer, String>(String.CASE_INSENSITIVE_ORDER) { it.torrentName }.thenByDescending { it.upRate + it.downRate }
        }
    }

    data class Totals(val peers: Int, val uploading: Int, val downloading: Int, val torrents: Int, val upRate: Long, val downRate: Long)

    fun totals(list: List<GlobalPeer>) = Totals(
        peers = list.size,
        uploading = list.count { it.uploading },
        downloading = list.count { it.downloading },
        torrents = list.map { it.torrentId }.distinct().size,
        upRate = list.sumOf { it.upRate.toLong() },
        downRate = list.sumOf { it.downRate.toLong() },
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

    const val NO_CATEGORY = "Sans catégorie"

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

    val groups: List<Group> = listOf(
        Group("Pairs", listOf(
            Counter("peer.num_peers_connected", "Pairs connectés", "Connexions BitTorrent ouvertes en ce moment"),
            Counter("peer.num_peers_half_open", "Connexions en cours d'ouverture", "Tentatives qui attendent la réponse du pair"),
            Counter("peer.num_peers_up_interested", "Pairs qui veulent nos pièces", "Ils attendent qu'on leur envoie"),
            Counter("peer.num_peers_down_interested", "Pairs qui ont ce qu'il nous faut", "On attend qu'ils nous envoient"),
            Counter("peer.num_peers_up_unchoked", "Pairs servis", "Ceux à qui on envoie en ce moment"),
            Counter("peer.num_peers_down_unchoked", "Pairs qui nous servent", "Ceux qui nous envoient en ce moment"),
            Counter("peer.num_peers_end_game", "Pairs en fin de téléchargement", "Mode « fin de partie » : les dernières pièces demandées à plusieurs"),
            Counter("peer.num_peers_up_disk", "Envois qui attendent le disque", "Le stockage ne lit pas assez vite"),
            Counter("peer.num_peers_down_disk", "Réceptions qui attendent le disque", "Le stockage n'écrit pas assez vite"),
            Counter("peer.connect_timeouts", "Connexions sans réponse", "Depuis le démarrage", Kind.COUNT),
            Counter("peer.error_peers", "Connexions coupées sur erreur", "Depuis le démarrage", Kind.COUNT),
            Counter("peer.disconnected_peers", "Pairs déconnectés", "Depuis le démarrage", Kind.COUNT),
            Counter("peer.num_banned_peers", "Pairs bannis", "Envoi de données fausses ou bannissement à la main", Kind.COUNT),
            Counter("peer.banned_for_hash_failure", "Bannis pour pièces fausses", "Le « smart ban » de libtorrent a reconnu l'auteur de données corrompues", Kind.COUNT),
            Counter("peer.incoming_connections", "Connexions entrantes reçues", "Preuve que le port est joignable depuis Internet", Kind.COUNT),
            Counter("peer.num_tcp_peers", "Pairs en TCP", ""),
            Counter("peer.num_utp_peers", "Pairs en µTP", ""),
            Counter("peer.num_i2p_peers", "Pairs en I2P", ""),
            Counter("peer.num_ssl_peers", "Pairs en TLS", "Torrents SSL"),
            Counter("peer.num_http_proxy_peers", "Pairs par proxy HTTP", ""),
            Counter("peer.num_socks5_peers", "Pairs par proxy SOCKS5", ""),
        )),
        Group("Données reçues et envoyées", listOf(
            Counter("net.recv_payload_bytes", "Données de fichiers reçues", "Depuis le démarrage", Kind.BYTES),
            Counter("net.sent_payload_bytes", "Données de fichiers envoyées", "Depuis le démarrage", Kind.BYTES),
            Counter("net.recv_bytes", "Tout ce qui est reçu", "Fichiers et protocole", Kind.BYTES),
            Counter("net.sent_bytes", "Tout ce qui est envoyé", "Fichiers et protocole", Kind.BYTES),
            Counter("net.recv_ip_overhead_bytes", "En-têtes IP reçus", "Le coût du transport lui-même", Kind.BYTES),
            Counter("net.sent_ip_overhead_bytes", "En-têtes IP envoyés", "", Kind.BYTES),
            Counter("net.recv_tracker_bytes", "Reçu des trackers", "Annonces et scrapes", Kind.BYTES),
            Counter("net.sent_tracker_bytes", "Envoyé aux trackers", "", Kind.BYTES),
            Counter("net.has_incoming_connections", "Joignable depuis Internet", "1 dès qu'un pair a pu se connecter à nous"),
        )),
        Group("Gaspillage", listOf(
            Counter("net.recv_redundant_bytes", "Reçu en double", "Les mêmes blocs envoyés par deux pairs (normal en fin de téléchargement)", Kind.BYTES),
            Counter("net.recv_failed_bytes", "Reçu puis jeté (pièces fausses)", "Données corrompues ou empoisonnées, retéléchargées ailleurs", Kind.BYTES),
            Counter("picker.piece_picker_partial_loops", "Recherches de pièces partielles", "Travail du choix des pièces", Kind.COUNT),
        )),
        Group("Disque", listOf(
            Counter("disk.queued_disk_jobs", "Travaux disque en attente", "Lectures, écritures et vérifications qui attendent"),
            Counter("disk.num_running_disk_jobs", "Travaux disque en cours", ""),
            Counter("disk.queued_write_bytes", "Octets en attente d'écriture", "Une file qui grossit signale un stockage trop lent", Kind.BYTES),
            Counter("disk.num_blocks_written", "Blocs écrits", "Depuis le démarrage", Kind.COUNT),
            Counter("disk.num_blocks_read", "Blocs lus", "Depuis le démarrage", Kind.COUNT),
            Counter("disk.num_blocks_hashed", "Blocs vérifiés", "Calcul des empreintes", Kind.COUNT),
            Counter("disk.num_write_ops", "Écritures", "Depuis le démarrage", Kind.COUNT),
            Counter("disk.num_read_ops", "Lectures", "Depuis le démarrage", Kind.COUNT),
            Counter("disk.num_fenced_write", "Écritures retenues", "Attendent qu'un autre travail se termine"),
            Counter("disk.disk_blocks_in_use", "Blocs en mémoire", "Tampon du disque"),
        )),
        Group("µTP", listOf(
            Counter("utp.num_utp_connected", "Connexions µTP", ""),
            Counter("utp.utp_packet_loss", "Paquets perdus", "Depuis le démarrage", Kind.COUNT),
            Counter("utp.utp_timeout", "Délais dépassés", "Depuis le démarrage", Kind.COUNT),
            Counter("utp.utp_packets_in", "Paquets reçus", "", Kind.COUNT),
            Counter("utp.utp_packets_out", "Paquets envoyés", "", Kind.COUNT),
            Counter("utp.utp_fast_retransmit", "Renvois rapides", "", Kind.COUNT),
            Counter("utp.utp_redundant_pkts_in", "Paquets reçus en double", "", Kind.COUNT),
        )),
        Group("DHT", listOf(
            Counter("dht.dht_nodes", "Nœuds connus", "Taille de notre carnet d'adresses DHT"),
            Counter("dht.dht_node_cache", "Nœuds en réserve", "Prêts à remplacer un nœud qui ne répond plus"),
            Counter("dht.dht_torrents", "Torrents annoncés chez nous", "D'autres nous ont confié leurs pairs"),
            Counter("dht.dht_peers", "Pairs stockés pour les autres", ""),
            Counter("dht.dht_immutable_data", "Éléments fixes stockés (BEP 44)", ""),
            Counter("dht.dht_mutable_data", "Éléments modifiables stockés (BEP 44)", ""),
            Counter("dht.dht_allocated_observers", "Requêtes DHT en vol", ""),
            Counter("dht.dht_messages_in", "Messages reçus", "", Kind.COUNT),
            Counter("dht.dht_messages_out", "Messages envoyés", "", Kind.COUNT),
            Counter("dht.dht_bytes_in", "Octets reçus", "", Kind.BYTES),
            Counter("dht.dht_bytes_out", "Octets envoyés", "", Kind.BYTES),
        )),
        Group("Torrents et limiteur", listOf(
            Counter("ses.num_downloading_torrents", "En téléchargement", ""),
            Counter("ses.num_seeding_torrents", "En partage", ""),
            Counter("ses.num_checking_torrents", "En vérification", ""),
            Counter("ses.num_stopped_torrents", "Arrêtés", ""),
            Counter("ses.num_queued_download_torrents", "En file (téléchargement)", ""),
            Counter("ses.num_queued_seeding_torrents", "En file (partage)", ""),
            Counter("ses.num_error_torrents", "En erreur", ""),
            Counter("net.limiter_up_queue", "Envois retenus par la limite", "La limite d'envoi est atteinte"),
            Counter("net.limiter_down_queue", "Réceptions retenues par la limite", "La limite de réception est atteinte"),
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
    enum class Part(val label: String) {
        ALL("Tout"), TRACKERS("Trackers"), DHT("DHT"), DISK("Disque"), NETWORK("Réseau"), PEERS("Pairs"), I2P("I2P"), GENERAL("Général");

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
    enum class Level(val label: String) {
        STOPPED("BitTorrent arrêté"),
        PAUSED("BitTorrent en pause"),
        STARTING("Démarrage…"),
        OPEN("Joignable : des pairs se connectent à nous"),
        UNKNOWN("Port ouvert ? Pas encore de connexion entrante"),
        CLOSED("Port fermé : moins de pairs (appuyer pour les solutions)"),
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
            Level.OPEN -> out += "Le port ${i.listenPort} reçoit des connexions : les autres pairs peuvent te joindre, tu as accès à toutes les sources."

            Level.STOPPED, Level.PAUSED, Level.STARTING -> out += "Rien à vérifier tant que BitTorrent ne tourne pas."

            else -> {
                if (i.vpn) out += "Avec un VPN, seule la redirection de port du fournisseur ouvre un port : active-la (Proton VPN : NAT-PMP ; AirVPN : port fixe), puis mets ce port dans Réglages › Connexion."
                else if (i.cgnat) out += "Ton opérateur partage ton adresse (CGNAT) : aucun port ne peut s'ouvrir depuis le téléphone. Un VPN avec redirection de port ou une IPv4 dédiée demandée à l'opérateur règle le problème."
                else {
                    out += "Ouvre le port TCP et UDP ${i.listenPort} sur la box : UPnP ou NAT-PMP dans son interface, ou une redirection manuelle vers l'adresse du téléphone."
                    if (!i.upnpOn && !i.natpmpOn) out += "L'ouverture automatique est coupée : active UPnP ou NAT-PMP dans Réglages › Connexion."
                    if (i.mappings.any { !it.ok }) out += "La box a refusé l'ouverture automatique : active UPnP ou NAT-PMP dans son interface."
                }
                out += "Sans port ouvert, BitTorrent marche quand même : tu te connectes aux autres, mais ceux qui sont aussi fermés ne peuvent pas te joindre. µTP et le perçage de NAT en rattrapent une partie."
            }
        }
        if (i.running && i.dhtNodes == 0L) out += "La DHT n'a encore aucun nœud : réseau filtré ou démarrage récent. Les trackers restent utilisés."
        return out
    }

    /** « UPnP TCP : port 51413 » / « NAT-PMP UDP : refusé (…) ». */
    fun mappingLine(m: BtInsights.Mapping): String = "${m.transport} ${m.protocol} : " + if (m.ok) "port ${m.externalPort} ouvert sur la box" else "refusé (${m.error})"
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
