package fr.lillite.partage.bittorrent.qbtapi

import fr.lillite.partage.bittorrent.BtDetail
import fr.lillite.partage.bittorrent.BtTorrent
import fr.lillite.partage.bittorrent.web.HttpError
import fr.lillite.partage.bittorrent.web.HttpRequest
import fr.lillite.partage.bittorrent.web.HttpResponse
import fr.lillite.partage.bittorrent.web.Right
import fr.lillite.partage.bittorrent.web.Route
import fr.lillite.partage.bittorrent.web.Router
import fr.lillite.partage.core.TransferState
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** torrents/ reads of the qBittorrent Web API (LE-18, LE-21). */
object QbtTorrentsRead {
    private const val API = QbtAppRoutes.API

    fun routes(ctx: QbtContext): List<Route> = listOf(
        Route(Router.GET_POST, "$API/torrents/info", Right.READ) { r, _ -> HttpResponse.json(JsonArray(info(ctx, r)).toString()) },
        Route(Router.GET_POST, "$API/torrents/properties", Right.READ) { r, _ -> HttpResponse.json(properties(ctx, ctx.one(r)).toString()) },
        Route(Router.GET_POST, "$API/torrents/trackers", Right.READ) { r, _ -> HttpResponse.json(trackers(ctx, ctx.one(r)).toString()) },
        Route(Router.GET_POST, "$API/torrents/webseeds", Right.READ) { r, _ ->
            val d = detail(ctx, ctx.one(r))
            HttpResponse.json(JsonArray(d.webSeeds.map { JsonObject(mapOf("url" to JsonPrimitive(it))) }).toString())
        },
        Route(Router.GET_POST, "$API/torrents/files", Right.READ) { r, _ -> HttpResponse.json(files(ctx, ctx.one(r), r).toString()) },
        Route(Router.GET_POST, "$API/torrents/pieceStates", Right.READ) { r, _ ->
            val p = ctx.engine.pieceStates(ctx.one(r).id) ?: IntArray(0)
            HttpResponse.json(JsonArray(p.map { JsonPrimitive(it) }).toString())
        },
        Route(Router.GET_POST, "$API/torrents/pieceHashes", Right.READ) { r, _ ->
            val p = ctx.engine.pieceHashes(ctx.one(r).id).orEmpty()
            HttpResponse.json(JsonArray(p.map { JsonPrimitive(it) }).toString())
        },
        Route(Router.GET_POST, "$API/torrents/export", Right.READ) { r, c ->
            val t = ctx.one(r)
            // a private torrent's file holds the passkey of its tracker: read-only callers never get it
            if (t.isPrivate && c?.full != true) throw HttpError(403, "Torrent privé : réservé au compte complet")
            val bytes = ctx.engine.exportTorrent(t.id) ?: throw HttpError(409, "Métadonnées pas encore reçues")
            HttpResponse.bytes("application/x-bittorrent", bytes)
        },
        Route(Router.GET_POST, "$API/torrents/categories", Right.READ) { _, _ ->
            HttpResponse.json(JsonObject(categoriesJson(ctx)).toString())
        },
        Route(Router.GET_POST, "$API/torrents/tags", Right.READ) { _, _ -> HttpResponse.json(JsonArray(ctx.allTags().map { JsonPrimitive(it) }).toString()) },
        Route(Router.GET_POST, "$API/torrents/count", Right.READ) { _, _ -> HttpResponse.text(200, ctx.torrents().size.toString()) },
    )

    fun categoriesJson(ctx: QbtContext): Map<String, JsonObject> = ctx.categories().mapValues { (name, path) ->
        buildJsonObject {
            put("name", name)
            put("savePath", path)
            // null since Web API 2.11.10: the app has no separate download folder per category
            put("downloadPath", JsonNull)
        }
    }

