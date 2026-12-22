package fr.lillite.partage.bittorrent.qbtapi

import fr.lillite.partage.bittorrent.BtTorrent
import fr.lillite.partage.bittorrent.web.HttpError
import fr.lillite.partage.bittorrent.web.HttpRequest
import fr.lillite.partage.bittorrent.web.HttpResponse
import fr.lillite.partage.bittorrent.web.Right
import fr.lillite.partage.bittorrent.web.Route
import fr.lillite.partage.bittorrent.web.Router
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** torrents/ actions of the qBittorrent Web API (LE-19, LE-20). Each one answers 200 with an empty body, like qBittorrent. */
object QbtTorrentsWrite {
    private const val API = QbtAppRoutes.API

    /** An action on every torrent named by « hashes ». */
    private fun each(ctx: QbtContext, path: String, act: (BtTorrent, HttpRequest) -> Unit) =
        Route(Router.POST, "$API/torrents/$path", Right.WRITE) { r, _ ->
            ctx.pick(r).forEach { t -> act(t, r); ctx.forget(t.id) }
            HttpResponse.empty(200)
        }

    /** An action on the torrent named by « hash ». */
    private fun single(ctx: QbtContext, path: String, act: (BtTorrent, HttpRequest) -> Unit) =
        Route(Router.POST, "$API/torrents/$path", Right.WRITE) { r, _ ->
            val t = ctx.one(r)
            act(t, r)
            ctx.forget(t.id)
            HttpResponse.empty(200)
        }

    fun routes(ctx: QbtContext): List<Route> = states(ctx) + queue(ctx) + limits(ctx) + places(ctx) + trackers(ctx) + listOf(
        Route(Router.POST, "$API/torrents/add", Right.WRITE) { r, _ ->
            if (QbtAdd.add(ctx, r)) HttpResponse.text(200, "Ok.") else HttpResponse.text(415, "Fails.")
        },
    )

    private fun states(ctx: QbtContext): List<Route> {
        val e = ctx.engine
        return listOf(
            each(ctx, "stop") { t, _ -> e.pause(t.id) },
            each(ctx, "pause") { t, _ -> e.pause(t.id) },
            each(ctx, "start") { t, _ -> e.resume(t.id) },
            each(ctx, "resume") { t, _ -> e.resume(t.id) },
            each(ctx, "delete") { t, r -> e.remove(t.id, r.param("deleteFiles") == "true") },
            each(ctx, "recheck") { t, _ -> e.recheck(t.id) },
            each(ctx, "reannounce") { t, _ -> e.reannounce(t.id) },
            each(ctx, "setForceStart") { t, r -> if (r.param("value") == "true") e.forceStart(t.id) else e.resume(t.id) },
            each(ctx, "setSuperSeeding") { t, r -> e.setSuperSeeding(t.id, r.param("value") == "true") },
            each(ctx, "toggleSequentialDownload") { t, _ -> e.setSequential(t.id, !t.sequential) },
            each(ctx, "toggleFirstLastPiecePrio") { t, _ -> e.setFirstLast(t.id, !ctx.extra(t).firstLast) },
            // the app manages a torrent's folder through its category when « category folders » are set (LE-19)
            each(ctx, "setAutoManagement") { t, r -> if (r.param("enable") == "true") e.setCategoryAndMove(t.id, t.category) },
        )
    }

    private fun queue(ctx: QbtContext): List<Route> {
        val e = ctx.engine
        return listOf(
            each(ctx, "increasePrio") { t, _ -> e.queueUp(t.id) },
            each(ctx, "decreasePrio") { t, _ -> e.queueDown(t.id) },
            each(ctx, "topPrio") { t, _ -> e.queueTop(t.id) },
            each(ctx, "bottomPrio") { t, _ -> e.queueBottom(t.id) },
        )
    }

