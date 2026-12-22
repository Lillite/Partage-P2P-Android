package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.i18n.Texts
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap

/*
 * What the torrent detail adds in lot 1b besides its files: the torrent's own log (LB-13), its
 * rate graph (LB-12), the peers' sorting and card (LB-18), the swarm view (LB-26), sources per
 * origin (LB-29), advanced counters (LB-25), the time left to the ratio (LB-22) and the report
 * (LB-24). Pure, except the two small per-torrent stores fed by the engine.
 */

/** One line of a torrent's own log; [seq] is unique in the app run, so a list can key on it. */
data class TorrentLogLine(val time: Long, val error: Boolean, val text: String, val seq: Long = 0)

/** The last [max] lines of each torrent (LB-13), kept while the app runs. */
class TorrentLog(private val max: Int = 500) {
    private val lines = ConcurrentHashMap<String, ArrayDeque<TorrentLogLine>>()
    private val counter = java.util.concurrent.atomic.AtomicLong()

    fun add(id: String, text: String, error: Boolean = false, time: Long = System.currentTimeMillis()) {
        if (id.isEmpty()) return
        val q = lines.getOrPut(id) { ArrayDeque() }
        synchronized(q) {
            q.addLast(TorrentLogLine(time, error, text, counter.incrementAndGet()))
            while (q.size > max) q.removeFirst()
        }
    }

    /** Newest first. */
    fun of(id: String, errorsOnly: Boolean = false): List<TorrentLogLine> {
        val q = lines[id] ?: return emptyList()
        return synchronized(q) { q.toList() }.asReversed().filter { !errorsOnly || it.error }
    }

    fun forget(id: String) { lines.remove(id) }
}

/**
 * Each torrent's rates (LB-12): the last 120 seconds one by one, and the last 60 minutes by
 * minute averages. Memory is bounded: idle torrents keep only their minutes.
 */
class TorrentRates {
    data class Point(val time: Long, val down: Long, val up: Long)

    private class Series {
        val seconds = ArrayDeque<Point>()
        val minutes = ArrayDeque<Point>()
        var minuteStart = 0L
        var sumDown = 0L
        var sumUp = 0L
        var count = 0
    }

    private val all = ConcurrentHashMap<String, Series>()

    fun sample(id: String, down: Long, up: Long, now: Long = System.currentTimeMillis()) {
        val s = all.getOrPut(id) { Series() }
        synchronized(s) {
            s.seconds.addLast(Point(now, down, up))
            while (s.seconds.size > SECONDS) s.seconds.removeFirst()
            if (s.minuteStart == 0L) s.minuteStart = now
            s.sumDown += down; s.sumUp += up; s.count++
            if (now - s.minuteStart >= MINUTE) {
                s.minutes.addLast(Point(s.minuteStart, s.sumDown / s.count, s.sumUp / s.count))
                while (s.minutes.size > MINUTES) s.minutes.removeFirst()
                s.minuteStart = now; s.sumDown = 0; s.sumUp = 0; s.count = 0
            }
            // a torrent idle for its whole second window drops it: only its minutes stay
            if (s.seconds.size == SECONDS && s.seconds.all { it.down == 0L && it.up == 0L }) s.seconds.clear()
        }
    }

    fun seconds(id: String): List<Point> = all[id]?.let { s -> synchronized(s) { s.seconds.toList() } } ?: emptyList()
    fun minutes(id: String): List<Point> = all[id]?.let { s -> synchronized(s) { s.minutes.toList() } } ?: emptyList()

    /** Drops torrents no longer in the list. */
    fun keepOnly(ids: Set<String>) { all.keys.retainAll(ids) }

    /** Average upload rate over the last hour (minutes), else the last seconds; for LB-22. */
    fun averageUp(id: String): Long {
        val m = minutes(id)
        val pts = m.ifEmpty { seconds(id) }
        return if (pts.isEmpty()) 0L else pts.sumOf { it.up } / pts.size
    }

    companion object {
        const val SECONDS = 120
        const val MINUTES = 60
        private const val MINUTE = 60_000L
    }
}

/** Sorting and filtering of a torrent's peers (LB-18). */
object PeerSort {
    enum class By(private val labelKey: String) {
        ORIGINAL("bt.by.original.label"),
        RATE("bt.btTorrentExtras.debit"),
        DOWN("bt.btTorrentExtras.reception"),
        UP("bt.btTorrentExtras.envoi"),
        CLIENT("bt.by.client.label"),
        PROGRESS("bt.by.progress.label"),
        TRANSPORT("bt.by.transport.label"),
        ADDRESS("bt.by.address.label"),
        ;

        val label: String get() = Texts.get(labelKey)
    }

