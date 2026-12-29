package fr.lillite.partage.bittorrent.qbtapi

import fr.lillite.partage.bittorrent.TorrentPreview
import fr.lillite.partage.bittorrent.web.HttpError
import fr.lillite.partage.bittorrent.web.HttpRequest
import fr.lillite.partage.bittorrent.web.HttpResponse
import fr.lillite.partage.bittorrent.web.Right
import fr.lillite.partage.bittorrent.web.Route
import fr.lillite.partage.bittorrent.web.Router
import fr.lillite.partage.core.BackgroundErrors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * torrents/fetchMetadata, parseMetadata, saveMetadata (Web API 2.11.9) and cancelFetchMetadata
 * (2.17.0), in qBittorrent's format: a magnet or a link is looked up in the background, the
 * client asks again with the same source until the metadata is there.
 */
class QbtMetadata(private val ctx: QbtContext) {
    private sealed interface Lookup {
        data object Pending : Lookup
        data class Ready(val preview: TorrentPreview) : Lookup
        data class Failed(val why: String) : Lookup
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + BackgroundErrors.handler("BitTorrent"))

    // in the order they came, so that the oldest finished ones go first
    private val lookups = java.util.Collections.synchronizedMap(LinkedHashMap<String, Lookup>())

    /** Stops every lookup still running (the server closes). */
    fun close() = scope.cancel()

    private fun bad(code: Int, msg: String): Nothing = throw HttpError(code, msg)

    fun routes(): List<Route> = listOf(
        Route(Router.POST, "${QbtAppRoutes.API}/torrents/fetchMetadata", Right.WRITE) { r, _ -> fetch(r) },
        Route(Router.POST, "${QbtAppRoutes.API}/torrents/parseMetadata", Right.WRITE) { r, _ ->
            val files = r.files.filter { it.bytes.isNotEmpty() }
            if (files.isEmpty()) bad(400, "aucun fichier")
            val out = files.map { f ->
                val p = runCatching { ctx.engine.preview(f.bytes) }.getOrElse { bad(415, "« ${f.fileName} » n'est pas un .torrent valide") }
                keep(p.id, Lookup.Ready(p))
                full(p)
            }
            HttpResponse.json(JsonArray(out).toString())
        },
        Route(Router.POST, "${QbtAppRoutes.API}/torrents/saveMetadata", Right.WRITE) { r, _ ->
            when (val l = lookups[source(r)] ?: bad(404, "Source inconnue")) {
                is Lookup.Ready -> HttpResponse.bytes("application/x-bittorrent", l.preview.torrentBytes)
                is Lookup.Failed -> bad(409, l.why)
                Lookup.Pending -> bad(409, "Métadonnées pas encore reçues")
            }
        },
        Route(Router.POST, "${QbtAppRoutes.API}/torrents/cancelFetchMetadata", Right.WRITE) { r, _ ->
            lookups.remove(source(r))
            HttpResponse.empty(200)
        },
    )

    /** A bare info-hash stands for its magnet; the same source always finds the same lookup. */
    private fun source(r: HttpRequest): String {
        val s = r.param("source")?.trim()?.takeIf { it.isNotEmpty() } ?: bad(400, "Il faut une adresse ou une empreinte")
        return if (s.matches(HEX)) "magnet:?xt=urn:btih:${s.lowercase()}" else s
    }

    private fun fetch(r: HttpRequest): HttpResponse {
        if (!r.param("downloader").isNullOrEmpty()) bad(400, "downloader must be a valid search plugin")
        val s = source(r)
        val magnet = s.startsWith("magnet:", ignoreCase = true)
        if (!magnet && !s.startsWith("http://", ignoreCase = true) && !s.startsWith("https://", ignoreCase = true)) bad(400, "Source non reconnue")
        when (val l = lookups[s]) {
            is Lookup.Ready -> return HttpResponse.json(full(l.preview).toString())

            is Lookup.Failed -> {
                lookups.remove(s)
                bad(400, l.why)
            }

            Lookup.Pending -> Unit

            null -> start(s, magnet)
        }
        // still looking: the hash alone for a magnet (known from the link), nothing for a link
        return HttpResponse.json(if (magnet) hashOnly(s).toString() else "{}")
    }

    private fun start(s: String, magnet: Boolean) {
        if (synchronized(lookups) { lookups.values.count { it == Lookup.Pending } } >= MAX_PENDING) bad(429, "Trop de recherches de métadonnées en cours")
        keep(s, Lookup.Pending)
        scope.launch {
            val found = runCatching {
                if (magnet) ctx.engine.fetchMetadata(s, TIMEOUT_S) ?: error("Métadonnées introuvables pour « $s »")
                else ctx.engine.preview(ctx.engine.fetchTorrent(s))
            }
            // cancelled meanwhile: the result is dropped
            synchronized(lookups) {
                if (lookups[s] == Lookup.Pending) lookups[s] = found.fold({ Lookup.Ready(it) }, { Lookup.Failed(it.message ?: "Téléchargement impossible") })
            }
        }
    }

    private fun keep(s: String, l: Lookup) = synchronized(lookups) {
        lookups.remove(s)
        lookups[s] = l
        // the oldest finished lookups go first, so that the table stays small
        if (lookups.size > MAX) lookups.entries.firstOrNull { it.value != Lookup.Pending }?.let { lookups.remove(it.key) }
    }

    private fun hashOnly(magnet: String) = buildJsonObject {
        val h = Regex("btih:([0-9a-fA-F]{40})").find(magnet)?.groupValues?.get(1)?.lowercase().orEmpty()
        put("infohash_v1", h)
        put("infohash_v2", "")
        put("hash", h)
    }

    /** The format of qBittorrent's serializeTorrentInfo (torrentscontroller.cpp). */
    private fun full(p: TorrentPreview): JsonObject {
        // libtorrent 2 keeps these outside torrent_info: read from the .torrent itself
        val top = runCatching { org.libtorrent4j.Entry.bdecode(p.torrentBytes).dictionary() }.getOrNull().orEmpty()
        fun text(k: String) = runCatching { top[k]?.string() }.getOrNull().orEmpty()
        val seeds = runCatching { top["url-list"]?.let { e -> runCatching { e.list().map { it.string() } }.getOrElse { listOf(e.string()) } } }.getOrNull().orEmpty()
        return buildJsonObject {
            put("infohash_v1", p.v1Hash.orEmpty())
            put("infohash_v2", p.v2Hash.orEmpty())
            put("hash", p.v1Hash ?: p.id.take(40))
            put(
                "info",
                buildJsonObject {
                    put("files", JsonArray(p.files.filter { !it.padding }.map { f -> JsonObject(mapOf("path" to JsonPrimitive(f.path), "length" to JsonPrimitive(f.size))) }))
                    put("length", p.totalSize)
                    put("name", p.name)
                    put("piece_length", p.pieceLength)
                    put("pieces_num", p.pieces)
                    put("private", p.isPrivate)
                },
            )
            put("trackers", JsonArray(p.trackers.map { JsonObject(mapOf("url" to JsonPrimitive(it), "tier" to JsonPrimitive(0))) }))
            put("webseeds", JsonArray(seeds.map { JsonPrimitive(it) }))
            put("created_by", text("created by"))
            put("creation_date", runCatching { top["creation date"]?.integer() }.getOrNull()?.takeIf { it > 0 } ?: -1L)
            put("comment", text("comment"))
        }
    }

    private companion object {
        val HEX = Regex("[0-9a-fA-F]{40}")
        const val TIMEOUT_S = 120
        const val MAX = 200
        const val MAX_PENDING = 16
    }
}
