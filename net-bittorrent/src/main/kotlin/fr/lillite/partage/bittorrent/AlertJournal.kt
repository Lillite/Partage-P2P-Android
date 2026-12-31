package fr.lillite.partage.bittorrent

import fr.lillite.partage.bittorrent.i2p.I2pUdpTracker
import fr.lillite.partage.core.Journal
import org.libtorrent4j.AlertListener
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.DhtReplyAlert
import org.libtorrent4j.alerts.ExternalIpAlert
import org.libtorrent4j.alerts.SessionStatsAlert
import org.libtorrent4j.alerts.TorrentAlert
import org.libtorrent4j.alerts.TrackerErrorAlert
import org.libtorrent4j.swig.libtorrent

/**
 * Every libtorrent alert worth reading goes to the log under its own category (trackers, DHT,
 * disk, network, peers), with the torrent it concerns: errors always, chatty ones only when
 * that category is in detail. Performance warnings are always kept. Once a minute while a
 * transfer runs, the main session counters are written (JR-13, JR-14). It only reads: nothing
 * here changes the session.
 */
internal class AlertJournal(private val active: () -> Boolean) : AlertListener {
    /**
     * CF-82: the last public address libtorrent learnt from the others (DHT nodes, trackers,
     * peers' handshakes): what they really see.
     */
    @Volatile var externalIps: Map<String, String> = emptyMap()
        private set

    /** The route changed (VPN on or off): what was seen before no longer says anything. */
    fun forgetExternalIps() { externalIps = emptyMap() }

    override fun types(): IntArray = (kinds.keys + "SESSION_STATS").mapNotNull { n ->
        runCatching { AlertType.valueOf(n).swig() }.getOrNull()
    }.toIntArray()

    override fun alert(alert: Alert<*>) {
        runCatching {
            if (alert is SessionStatsAlert) {
                dhtSummaries()
                stats(alert)
            } else {
                write(alert)
            }
        }
    }

    private fun write(alert: Alert<*>) {
        if (alert is ExternalIpAlert) learnt(alert)
        val name = alert.type().name
        val kind = kinds[name] ?: return
        harmless(name, alert)?.let { (level, why) ->
            if (Journal.enabled(level, kind.tag)) {
                Journal.log(level, kind.tag, said(alert, name) + " · sans effet : $why", null, mapOf("alerte" to name.lowercase()))
            }
            return
        }
        if (!Journal.enabled(kind.level, kind.tag)) { watch(name, alert); return }
        val id = idOf(alert)
        // every answer one by one only when the category is in full detail (TRACE)
        if (alert is DhtReplyAlert && !Journal.enabled(Journal.Level.TRACE, kind.tag) && !dhtReplies.add(id ?: "session", alert.numPeers())) return
        val fields = buildMap<String, Any?> {
            put("alerte", name.lowercase())
            id?.let { put("torrent", it) }
        }
        Journal.log(kind.level, kind.tag, said(alert, name, id), null, fields)
        watch(name, alert)
    }

    /** The names of the torrents met, by short hash: asked to the session once, or once more after a new name. */
    private val names = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun idOf(alert: Alert<*>): String? =
        (alert as? TorrentAlert<*>)?.let { a -> runCatching { a.handle().swig().info_hashes().get_best().to_hex().take(ID_LENGTH) }.getOrNull() }

    /**
     * What the alert says, the name of its torrent (it starts with it) written as a name: a cleaned
     * report hides it even once the torrent is gone. A torrent already gone no longer says its name:
     * the whole message is written as one.
     */
    private fun said(alert: Alert<*>, type: String, id: String? = idOf(alert)): String {
        val message = runCatching { alert.message() }.getOrDefault(type)
        // a magnet whose name is not known yet: libtorrent says its hash
        if (alert !is TorrentAlert<*> || (id != null && message.startsWith(id))) return message
        val known = names[id.orEmpty()]?.takeIf { message.startsWith(it) }
        val name = known ?: runCatching { alert.handle().name }.getOrNull().orEmpty().also {
            if (names.size >= MOST_NAMES) names.clear()
            if (it.isNotBlank() && id != null) names[id] = it
        }
        return if (name.isNotBlank() && message.startsWith(name)) Journal.hidden(name) + message.substring(name.length) else Journal.hidden(message)
    }

