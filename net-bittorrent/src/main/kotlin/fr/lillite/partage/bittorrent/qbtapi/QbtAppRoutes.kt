package fr.lillite.partage.bittorrent.qbtapi

import fr.lillite.partage.bittorrent.web.HttpError
import fr.lillite.partage.bittorrent.web.HttpResponse
import fr.lillite.partage.bittorrent.web.Right
import fr.lillite.partage.bittorrent.web.Route
import fr.lillite.partage.bittorrent.web.Router
import fr.lillite.partage.bittorrent.web.WebAuth
import fr.lillite.partage.core.Journal
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.File

/** auth/, app/ and transfer/ of the qBittorrent Web API (LE-14, LE-15, LE-16). */
object QbtAppRoutes {
    const val API = "/api/v2"
    const val WEBAPI_VERSION = "2.16.2"
    private const val TAG = "API qBittorrent"

    fun routes(ctx: QbtContext, auth: WebAuth): List<Route> = auth(auth) + app(ctx) + transfer(ctx)

    /** LE-14: « Ok. » and the SID cookie (every client version reads it), 401 « Fails. », 403 when locked. */
    private fun auth(auth: WebAuth) = listOf(
        Route(Router.POST, "$API/auth/login", Right.PUBLIC) { r, _ ->
            when (val l = auth.login(r.remote, r.param("password").orEmpty(), r.param("code"))) {
                is WebAuth.Login.Ok -> HttpResponse.text(200, "Ok.")
                    .with("Set-Cookie", "${WebAuth.COOKIE_API}=${l.sid}; HttpOnly; SameSite=Strict; path=/${if (r.secure) "; Secure" else ""}")

                WebAuth.Login.Wrong -> HttpResponse.text(401, "Fails.")

                is WebAuth.Login.Locked -> HttpResponse.text(403, "Adresse bloquée pendant ${l.minutes} min après trop d'essais")
            }
        },
        Route(Router.POST, "$API/auth/logout", Right.READ) { r, _ ->
            auth.logout(r)
            HttpResponse.empty(200)
        },
    )

    private fun app(ctx: QbtContext) = listOf(
        Route(Router.GET_POST, "$API/app/version", Right.READ) { _, _ -> HttpResponse.text(200, "v${ctx.hooks.appVersion}") },
        Route(Router.GET_POST, "$API/app/webapiVersion", Right.READ) { _, _ -> HttpResponse.text(200, WEBAPI_VERSION) },
        Route(Router.GET_POST, "$API/app/buildInfo", Right.READ) { _, _ ->
            HttpResponse.json(
                buildJsonObject {
                    put("qt", "")
                    put("libtorrent", LIBTORRENT)
                    put("boost", "")
                    put("openssl", "")
                    put("zlib", "")
                    put("bitness", 64)
                    put("platform", "android")
                    put("app", "Partage P2P")
                }.toString(),
            )
        },
        Route(Router.GET_POST, "$API/app/defaultSavePath", Right.READ) { _, _ -> HttpResponse.text(200, ctx.engine.downloadDir.path) },
        Route(Router.GET_POST, "$API/app/preferences", Right.READ) { _, _ -> HttpResponse.json(preferences(ctx).toString()) },
        Route(Router.POST, "$API/app/setPreferences", Right.ADMIN) { r, _ ->
            setPreferences(ctx, r.param("json") ?: throw HttpError(400, "paramètre json manquant"))
            HttpResponse.empty(200)
        },
        Route(Router.POST, "$API/app/shutdown", Right.ADMIN) { _, _ ->
            ctx.hooks.shutdown()
            HttpResponse.empty(200)
        },
    )

    private fun preferences(ctx: QbtContext): JsonObject = QbtPrefs.read(
        ctx.settings,
        mapOf(
            "save_path" to JsonPrimitive(ctx.engine.downloadDir.path),
            "locale" to JsonPrimitive("fr"),
            "web_ui_upnp" to JsonPrimitive(false),
            "bypass_local_auth" to JsonPrimitive(false),
            "use_https" to JsonPrimitive(false),
            "auto_tmm_enabled" to JsonPrimitive(ctx.settings.organize.categoryFolders.isNotEmpty()),
            "torrent_content_layout" to JsonPrimitive("Original"),
            "add_stopped_enabled" to JsonPrimitive(false),
            "start_paused_enabled" to JsonPrimitive(false),
        ),
    )