    fun apply(peers: List<PeerRow>, by: By, query: String = "", country: (PeerRow) -> String = { "" }): List<PeerRow> {
        val q = query.trim()
        val kept = if (q.isEmpty()) peers else peers.filter { p ->
            p.address.contains(q, true) || p.client.contains(q, true) || p.connection.contains(q, true) ||
                p.source.contains(q, true) || country(p).contains(q, true)
        }
        return when (by) {
            By.ORIGINAL -> kept
            By.RATE -> kept.sortedByDescending { it.downRate.toLong() + it.upRate }
            By.DOWN -> kept.sortedByDescending { it.downRate }
            By.UP -> kept.sortedByDescending { it.upRate }
            By.CLIENT -> kept.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.client })
            By.PROGRESS -> kept.sortedByDescending { it.progress }
            By.TRANSPORT -> kept.sortedBy { it.connection }
            By.ADDRESS -> kept.sortedBy { it.address }
        }
    }

    /** The meaning of each flag the peer shows, for its card. */
    fun explain(flags: String): List<String> {
        val legend = PeerFlags.legend.toMap()
        return flags.split(' ').filter { it.isNotEmpty() }.mapNotNull { f -> legend[f]?.let { "$f : $it" } }
    }
}

/** Peers counted by where they came from (LB-29). A peer may come from several sources. */
data class PeerSources(val tracker: Int, val dht: Int, val pex: Int, val lsd: Int, val incoming: Int) {
    companion object {
        fun of(peers: List<PeerRow>): PeerSources {
            fun n(word: String) = peers.count { word in it.source.split(", ") }
            return PeerSources(n("tracker"), n("DHT"), n("PEX"), n("LSD"), n("entrant"))
        }
    }
}

/** Per-torrent switches of the peer sources (LB-29) and I2P (LB-27). */
data class TorrentSourceFlags(
    /** This torrent's own choice (not disabled); the DHT also needs [dhtGeneral]. */
    val dht: Boolean,
    val pex: Boolean,
    val lsd: Boolean,
    val i2pOnly: Boolean,
    val isPrivate: Boolean,
    /** The general DHT setting. */
    val dhtGeneral: Boolean = true,
    /** Every tracker is on I2P: the I2P mark cannot be taken off. */
    val i2pTrackersOnly: Boolean = false,
) {
    /** On a private torrent the three stay off whatever is asked (LB-33). */
    val canChange: Boolean get() = !isPrivate
}

/** The swarm view (LB-26): which part of the torrent each peer has, a row per peer. */
object SwarmView {
    data class Line(val address: String, val client: String, val cells: FloatArray)

    /** [havePieces]: one bitfield per peer, true = the peer has the piece. */
    fun of(peers: List<Pair<PeerRow, BooleanArray>>, cells: Int = 80, maxPeers: Int = 40): List<Line> =
        peers.sortedByDescending { it.first.progress }.take(maxPeers).map { (p, have) ->
            val n = have.size
            val c = minOf(cells, n).coerceAtLeast(1)
            val out = FloatArray(c)
            val count = IntArray(c)
            for (i in 0 until n) {
                val k = (i.toLong() * c / n).toInt()
                count[k]++
                if (have[i]) out[k] += 1f
            }
            for (k in 0 until c) out[k] = if (count[k] == 0) 0f else out[k] / count[k]
            Line(p.address, p.client, out)
        }
}

/** Counters libtorrent keeps for the torrent, shown in « Avancé » (LB-25). */
data class TorrentAdvanced(
    val failedBytes: Long,
    val redundantBytes: Long,
    val wastedBytes: Long,
    val secondsSinceUpload: Long,
    val secondsSinceDownload: Long,
    val connectCandidates: Int,
    val connections: Int,
    val connectionsLimit: Int,
    val uploadsLimit: Int,
    val downloadLimit: Int,
    val uploadLimit: Int,
    val superSeeding: Boolean,
    val firstLast: Boolean,
    val sources: TorrentSourceFlags,
    val comment: String,
    val creator: String,
    /** Seconds since 1970, 0 = unknown. */
    val createdAt: Long,
    val source: String,
)

/**
 * Time left before the torrent reaches [targetRatio] (LB-22), at the average upload rate, or null
 * when it never will (nothing sent lately) or no target. Zero when it is reached already.
 */
@Suppress("ReturnCount") // each case without an answer says why
fun secondsToRatio(uploaded: Long, downloaded: Long, size: Long, targetRatio: Float, averageUpRate: Long): Long? {
    if (targetRatio <= 0f) return null
    val base = if (downloaded > 0) downloaded else size
    if (base <= 0) return null
    val missing = (targetRatio * base).toLong() - uploaded
    if (missing <= 0) return 0
    if (averageUpRate <= 0) return null
    return missing / averageUpRate
}

/**
 * The torrent's full report (LB-24), plain text to copy or share. Peer addresses are masked
 * unless [withAddresses]: the report may be pasted in a forum.
 */