    private fun limits(ctx: QbtContext): List<Route> {
        val e = ctx.engine
        fun limit(r: HttpRequest) = r.param("limit")?.toLongOrNull()?.coerceIn(0, Int.MAX_VALUE.toLong())?.toInt() ?: throw HttpError(400, "limit manquant")
        fun read(down: Boolean) = Route(Router.GET_POST, "$API/torrents/${if (down) "downloadLimit" else "uploadLimit"}", Right.READ) { r, _ ->
            val map = ctx.pick(r).associate { t -> t.qbtHash to JsonPrimitive(ctx.extra(t).let { x -> if (down) x.downLimit else x.upLimit }.coerceAtLeast(0)) }
            HttpResponse.json(JsonObject(map).toString())
        }
        return listOf(
            read(down = true),
            read(down = false),
            each(ctx, "setDownloadLimit") { t, r -> e.setLimits(t.id, limit(r), ctx.extra(t).upLimit.coerceAtLeast(0)) },
            each(ctx, "setUploadLimit") { t, r -> e.setLimits(t.id, ctx.extra(t).downLimit.coerceAtLeast(0), limit(r)) },
            each(ctx, "setShareLimits") { t, r ->
                // qBittorrent: -2 = the general setting, -1 = no limit; the app keeps one value per torrent (null = general)
                val ratio = r.param("ratioLimit")?.toFloatOrNull()
                val minutes = r.param("seedingTimeLimit")?.toIntOrNull()
                e.setShareLimits(t.id, ratio?.takeIf { it >= 0f }, minutes?.takeIf { it >= 0 })
            },
        )
    }

    private fun places(ctx: QbtContext): List<Route> {
        val e = ctx.engine
        fun folder(r: HttpRequest, key: String) = r.param(key)?.trim()?.takeIf { it.isNotEmpty() } ?: throw HttpError(400, "$key manquant")
        return listOf(
            each(ctx, "setLocation") { t, r -> e.move(t.id, folder(r, "location")) },
            each(ctx, "setSavePath") { t, r -> e.move(t.id, folder(r, "path")) },
            // the app has no separate « incomplete » folder per torrent: accepted, nothing to move
            each(ctx, "setDownloadPath") { _, r -> folder(r, "path") },
            single(ctx, "rename") { t, r -> e.setDisplayName(t.id, r.param("name").orEmpty()) },
            single(ctx, "renameFile") { t, r ->
                val old = folder(r, "oldPath")
                val f = ctx.engine.detail(t.id)?.files?.firstOrNull { it.path == old || it.path.substringAfter('/') == old }
                    ?: throw HttpError(409, "Fichier introuvable")
                e.renameFile(t.id, f.index, folder(r, "newPath"))
            },
            single(ctx, "renameFolder") { t, r ->
                if (e.renameFolder(t.id, folder(r, "oldPath"), folder(r, "newPath").substringAfterLast('/')) == 0) throw HttpError(409, "Dossier introuvable")
            },
            single(ctx, "filePrio") { t, r ->
                val pr = r.param("priority")?.toIntOrNull()?.let(QbtJson::priorityOf) ?: throw HttpError(400, "priorité invalide")
                val ids = r.param("id").orEmpty().split('|').map { it.trim().toIntOrNull() ?: throw HttpError(400, "id invalide") }.toSet()
                val files = ctx.engine.detail(t.id)?.files ?: throw HttpError(409, "Métadonnées pas encore reçues")
                if (ids.any { id -> files.none { it.index == id } }) throw HttpError(409, "Fichier introuvable")
                e.setFilePriorities(t.id, files.sortedBy { it.index }.map { if (it.index in ids) pr else it.priority })
            },
        )
    }

    private fun trackers(ctx: QbtContext): List<Route> {
        val e = ctx.engine
        fun lines(r: HttpRequest, key: String) = r.param(key).orEmpty().split('\n', '|').map { it.trim() }.filter { it.isNotEmpty() }
        return listOf(
            single(ctx, "addTrackers") { t, r -> lines(r, "urls").forEach { e.addTracker(t.id, it) } },
            single(ctx, "editTracker") { t, r ->
                val old = r.param("origUrl") ?: r.param("url").orEmpty()
                val new = r.param("newUrl").orEmpty()
                if (new.isBlank() || !e.editTracker(t.id, old, new)) throw HttpError(409, "Tracker introuvable")
            },
            single(ctx, "removeTrackers") { t, r -> lines(r, "urls").forEach { e.removeTracker(t.id, it) } },
            each(ctx, "addPeers") { t, r ->
                lines(r, "peers").forEach { p ->
                    val host = p.substringBeforeLast(':').removePrefix("[").removeSuffix("]")
                    val port = p.substringAfterLast(':').toIntOrNull() ?: throw HttpError(400, "pair invalide : $p")
                    e.connectPeer(t.id, host, port)
                }
            },
            single(ctx, "addWebSeeds") { t, r -> lines(r, "urls").forEach { e.addWebSeed(t.id, it) } },
            single(ctx, "editWebSeed") { t, r ->
                e.removeWebSeed(t.id, r.param("origUrl").orEmpty())
                e.addWebSeed(t.id, r.param("newUrl").orEmpty())
            },
            single(ctx, "removeWebSeeds") { t, r -> lines(r, "urls").forEach { e.removeWebSeed(t.id, it) } },
        )
    }
}
