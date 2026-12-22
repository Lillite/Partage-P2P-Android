package fr.lillite.partage.bittorrent.qbtapi

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** transfer/info and the server_state of sync/maindata (LE-16, LE-17). */
object QbtServer {
    fun transferInfo(ctx: QbtContext): JsonObject {
        val st = ctx.engine.stats.value
        val s = ctx.engine.settings
        return buildJsonObject {
            put("dl_info_speed", st.downloadRate)
            put("dl_info_data", st.sessionDownload)
            put("up_info_speed", st.uploadRate)
            put("up_info_data", st.sessionUpload)
            put("dl_rate_limit", (if (s.altSpeed) s.altDownloadLimit else s.downloadLimit).coerceAtLeast(0))
            put("up_rate_limit", (if (s.altSpeed) s.altUploadLimit else s.uploadLimit).coerceAtLeast(0))
            put("dht_nodes", st.dhtNodes)
            put("connection_status", connection(ctx))
        }
    }

    fun state(ctx: QbtContext): JsonObject {
        val st = ctx.engine.stats.value
        val s = ctx.engine.settings
        val base = transferInfo(ctx)
        return JsonObject(
            base + buildJsonObject {
                put("alltime_dl", st.allTimeDownload)
                put("alltime_ul", st.allTimeUpload)
                put("global_ratio", "%.2f".format(java.util.Locale.ROOT, st.allTimeRatio))
                put("free_space_on_disk", runCatching { ctx.engine.freeSpace() }.getOrDefault(0L))
                put("queueing", s.queueing)
                put("use_alt_speed_limits", s.altSpeed)
                put("refresh_interval", REFRESH_MS)
                put("total_peer_connections", st.peers)
                put("total_wasted_session", st.wasted)
                put("queued_io_jobs", st.diskReadQueue + st.diskWriteQueue)
                // removed in Web API 2.15.0 (subcategories always on): left out, like qBittorrent 5.3
                put("session_state", ctx.engine.pausedNow())
                // the disk cache figures qBittorrent 5 still sends; libtorrent 2 has no read cache, like qBittorrent
                put("average_time_queue", 0)
                put("queued_tracker_announces", 0)
                put("read_cache_hits", "0")
                put("read_cache_overload", "0")
                put("write_cache_overload", "0")
                put("request_latency", 0)
                put("total_buffers_size", 0)
                put("total_queued_size", 0)
                put("last_external_address_v4", ctx.engine.externalIps.firstOrNull { '.' in it }.orEmpty())
                put("last_external_address_v6", ctx.engine.externalIps.firstOrNull { ':' in it }.orEmpty())
            },
        )
    }

    private fun connection(ctx: QbtContext): String = when {
        !ctx.engine.isRunning -> "disconnected"
        ctx.engine.stats.value.peers > 0 || ctx.engine.dhtRunning() -> "connected"
        else -> "firewalled"
    }

    private const val REFRESH_MS = 1500
}