    /** LE-18: the filters, sort and paging of torrents/info. */
    fun info(ctx: QbtContext, r: HttpRequest): List<JsonObject> {
        val wanted = r.param("hashes")?.takeIf { it.isNotBlank() }?.let { ctx.pick(r) } ?: ctx.torrents()
        val keep = keeps(r)
        val rows = wanted.asSequence()
            .filter(keep)
            .map { t ->
                val row = QbtJson.info(t, ctx.extra(t))
                // includeFiles (Web API 2.11.8): each row carries what torrents/files gives
                if (r.param("includeFiles") == "true") JsonObject(row + ("files" to files(ctx, t, r, all = true))) else row
            }
            .toList()
        val sorted = r.param("sort")?.let { key -> rows.sortedWith(SortBy(key)) } ?: rows
        val ordered = if (r.param("reverse") == "true") sorted.reversed() else sorted
        val offset = r.param("offset")?.toIntOrNull()?.let { if (it < 0) (ordered.size + it).coerceAtLeast(0) else it } ?: 0
        val limit = r.param("limit")?.toIntOrNull()?.takeIf { it > 0 } ?: Int.MAX_VALUE
        return ordered.drop(offset).take(limit)
    }

    /** Numbers as numbers, text without case, missing fields first (like qBittorrent's web page). */
    private class SortBy(private val key: String) : Comparator<JsonObject> {
        override fun compare(a: JsonObject, b: JsonObject): Int {
            val x = a[key] as? JsonPrimitive
            val y = b[key] as? JsonPrimitive
            val nx = x?.takeIf { !it.isString }?.content?.toDoubleOrNull()
            val ny = y?.takeIf { !it.isString }?.content?.toDoubleOrNull()
            return when {
                x == null || y == null -> (if (x == null) 0 else 1) - (if (y == null) 0 else 1)
                nx != null && ny != null -> nx.compareTo(ny)
                else -> x.content.lowercase().compareTo(y.content.lowercase())
            }
        }
    }

    /** What a filter looks at in a row. */
    private class Look(t: BtTorrent) {
        val done = t.progress >= 1f
        val active = t.downRate > 0 || t.upRate > 0
        val stopped = t.state == TransferState.PAUSED || t.state == TransferState.FINISHED
        val idle = !active && !stopped
        val state = t.state
    }

    /** qBittorrent's filter names (LE-18); « paused » and « resumed » are the 4.x names of stopped and running. */
    private val FILTERS: Map<String, (Look) -> Boolean> = mapOf(
        "all" to { _ -> true },
        "downloading" to { l -> !l.done && !l.stopped },
        "seeding" to { l -> l.state == TransferState.SEEDING },
        "completed" to { l -> l.done },
        "stopped" to { l -> l.stopped },
        "paused" to { l -> l.stopped },
        "running" to { l -> !l.stopped },
        "resumed" to { l -> !l.stopped },
        "active" to { l -> l.active },
        "inactive" to { l -> !l.active },
        "stalled" to { l -> l.idle },
        "stalled_uploading" to { l -> l.done && l.idle },
        "stalled_downloading" to { l -> !l.done && l.idle },
        "checking" to { l -> l.state == TransferState.CHECKING },
        "errored" to { l -> l.state == TransferState.ERROR },
        // the app moves files at once, never as a lasting state
        "moving" to { _ -> false },
    )

    fun matches(filter: String, t: BtTorrent): Boolean = FILTERS[filter]?.invoke(Look(t)) ?: true

    /** category, tag (empty = untagged), private, filter. */
    private fun keeps(r: HttpRequest): (BtTorrent) -> Boolean {
        val category = r.param("category")
        val tag = r.param("tag")
        val private = r.param("private")?.toBooleanStrictOrNull()
        val filter = r.param("filter").orEmpty().ifEmpty { "all" }
        val tagged = { t: BtTorrent -> if (tag.isNullOrEmpty()) t.tags.isEmpty() else tag in t.tags }
        return { t ->
            (category == null || t.category == category) && (tag == null || tagged(t)) &&
                (private == null || t.isPrivate == private) && matches(filter, t)
        }
    }

    private fun average(bytes: Long, seconds: Long): Long = if (seconds > 0) bytes / seconds else 0

    private fun noneIfZero(v: Int): Int = if (v <= 0) -1 else v

    private fun detail(ctx: QbtContext, t: BtTorrent): BtDetail = ctx.engine.detail(t.id) ?: throw HttpError(404, "Torrent introuvable")

