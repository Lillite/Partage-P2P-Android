package fr.lillite.partage.bittorrent.qbtapi

import fr.lillite.partage.bittorrent.BtTorrent
import fr.lillite.partage.bittorrent.FilePriority
import fr.lillite.partage.bittorrent.FileRow
import fr.lillite.partage.bittorrent.PeerRow
import fr.lillite.partage.bittorrent.TrackerRow
import fr.lillite.partage.core.TransferState
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The app's torrents as qBittorrent 5.3 (Web API 2.16) writes them (LE-17, LE-18): same field
 * names, same units (bytes, bytes per second, seconds, Unix seconds), same state names.
 */
object QbtJson {
    /** qBittorrent's « unlimited » and « no ETA » (8640000 s = 100 days). */
    const val NO_ETA = 8_640_000L

    /** LE-18: qBittorrent 5 state names (stoppedDL/UP; 4.x said pausedDL/UP). */
    fun state(t: BtTorrent, forced: Boolean = false): String {
        val done = t.progress >= 1f || t.state == TransferState.SEEDING || t.state == TransferState.FINISHED
        return when (t.state) {
            TransferState.ERROR -> if (t.error.orEmpty().contains("introuvable", ignoreCase = true)) "missingFiles" else "error"
            TransferState.METADATA -> if (forced) "forcedMetaDL" else "metaDL"
            TransferState.SEEDING -> seedingState(t, forced)
            TransferState.DOWNLOADING -> if (forced) "forcedDL" else "downloading"
            TransferState.STALLED -> "stalledDL"
            else -> waitingState(t.state, done)
        }
    }

    /** One row of torrents/info and of sync/maindata (LE-17, LE-18). */
    fun info(t: BtTorrent, extra: TorrentExtra): JsonObject = JsonObject(first(t, extra) + second(t, extra))

    private fun first(t: BtTorrent, extra: TorrentExtra) = buildJsonObject {
        put("hash", t.qbtHash)
        put("infohash_v1", t.v1Hash.orEmpty())
        put("infohash_v2", if (t.id.length == 64) t.id else "")
        put("name", t.name)
        put("magnet_uri", extra.magnet)
        put("size", t.totalWanted)
        put("total_size", t.totalSize)
        put("progress", t.progress.toDouble())
        put("dlspeed", t.downRate)
        put("upspeed", t.upRate)
        put("priority", if (t.queuePosition < 0) 0 else t.queuePosition + 1)
        put("num_seeds", t.seeds)
        put("num_complete", t.totalSeedsInSwarm)
        put("num_leechs", (t.peers - t.seeds).coerceAtLeast(0))
        put("num_incomplete", t.totalPeersInSwarm)
        put("ratio", t.ratio.toDouble())
        put("eta", t.etaSeconds ?: NO_ETA)
        put("state", state(t, extra.forced))
        put("seq_dl", t.sequential)
        put("f_l_piece_prio", extra.firstLast)
        put("category", t.category)
        put("tags", t.tags.sorted().joinToString(", "))
        put("super_seeding", extra.superSeeding)
        put("force_start", extra.forced)
        put("save_path", t.savePath)
        put("download_path", "")
        put("content_path", extra.contentPath.ifEmpty { joinPath(t.savePath, t.name) })
        put("root_path", extra.contentPath.ifEmpty { joinPath(t.savePath, t.name) })
    }

    private fun second(t: BtTorrent, extra: TorrentExtra) = buildJsonObject {
        val sec = { ms: Long -> if (ms <= 0) -1L else ms / 1000 }
        put("added_on", sec(t.addedAt))
        put("completion_on", sec(t.completedAt))
        put("tracker", extra.tracker)
        put("trackers_count", extra.trackersCount)
        put("dl_limit", extra.downLimit.limit())
        put("up_limit", extra.upLimit.limit())
        put("downloaded", t.downloadedTotal)
        put("uploaded", t.uploadedTotal)
        put("downloaded_session", extra.downSession)
        put("uploaded_session", extra.upSession)
        put("amount_left", (t.totalWanted - t.wantedDone).coerceAtLeast(0))
        put("completed", t.wantedDone)
        put("max_ratio", extra.ratioLimit ?: -1.0)
        put("max_seeding_time", extra.seedMinutes ?: -1)
        put("ratio_limit", extra.ratioLimit ?: -2.0)
        put("seeding_time_limit", extra.seedMinutes ?: -2)
        put("inactive_seeding_time_limit", -2)
        put("max_inactive_seeding_time", -1)
        put("seen_complete", sec(extra.seenComplete))
        put("last_activity", sec(extra.lastActivity))
        put("time_active", t.activeSeconds)
        put("seeding_time", t.seedingSeconds)
        put("auto_tmm", t.category.isNotEmpty() && extra.autoTmm)
        put("availability", extra.availability)
        put("private", t.isPrivate)
        put("has_metadata", t.state != TransferState.METADATA)
        put("comment", extra.comment)
        put("popularity", 0.0)
        put("reannounce", extra.reannounceIn)
        // Web API 2.11.7, 2.12.0, 2.15.3, 2.17.0
        put("has_tracker_warning", false)
        put("has_tracker_error", t.state == TransferState.ERROR && extra.trackersCount > 0 && extra.tracker.isEmpty())
        put("has_other_announce_error", false)
        put("share_limit_action", "Default")
        put("share_limits_mode", "Default")
        put("error", if (t.state == TransferState.ERROR) t.error.orEmpty() else "")
    }