    /** The errors that are none, with the level they are worth and why; null for every other alert. */
    private fun harmless(name: String, alert: Alert<*>): Pair<Journal.Level, String>? {
        if (name != "LISTEN_FAILED" && name != "TRACKER_ERROR") return null
        val message = runCatching { alert.message() }.getOrDefault("")
        return when {
            // DG-10: Android forbids apps to read the routing table (netlink), so libtorrent's route
            // listing fails once at start; the real listens (TCP/uTP, IPv4/IPv6) are not affected.
            name == "LISTEN_FAILED" && isRouteListingRefused(message) ->
                Journal.Level.INFO to "Android interdit aux applis de lire la table des routes, les écoutes réelles sont indiquées à part"

            // DG-56: said once per tracker, torrent and round on a network without IPv6: a detail, not an error
            name == "TRACKER_ERROR" && isNoRouteToTracker(message) ->
                Journal.Level.DEBUG to "pas de route pour cette adresse, les autres annonces sont indiquées à part"

            // DG-67: libtorrent cannot reach udp://….i2p trackers; the app announces to them itself
            name == "TRACKER_ERROR" && isAppAnnouncedI2pTracker((alert as? TrackerErrorAlert)?.trackerUrl().orEmpty()) ->
                Journal.Level.DEBUG to "tracker UDP d'I2P, l'appli y annonce elle-même (son état est dans la liste des trackers)"

            else -> null
        }
    }

    private fun learnt(alert: ExternalIpAlert) {
        val address = runCatching { alert.externalAddress() }.getOrNull() ?: return
        val text = address.toString()
        if (text.isNotBlank()) externalIps = externalIps + ((if (address.isV6) "v6" else "v4") to text)
    }

    private val dhtReplies = DhtReplyTally()

    /** DG-35: called with the session's counters, every few seconds. */
    private fun dhtSummaries() = dhtReplies.due().forEach { s ->
        Journal.log(Kind.DHT.level, Kind.DHT.tag, "Réponses de la DHT : ${s.replies} de plus en ${s.seconds} s, ${s.peers} pairs", null,
            mapOf("alerte" to "dht_reply", "torrent" to s.torrent))
    }

    /** Anomalies from alerts: corrupted parts in a row, failing trackers, libtorrent's own warnings. */
    private fun watch(name: String, alert: Alert<*>) {
        val id = idOf(alert) ?: "session"
        when (name) {
            "HASH_FAILED" -> Journal.tooOften("parties corrompues", id, "Parties corrompues en série sur le torrent $id : disque défaillant ou source empoisonnée", 5, 3_600_000)
            "PERFORMANCE" -> Journal.anomaly("libtorrent performance", runCatching { alert.message().substringAfterLast(':').trim() }.getOrDefault(""),
                "libtorrent signale une limite atteinte : ${said(alert, name)}")
            "FILE_ERROR" -> Journal.tooOften("erreurs disque", id, "Erreurs d'écriture répétées sur le torrent $id", 3, 600_000)
            "ALERTS_DROPPED" -> Journal.anomaly("alertes perdues", "libtorrent", "La file d'alertes de libtorrent a débordé : agrandir la file d'alertes (réglages avancés)")
        }
    }

    // ---- Session counters, once a minute while something runs ----

    private val metrics = listOf(
        "peer.num_peers_connected", "peer.num_peers_half_open", "peer.num_peers_up_interested", "peer.num_peers_down_interested",
        "peer.connect_timeouts", "peer.error_peers", "peer.disconnected_peers", "peer.num_banned_peers",
        "net.has_incoming_connections", "net.recv_bytes", "net.sent_bytes", "net.recv_failed_bytes", "net.recv_redundant_bytes",
        "ses.num_downloading_torrents", "ses.num_seeding_torrents", "ses.num_checking_torrents", "ses.num_stopped_torrents",
        "ses.num_queued_download_torrents", "ses.num_incoming_choke",
        "disk.queued_disk_jobs", "disk.num_running_disk_jobs", "disk.queued_write_bytes", "disk.disk_blocks_in_use",
        "disk.num_write_ops", "disk.num_read_ops", "disk.num_blocks_written", "disk.num_fenced_write",
        "dht.dht_nodes", "dht.dht_node_cache", "dht.dht_torrents", "dht.dht_allocated_observers",
        "utp.num_utp_connected", "utp.utp_packet_loss", "utp.utp_timeout",
        "sock_bufs.socket_send_size3", "picker.piece_picker_partial_loops", "net.limiter_up_queue", "net.limiter_down_queue",
    )
    private val indexes: List<Pair<String, Int>> by lazy {
        metrics.mapNotNull { m -> runCatching { libtorrent.find_metric_idx_ex(m) }.getOrNull()?.takeIf { it >= 0 }?.let { m to it } }
    }
    @Volatile private var lastStats = 0L
    private var zeroDhtSince = 0L