    private fun setPreferences(ctx: QbtContext, raw: String) {
        val values = runCatching { ctx.json.parseToJsonElement(raw).jsonObject }.getOrElse { throw HttpError(400, "json invalide") }
        val ignored = QbtPrefs.ignored(values.keys)
        if (ignored.isNotEmpty()) Journal.i(TAG, "Préférences sans équivalent dans l'appli, ignorées : ${ignored.sorted().joinToString(", ")}")
        (values["save_path"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }?.let { p ->
            val folder = ctx.folder(p)
            ctx.engine.downloadDir = File(folder)
            ctx.hooks.saveFolderChanged(folder)
        }
        ctx.changeSettings { QbtPrefs.apply(it, values) }
    }

    private fun transfer(ctx: QbtContext) = listOf(
        Route(Router.GET_POST, "$API/transfer/info", Right.READ) { _, _ -> HttpResponse.json(QbtServer.transferInfo(ctx).toString()) },
        Route(Router.GET_POST, "$API/transfer/speedLimitsMode", Right.READ) { _, _ ->
            HttpResponse.text(200, if (ctx.engine.settings.altSpeed) "1" else "0")
        },
        Route(Router.POST, "$API/transfer/toggleSpeedLimitsMode", Right.WRITE) { _, _ ->
            // the opposite of what the client sees, even when the turtle is on for the moment only
            val on = !ctx.engine.settings.altSpeed
            ctx.changeSettings { it.copy(altSpeed = on) }
            HttpResponse.empty(200)
        },
        Route(Router.POST, "$API/transfer/setSpeedLimitsMode", Right.WRITE) { r, _ ->
            ctx.changeSettings { it.copy(altSpeed = r.param("mode") == "1") }
            HttpResponse.empty(200)
        },
        Route(Router.GET_POST, "$API/transfer/downloadLimit", Right.READ) { _, _ -> HttpResponse.text(200, current(ctx, down = true).toString()) },
        Route(Router.GET_POST, "$API/transfer/uploadLimit", Right.READ) { _, _ -> HttpResponse.text(200, current(ctx, down = false).toString()) },
        Route(Router.POST, "$API/transfer/setDownloadLimit", Right.WRITE) { r, _ ->
            setLimit(ctx, down = true, limit = r.param("limit")?.toLongOrNull() ?: throw HttpError(400, "limit manquant"))
            HttpResponse.empty(200)
        },
        Route(Router.POST, "$API/transfer/setUploadLimit", Right.WRITE) { r, _ ->
            setLimit(ctx, down = false, limit = r.param("limit")?.toLongOrNull() ?: throw HttpError(400, "limit manquant"))
            HttpResponse.empty(200)
        },
        Route(Router.POST, "$API/transfer/banPeers", Right.WRITE) { r, _ ->
            r.param("peers").orEmpty().split('|').map { it.trim() }.filter { it.isNotEmpty() }
                .forEach { ctx.engine.banPeer(QbtPaths.peerAddress(it)) }
            HttpResponse.empty(200)
        },
    )

    /** The limit in force: the reduced one while the turtle is on, like qBittorrent. */
    private fun current(ctx: QbtContext, down: Boolean): Int {
        val s = ctx.engine.settings
        return when {
            s.altSpeed && down -> s.altDownloadLimit
            s.altSpeed -> s.altUploadLimit
            down -> s.downloadLimit
            else -> s.uploadLimit
        }.coerceAtLeast(0)
    }

    private fun setLimit(ctx: QbtContext, down: Boolean, limit: Long) {
        val v = limit.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
        val alt = ctx.engine.settings.altSpeed
        ctx.changeSettings { s ->
            when {
                alt && down -> s.copy(altDownloadLimit = v)
                alt -> s.copy(altUploadLimit = v)
                down -> s.copy(downloadLimit = v)
                else -> s.copy(uploadLimit = v)
            }
        }
    }

    private const val LIBTORRENT = "2.1"
}