    /** Everything a row needs that the cheap snapshot does not carry. */
    data class TorrentExtra(
        val magnet: String = "",
        val forced: Boolean = false,
        val firstLast: Boolean = false,
        val superSeeding: Boolean = false,
        val contentPath: String = "",
        val tracker: String = "",
        val trackersCount: Int = 0,
        val downLimit: Int = 0,
        val upLimit: Int = 0,
        val downSession: Long = 0,
        val upSession: Long = 0,
        val ratioLimit: Double? = null,
        val seedMinutes: Int? = null,
        val seenComplete: Long = 0,
        val lastActivity: Long = 0,
        val autoTmm: Boolean = false,
        val availability: Double = -1.0,
        val comment: String = "",
        val reannounceIn: Long = 0,
    )

    /** LE-18: torrents/files, priorities as qBittorrent writes them (0 skip, 1 normal, 6 high, 7 max). */
    fun file(f: FileRow, pieceRange: Pair<Int, Int>): JsonObject = buildJsonObject {
        put("index", f.index)
        put("name", f.path)
        put("size", f.size)
        put("progress", f.progress.toDouble())
        put("priority", priority(f.priority))
        put("is_seed", f.progress >= 1f)
        putJsonArrayOf("piece_range", listOf(pieceRange.first, pieceRange.second))
        put("availability", f.availability.toDouble())
    }

    fun priority(p: FilePriority): Int = when (p) {
        FilePriority.SKIP -> 0
        FilePriority.LOW, FilePriority.NORMAL -> 1
        FilePriority.HIGH -> 6
        FilePriority.MAX -> 7
    }

    fun priorityOf(qbt: Int): FilePriority? = when (qbt) {
        0 -> FilePriority.SKIP
        1 -> FilePriority.NORMAL
        6 -> FilePriority.HIGH
        7 -> FilePriority.MAX
        else -> null
    }

    /** LE-18: torrents/trackers; status 0 disabled, 1 not contacted, 2 working, 3 updating, 4 not working. */
    fun tracker(t: TrackerRow): JsonObject = buildJsonObject {
        put("url", t.url)
        put("status", trackerStatus(t))
        put("tier", t.tier)
        put("num_peers", t.incomplete)
        put("num_seeds", t.complete)
        put("num_leeches", t.incomplete)
        put("num_downloaded", t.downloaded)
        put("msg", t.message)
    }

    private fun trackerStatus(t: TrackerRow): Int = when {
        t.updating -> 3
        t.working -> 2
        t.fails > 0 -> 4
        else -> 1
    }

    /** LE-17: sync/torrentPeers, one peer under its « ip:port » key. */
    fun peer(p: PeerRow): JsonObject = buildJsonObject {
        put("ip", p.address.substringBeforeLast(':').trim('[', ']'))
        put("port", p.address.substringAfterLast(':').toIntOrNull() ?: 0)
        put("client", p.client)
        put("connection", p.connection)
        put("flags", p.flags)
        put("flags_desc", p.encryption)
        put("progress", p.progress.toDouble())
        put("dl_speed", p.downRate)
        put("up_speed", p.upRate)
        put("downloaded", p.downloaded)
        put("uploaded", p.uploaded)
        put("relevance", p.progress.toDouble())
        put("files", "")
        put("country", "")
        put("country_code", "")
        put("peer_id_client", p.client)
    }
}

private fun seedingState(t: BtTorrent, forced: Boolean) = when {
    forced -> "forcedUP"
    t.upRate > 0 -> "uploading"
    else -> "stalledUP"
}

/** Checking, queued and stopped: the same name ending in UP once complete, DL before. */
private fun waitingState(s: TransferState, done: Boolean): String {
    val base = when (s) {
        TransferState.CHECKING -> "checking"
        TransferState.QUEUED -> "queued"
        else -> "stopped"
    }
    return base + if (done) "UP" else "DL"
}

private fun Int.limit(): Int = if (this <= 0) -1 else this

private fun joinPath(dir: String, name: String) = if (dir.endsWith('/')) dir + name else "$dir/$name"

private fun kotlinx.serialization.json.JsonObjectBuilder.putJsonArrayOf(key: String, values: List<Int>) {
    put(key, kotlinx.serialization.json.JsonArray(values.map { kotlinx.serialization.json.JsonPrimitive(it) }))
}
