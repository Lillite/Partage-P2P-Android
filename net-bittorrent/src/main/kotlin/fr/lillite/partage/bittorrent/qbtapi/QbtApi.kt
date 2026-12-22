package fr.lillite.partage.bittorrent.qbtapi

import fr.lillite.partage.bittorrent.web.HttpResponse
import fr.lillite.partage.bittorrent.web.Right
import fr.lillite.partage.bittorrent.web.Route
import fr.lillite.partage.bittorrent.web.WebAuth
import fr.lillite.partage.core.Journal

/**
 * Every route of the qBittorrent 5.3.1 Web API (2.16.2) the app answers (LE-14..LE-25), for
 * Sonarr, Radarr, Lidarr, Prowlarr, nzb360, LunaSea, qbittorrent-api and the like.
 */
class QbtApi(val ctx: QbtContext, auth: WebAuth) {
    val creator = QbtCreator(ctx.engine)

    val routes: List<Route> = QbtAppRoutes.routes(ctx, auth) +
        QbtTorrentsRead.routes(ctx) +
        QbtTorrentsWrite.routes(ctx) +
        QbtTorrentsMeta.routes(ctx) +
        QbtSyncRoutes.routes(ctx) +
        QbtExtrasRoutes.routes(ctx, creator) +
        QbtRecentRoutes.routes(ctx) +
        // LE-25: an unknown method of the API is logged, so that a missing one can be added
        Route(ANY, "${QbtAppRoutes.API}/", Right.PUBLIC, prefix = true) { r, _ ->
            Journal.w(TAG, "Méthode inconnue demandée : ${r.method} ${r.path}")
            // the message of Web API 2.14.0, to tell a missing method from a missing torrent
            HttpResponse.text(404, "Endpoint does not exist")
        }

    private companion object {
        const val TAG = "API qBittorrent"
        val ANY = setOf("GET", "POST", "PUT", "DELETE", "PATCH", "OPTIONS")
    }
}
