package fr.lillite.partage.bittorrent.qbtapi

import fr.lillite.partage.bittorrent.web.HttpRequest
import fr.lillite.partage.bittorrent.web.HttpResponse
import fr.lillite.partage.bittorrent.web.Right
import fr.lillite.partage.bittorrent.web.Route
import fr.lillite.partage.bittorrent.web.Router
import fr.lillite.partage.core.Journal
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap

/** sync/ (LE-17) and log/ (LE-22) of the qBittorrent Web API. */
object QbtSyncRoutes {
    private const val API = QbtAppRoutes.API

    /** sync/torrentPeers keeps its own rids, one series per torrent. */
    private class PeerSync {
        private val states = LinkedHashMap<Int, Map<String, JsonObject>>()
        private var rid = 0

        @Synchronized
        fun answer(since: Int, now: Map<String, JsonObject>): JsonObject {
            rid++
            val old = states[since]
            states[rid] = now
            while (states.size > KEEP) states.remove(states.keys.first())
            return buildJsonObject {
                put("rid", rid)
                put("show_flags", true)
                if (old == null || since == 0) {
                    put("full_update", true)
                    put("peers", JsonObject(now))
                } else {
                    val changed = QbtSyncState.changedObjects(old, now)
                    if (changed.isNotEmpty()) put("peers", JsonObject(changed))
                    val gone = old.keys - now.keys
                    if (gone.isNotEmpty()) put("peers_removed", JsonArray(gone.map { JsonPrimitive(it) }))
                }
            }
        }
    }

    private const val KEEP = 16
    private val peerSyncs = ConcurrentHashMap<String, PeerSync>()

    fun state(ctx: QbtContext): QbtState {
        val rows = ctx.torrents()
        return QbtState(
            torrents = rows.associate { it.qbtHash to QbtJson.info(it, ctx.extra(it)) },
            categories = QbtTorrentsRead.categoriesJson(ctx),
            tags = ctx.allTags(),
            server = QbtServer.state(ctx),
        )
    }

    fun routes(ctx: QbtContext): List<Route> = listOf(
        Route(Router.GET_POST, "$API/sync/maindata", Right.READ) { r, _ ->
            HttpResponse.json(ctx.sync.answer(r.param("rid")?.toIntOrNull() ?: 0, state(ctx)).toString())
        },
        Route(Router.GET_POST, "$API/sync/torrentPeers", Right.READ) { r, _ ->
            val t = ctx.one(r)
            val peers = ctx.engine.detail(t.id)?.peers.orEmpty().associate { it.address to QbtJson.peer(it) }
            // forget the series of torrents that are gone
            peerSyncs.keys.retainAll(ctx.torrents().map { it.id }.toSet())
            val sync = peerSyncs.getOrPut(t.id) { PeerSync() }
            HttpResponse.json(sync.answer(r.param("rid")?.toIntOrNull() ?: 0, peers).toString())
        },
        // the app's log mixes every network: full accounts only, never a guest (LE-22)
        Route(Router.GET_POST, "$API/log/main", Right.WRITE) { r, _ -> HttpResponse.json(main(r.param("last_known_id")?.toLongOrNull() ?: -1, levels(r)).toString()) },
        Route(Router.GET_POST, "$API/log/peers", Right.WRITE) { r, _ ->
            val after = r.param("last_known_id")?.toLongOrNull() ?: -1
            val at = ctx.engine.bansSince() / 1000
            val rows = ctx.engine.bannedPeers().mapIndexed { i, ip ->
                buildJsonObject {
                    put("id", i)
                    put("ip", ip)
                    put("timestamp", at)
                    put("blocked", true)
                    put("reason", "Banni dans l'appli")
                }
            }.filterIndexed { i, _ -> i > after }
            HttpResponse.json(JsonArray(rows).toString())
        },
    )

    /** qBittorrent's types: 1 normal, 2 info, 4 warning, 8 critical; each one asked unless set to false. */
    private fun levels(r: HttpRequest): Set<Int> = buildSet {
        if (r.param("normal") != "false") add(TYPE_NORMAL)
        if (r.param("info") != "false") add(TYPE_INFO)
        if (r.param("warning") != "false") add(TYPE_WARNING)
        if (r.param("critical") != "false") add(TYPE_CRITICAL)
    }

    private fun typeOf(l: Journal.Level) = when (l) {
        Journal.Level.TRACE, Journal.Level.DEBUG -> TYPE_NORMAL
        Journal.Level.INFO -> TYPE_INFO
        Journal.Level.WARN -> TYPE_WARNING
        Journal.Level.ERROR, Journal.Level.FATAL -> TYPE_CRITICAL
    }

    private fun main(after: Long, types: Set<Int>): JsonArray = JsonArray(
        Journal.ring().filter { it.seq > after && typeOf(it.level) in types }.map { e ->
            buildJsonObject {
                put("id", e.seq)
                put("message", "${e.tag} : ${e.message}")
                put("timestamp", e.wall / 1000)
                put("type", typeOf(e.level))
            }
        },
    )

    private const val TYPE_NORMAL = 1
    private const val TYPE_INFO = 2
    private const val TYPE_WARNING = 4
    private const val TYPE_CRITICAL = 8
}