    private fun properties(ctx: QbtContext, t: BtTorrent): JsonObject {
        val d = ctx.engine.detail(t.id)
        val e = ctx.extra(t)
        val adv = ctx.engine.advanced(t.id)
        val sec = { ms: Long -> if (ms <= 0) -1L else ms / 1000 }
        return buildJsonObject {
            put("save_path", t.savePath)
            put("download_path", "")
            put("creation_date", adv?.createdAt?.takeIf { it > 0 } ?: -1L)
            put("piece_size", d?.pieceLength ?: -1)
            put("comment", e.comment)
            put("total_wasted", adv?.wastedBytes ?: 0L)
            put("total_uploaded", t.uploadedTotal)
            put("total_uploaded_session", e.upSession)
            put("total_downloaded", t.downloadedTotal)
            put("total_downloaded_session", e.downSession)
            put("up_limit", noneIfZero(e.upLimit))
            put("dl_limit", noneIfZero(e.downLimit))
            put("time_elapsed", t.activeSeconds)
            put("seeding_time", t.seedingSeconds)
            put("nb_connections", adv?.connections ?: t.peers)
            put("nb_connections_limit", adv?.connectionsLimit ?: -1)
            put("share_ratio", t.ratio.toDouble())
            put("addition_date", sec(t.addedAt))
            put("completion_date", sec(t.completedAt))
            put("created_by", adv?.creator.orEmpty())
            put("dl_speed_avg", average(t.downloadedTotal, t.activeSeconds))
            put("dl_speed", t.downRate)
            put("eta", t.etaSeconds ?: QbtJson.NO_ETA)
            put("last_seen", sec(d?.lastSeenComplete?.times(1000) ?: 0))
            put("peers", (t.peers - t.seeds).coerceAtLeast(0))
            put("peers_total", t.totalPeersInSwarm)
            put("pieces_have", d?.piecesHave ?: 0)
            put("pieces_num", d?.pieces ?: 0)
            put("reannounce", e.reannounceIn)
            put("seeds", t.seeds)
            put("seeds_total", t.totalSeedsInSwarm)
            put("total_size", t.totalSize)
            put("up_speed_avg", average(t.uploadedTotal, t.activeSeconds))
            put("up_speed", t.upRate)
            put("isPrivate", t.isPrivate)
            put("is_private", t.isPrivate)
            put("hash", t.qbtHash)
            put("infohash_v1", t.v1Hash.orEmpty())
            put("infohash_v2", if (t.id.length == 64) t.id else "")
            put("name", t.name)
            put("has_metadata", t.state != TransferState.METADATA)
            put("popularity", 0.0)
        }
    }

    /** LE-18: the DHT, PeX and LSD lines first, like qBittorrent, then the real trackers. */
    private fun trackers(ctx: QbtContext, t: BtTorrent): JsonArray {
        val d = detail(ctx, t)
        val adv = ctx.engine.advanced(t.id)
        val pseudo = listOf(
            "** [DHT] **" to ((adv?.sources?.dht ?: true) && !t.isPrivate),
            "** [PeX] **" to ((adv?.sources?.pex ?: true) && !t.isPrivate),
            "** [LSD] **" to ((adv?.sources?.lsd ?: true) && !t.isPrivate),
        ).map { (url, on) ->
            buildJsonObject {
                put("url", url)
                put("status", if (on) 2 else 0)
                put("tier", -1)
                put("num_peers", 0)
                put("num_seeds", 0)
                put("num_leeches", 0)
                put("num_downloaded", 0)
                put("msg", if (on) "" else if (t.isPrivate) "Ce torrent est privé" else "")
            }
        }
        return JsonArray(pseudo + d.trackers.map { QbtJson.tracker(it) })
    }

    /** LE-18: files, with the pieces each one spans (from the sizes, in torrent order). */
    private fun files(ctx: QbtContext, t: BtTorrent, r: HttpRequest, all: Boolean = false): JsonArray {
        val d = ctx.engine.detail(t.id) ?: if (all) return JsonArray(emptyList()) else detail(ctx, t)
        val only = if (all) null else r.param("indexes")?.split('|')?.mapNotNull { it.trim().toIntOrNull() }?.toSet()
        val pieceLen = d.pieceLength.toLong().coerceAtLeast(1)
        var offset = 0L
        val rows = d.files.sortedBy { it.index }.map { f ->
            val first = (offset / pieceLen).toInt()
            val last = (((offset + f.size - 1).coerceAtLeast(offset)) / pieceLen).toInt()
            offset += f.size
            f to (first to last)
        }
        return JsonArray(rows.filter { only == null || it.first.index in only }.map { (f, range) -> QbtJson.file(f, range) })
    }
}