    private fun stats(a: SessionStatsAlert) {
        val now = System.currentTimeMillis()
        if (now - lastStats < 60_000 || !active()) return
        lastStats = now
        val values = indexes.associate { (n, i) -> n to runCatching { a.value(i) }.getOrDefault(-1) }
        Journal.log(Journal.Level.INFO, "BitTorrent", "Compteurs de session", null, values)
        // DHT empty for more than 10 minutes while torrents run (JR-40).
        val dht = values["dht.dht_nodes"] ?: -1
        if (dht == 0L) {
            if (zeroDhtSince == 0L) zeroDhtSince = now
            else if (now - zeroDhtSince > 600_000) Journal.anomaly("DHT vide", "bittorrent", "La DHT n'a aucun nœud depuis ${(now - zeroDhtSince) / 60_000} min : réseau filtré ou port bloqué")
        } else zeroDhtSince = 0L
        // Saturated disk queue (JR-41).
        val queued = values["disk.queued_write_bytes"] ?: 0
        if (queued > 64L * 1024 * 1024) Journal.anomaly("file disque saturée", "bittorrent", "${queued / 1048576} Mio attendent d'être écrits : stockage trop lent")
    }
}

/** libtorrent's « listen failed » that only says the route table could not be read (DG-10). */
internal fun isRouteListingRefused(message: String): Boolean = message.contains("[enum_route]")

/**
 * An announce the phone itself could not send for lack of a route (DG-56): from the IPv6 socket on a
 * network without IPv6, or skipped by libtorrent for that reason. It says nothing about the tracker.
 */
internal fun isNoRouteToTracker(message: String): Boolean =
    "skipping tracker announce (unreachable)" in message || ("[[::]:" in message && "Network is unreachable" in message)

/**
 * DG-67: a udp://….i2p tracker, which libtorrent cannot reach and tries anyway; the app announces
 * to it itself through I2P (I2pUdpTrackers), so libtorrent's failure says nothing about it.
 */
internal fun isAppAnnouncedI2pTracker(url: String): Boolean = I2pUdpTracker.parseUrl(url) != null

/** What becomes of each kind of alert in the log. */
private enum class Kind(val tag: String, val level: Journal.Level) {
    TRACKER_ERR("BitTorrent trackers", Journal.Level.WARN), TRACKER("BitTorrent trackers", Journal.Level.DEBUG),
    DHT_ERR("BitTorrent DHT", Journal.Level.WARN), DHT("BitTorrent DHT", Journal.Level.DEBUG),
    DISK_ERR("BitTorrent disque", Journal.Level.WARN), NET_ERR("BitTorrent réseau", Journal.Level.WARN),
    NET("BitTorrent réseau", Journal.Level.INFO), PEER("BitTorrent pairs", Journal.Level.DEBUG),
    PERF("BitTorrent", Journal.Level.WARN), TORRENT("BitTorrent", Journal.Level.DEBUG),
}

private const val ID_LENGTH = 8

/** As many names kept as a very long list of torrents. */
private const val MOST_NAMES = 5_000

private val kinds: Map<String, Kind> = buildMap {
    listOf("TRACKER_ERROR", "TRACKER_WARNING", "SCRAPE_FAILED").forEach { put(it, Kind.TRACKER_ERR) }
    listOf("TRACKER_REPLY", "TRACKER_ANNOUNCE", "SCRAPE_REPLY").forEach { put(it, Kind.TRACKER) }
    listOf("DHT_ERROR").forEach { put(it, Kind.DHT_ERR) }
    listOf("DHT_BOOTSTRAP", "DHT_REPLY").forEach { put(it, Kind.DHT) }
    listOf("HASH_FAILED", "FILE_ERROR", "FASTRESUME_REJECTED", "STORAGE_MOVED_FAILED", "FILE_RENAME_FAILED", "TORRENT_DELETE_FAILED", "METADATA_FAILED", "OVERSIZED_FILE")
        .forEach { put(it, Kind.DISK_ERR) }
    listOf("LISTEN_FAILED", "PORTMAP_ERROR", "UDP_ERROR", "SESSION_ERROR", "LSD_ERROR", "ALERTS_DROPPED").forEach { put(it, Kind.NET_ERR) }
    listOf("LISTEN_SUCCEEDED", "PORTMAP", "EXTERNAL_IP").forEach { put(it, Kind.NET) }
    listOf("PEER_BAN", "PEER_ERROR", "PEER_BLOCKED", "INVALID_REQUEST").forEach { put(it, Kind.PEER) }
    put("PERFORMANCE", Kind.PERF)
    listOf("TORRENT_CHECKED", "TORRENT_PAUSED", "TORRENT_RESUMED", "STORAGE_MOVED", "FILE_COMPLETED", "URL_SEED").forEach { put(it, Kind.TORRENT) }
}

/** Whether [AlertJournal] writes this alert itself: the engine's raw « libtorrent » line would only repeat it (DG-35). */
internal fun writtenByAlertJournal(type: String): Boolean = kinds[type]?.let { Journal.enabled(it.level, it.tag) } == true