object TorrentReport {
    @Suppress("CyclomaticComplexMethod") // one line per optional field
    fun text(t: BtTorrent, d: BtDetail, adv: TorrentAdvanced?, withAddresses: Boolean = false, size: (Long) -> String = { "$it o" }): String = buildString {
        appendLine(Texts.get("bt.btTorrentExtras.rapportTorrent", t.name))
        appendLine(Texts.get("bt.btTorrentExtras.etat", t.state, (t.progress * 100).toInt()))
        appendLine(Texts.get("bt.btTorrentExtras.tailleVoulus", size(t.totalWanted), size(t.totalSize)))
        appendLine(Texts.get("bt.btTorrentExtras.recuEnvoyeRatio", size(t.downloadedTotal), size(t.uploadedTotal)).format(java.util.Locale.ROOT, t.ratio))
        appendLine(Texts.get("bt.btTorrentExtras.pairsConnectesDont", t.peers, t.seeds, t.totalSeedsInSwarm, t.totalPeersInSwarm))
        appendLine(Texts.get("bt.btTorrentExtras.pieces", d.piecesHave, d.pieces, size(d.pieceLength.toLong())))
        d.v1Hash?.let { appendLine("Empreinte v1 : $it") }
        d.v2Hash?.let { appendLine("Empreinte v2 : $it") }
        appendLine(Texts.get("bt.btTorrentExtras.prive", if (t.isPrivate) "oui" else "non"))
        if (adv != null) {
            if (adv.comment.isNotBlank()) appendLine("Commentaire : ${adv.comment}")
            if (adv.creator.isNotBlank()) appendLine(Texts.get("bt.btTorrentExtras.cree", adv.creator))
            if (adv.source.isNotBlank()) appendLine("Source : ${adv.source}")
            appendLine(Texts.get("bt.btTorrentExtras.octetsRatesRedondants", size(adv.failedBytes), size(adv.redundantBytes)))
        }
        t.error?.let { appendLine(Texts.get("bt.btTorrentExtras.erreur", it)) }
        appendLine()
        appendLine(Texts.get("bt.btTorrentExtras.fichiers", d.files.size))
        d.files.forEach { appendLine("- ${it.path} · ${size(it.size)} · ${(it.progress * 100).toInt()} % · ${it.priority.label}") }
        appendLine()
        appendLine("Trackers (${d.trackers.size}) :")
        // a tracker address may carry a passkey: only its host, and nothing of a private one
        d.trackers.forEach {
            val state = Texts.get(if (it.working) "bt.torrentReport.fonctionne" else if (it.updating) "bt.torrentReport.enCours" else "bt.torrentReport.repondPas")
            appendLine(Texts.get("bt.btTorrentExtras.text", trackerShown(it.url, t.isPrivate, withAddresses), state, if (it.message.isNotBlank()) " · " + it.message else ""))
        }
        appendLine()
        appendLine(Texts.get("bt.btTorrentExtras.pairs", d.peers.size))
        d.peers.forEach { p ->
            val who = if (withAddresses) p.address else maskAddress(p.address)
            appendLine("- $who · ${p.client} · ${p.connection} · ${(p.progress * 100).toInt()} % · ${p.flags}")
        }
    }

    fun trackerShown(url: String, isPrivate: Boolean, full: Boolean): String = when {
        full -> url
        isPrivate -> Texts.get("bt.btTorrentExtras.trackerPrive")
        else -> url.substringBefore("://", "").let { if (it.isEmpty()) "" else "$it://" } + NetBadge.host(url)
    }

    /** « 203.0.113.45:6881 » → « 203.0.x.x » ; IPv6 keeps its first two groups. */
    fun maskAddress(address: String): String {
        val host = if (address.startsWith("[")) address.substringAfter('[').substringBefore(']') else address.substringBeforeLast(':', address)
        return when {
            host.count { it == '.' } == 3 -> host.split('.').take(2).joinToString(".") + ".x.x"
            ':' in host -> host.split(':').take(2).joinToString(":") + ":…"
            else -> "…"
        }
    }
}

/** Fields of the .torrent outside the file list (LB-11): comment, creator, date, source. */
data class TorrentFields(val comment: String = "", val creator: String = "", val createdAt: Long = 0, val source: String = "") {
    companion object {
        /** Read from the bencoded .torrent; « .utf-8 » variants win, as clients write them. Never throws. */
        fun of(torrent: ByteArray): TorrentFields = runCatching {
            @Suppress("UNCHECKED_CAST")
            val top = fr.lillite.partage.bittorrent.i2p.Bencode.decode(torrent, 64) as Map<String, Any>
            fun text(m: Map<String, Any>?, k: String): String =
                ((m?.get("$k.utf-8") ?: m?.get(k)) as? ByteArray)?.toString(Charsets.UTF_8)?.trim().orEmpty()

            @Suppress("UNCHECKED_CAST")
            val info = top["info"] as? Map<String, Any>
            TorrentFields(
                comment = text(top, "comment"),
                creator = text(top, "created by"),
                createdAt = (top["creation date"] as? Long)?.takeIf { it > 0 } ?: 0,
                source = text(info, "source"),
            )
        }.getOrDefault(TorrentFields())
    }
}
