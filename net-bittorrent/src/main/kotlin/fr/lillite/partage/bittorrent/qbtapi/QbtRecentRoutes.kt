package fr.lillite.partage.bittorrent.qbtapi

import fr.lillite.partage.bittorrent.web.HttpError
import fr.lillite.partage.bittorrent.web.HttpRequest
import fr.lillite.partage.bittorrent.web.HttpResponse
import fr.lillite.partage.bittorrent.web.Right
import fr.lillite.partage.bittorrent.web.Route
import fr.lillite.partage.bittorrent.web.Router
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File

/**
 * The methods added between Web API 2.11 and 2.16.2 (qBittorrent 5.0 to 5.3.1), from the
 * official WebAPI_Changelog.md (LE-14..LE-25): session pause, the four limits at once, process
 * information, free space, API key, comments, piece availability, file download, client data,
 * rule copies and exports.
 */
object QbtRecentRoutes {
    private const val API = QbtAppRoutes.API

    private fun need(r: HttpRequest, key: String) = r.param(key)?.takeIf { it.isNotEmpty() } ?: bad(400, "$key manquant")

    private fun bad(code: Int, msg: String): Nothing = throw HttpError(code, msg)

    private fun ok(act: () -> Unit): HttpResponse {
        act()
        return HttpResponse.empty(200)
    }

    fun routes(ctx: QbtContext, metadata: QbtMetadata): List<Route> = app(ctx) + transfer(ctx) + torrents(ctx, metadata) + data(ctx)

    private fun app(ctx: QbtContext) = listOf(
        Route(Router.GET_POST, "$API/app/processInfo", Right.READ) { _, _ ->
            HttpResponse.json(buildJsonObject { put("launch_time", ctx.hooks.launchTime / 1000) }.toString())
        },
        // reveals the phone's folders: full accounts only
        Route(Router.GET_POST, "$API/app/getFreeSpaceAtPath", Right.WRITE) { r, _ ->
            val f = File(need(r, "path"))
            if (!f.exists()) bad(400, "Dossier introuvable")
            HttpResponse.text(200, f.usableSpace.toString())
        },
        Route(Router.POST, "$API/app/rotateAPIKey", Right.ADMIN) { _, _ ->
            val key = ctx.hooks.rotateApiKey() ?: bad(409, "Les clés se gèrent dans l'appli")
            HttpResponse.json(JsonObject(mapOf("apiKey" to JsonPrimitive(key))).toString())
        },
        Route(Router.POST, "$API/app/deleteAPIKey", Right.ADMIN) { _, _ -> ok { ctx.hooks.deleteApiKey() } },
    )

    private fun transfer(ctx: QbtContext) = listOf(
        Route(Router.GET_POST, "$API/transfer/getSpeedLimits", Right.READ) { _, _ ->
            val s = ctx.engine.settings
            HttpResponse.json(
                buildJsonObject {
                    put("up_limit", s.uploadLimit.coerceAtLeast(0))
                    put("dl_limit", s.downloadLimit.coerceAtLeast(0))
                    put("alt_up_limit", s.altUploadLimit.coerceAtLeast(0))
                    put("alt_dl_limit", s.altDownloadLimit.coerceAtLeast(0))
                }.toString(),
            )
        },
        Route(Router.POST, "$API/transfer/setSpeedLimits", Right.WRITE) { r, _ ->
            // all four are required, like qBittorrent
            fun limit(k: String) = need(r, k).toLongOrNull()?.coerceIn(0, Int.MAX_VALUE.toLong())?.toInt() ?: bad(400, "$k invalide")
            val up = limit("up_limit")
            val dl = limit("dl_limit")
            val altUp = limit("alt_up_limit")
            val altDl = limit("alt_dl_limit")
            ok { ctx.changeSettings { it.copy(uploadLimit = up, downloadLimit = dl, altUploadLimit = altUp, altDownloadLimit = altDl) } }
        },
        Route(Router.POST, "$API/transfer/pauseSession", Right.WRITE) { _, _ -> ok { ctx.engine.pauseAll() } },
        Route(Router.POST, "$API/transfer/resumeSession", Right.WRITE) { _, _ -> ok { ctx.engine.resumeAll() } },
    )

    private fun torrents(ctx: QbtContext, metadata: QbtMetadata) = listOf(
        Route(Router.POST, "$API/torrents/setComment", Right.WRITE) { r, _ ->
            val c = r.param("comment").orEmpty()
            ok {
                ctx.pick(r).forEach { t ->
                    ctx.engine.setComment(t.id, c)
                    ctx.forget(t.id)
                }
            }
        },
        Route(Router.GET_POST, "$API/torrents/pieceAvailability", Right.READ) { r, _ ->
            val a = ctx.engine.pieceAvailability(ctx.one(r).id) ?: IntArray(0)
            HttpResponse.json(JsonArray(a.map { JsonPrimitive(it) }).toString())
        },
        // a finished file of a torrent, sent from the disk; « file » = its index or its path in the torrent
        Route(Router.GET_POST, "$API/torrents/downloadFile", Right.WRITE) { r, _ ->
            val t = ctx.one(r)
            val which = need(r, "file")
            val files = ctx.engine.detail(t.id)?.files ?: bad(409, "Métadonnées pas encore reçues")
            val f = files.firstOrNull { it.index.toString() == which || it.path == which || it.path.substringAfter('/') == which } ?: bad(404, "Fichier introuvable")
            if (f.done < f.size) bad(409, "Fichier pas encore complet")
            val disk = QbtPaths.fileOf(t.savePath, f.path)?.takeIf { it.isFile } ?: bad(404, "Fichier absent du disque")
            HttpResponse.file("application/octet-stream", disk)
        },
    ) + metadata.routes()

    private fun data(ctx: QbtContext) = listOf(
        Route(Router.GET_POST, "$API/clientdata/load", Right.READ) { r, _ ->
            val keys = r.param("keys")?.let { raw ->
                runCatching { ctx.json.parseToJsonElement(raw).jsonArray.map { it.jsonPrimitive.content } }.getOrElse { bad(400, "keys invalide") }
            }
            HttpResponse.json(ctx.clientData.load(keys).toString())
        },
        Route(Router.POST, "$API/clientdata/store", Right.WRITE) { r, _ ->
            val data = runCatching { ctx.json.parseToJsonElement(need(r, "data")).jsonObject }.getOrElse { bad(400, "data invalide") }
            ok { ctx.clientData.store(data) }
        },
        Route(Router.POST, "$API/rss/cloneRule", Right.WRITE) { r, _ ->
            val rss = ctx.hooks.rss ?: bad(409, "Le RSS n'est pas disponible")
            ok { rss.cloneRule(need(r, "sourceName"), need(r, "cloneName")) }
        },
        Route(Router.GET_POST, "$API/rss/exportRules", Right.READ) { _, _ ->
            val rss = ctx.hooks.rss ?: bad(409, "Le RSS n'est pas disponible")
            HttpResponse.json(rss.rules().toString())
        },
        // the rules come as a JSON file (multipart « rules »), or as a form field
        Route(Router.POST, "$API/rss/importRules", Right.WRITE) { r, _ ->
            val rss = ctx.hooks.rss ?: bad(409, "Le RSS n'est pas disponible")
            val raw = r.files.firstOrNull { it.name == "rules" }?.bytes?.decodeToString() ?: need(r, "rules")
            val rules = runCatching { ctx.json.parseToJsonElement(raw).jsonObject }.getOrElse { bad(400, "règles invalides") }
            ok { rss.importRules(rules) }
        },
    )
}
