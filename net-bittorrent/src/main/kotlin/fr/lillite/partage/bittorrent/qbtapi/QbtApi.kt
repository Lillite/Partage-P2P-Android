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
class QbtApi(val ctx: QbtContext, auth: WebAuth) : AutoCloseable {
    val creator = QbtCreator(ctx.engine, checkPath = { ctx.folder(it) })
    val metadata = QbtMetadata(ctx)

    private val all: List<Route> = QbtAppRoutes.routes(ctx, auth) +
        QbtTorrentsRead.routes(ctx) +
        QbtTorrentsWrite.routes(ctx) +
        QbtTorrentsMeta.routes(ctx) +
        QbtSyncRoutes.routes(ctx) +
        QbtExtrasRoutes.routes(ctx, creator) +
        QbtRecentRoutes.routes(ctx, metadata) +
        // LE-25: an unknown method of the API is logged, so that a missing one can be added
        Route(ANY, "${QbtAppRoutes.API}/", Right.READ, prefix = true) { r, _ ->
            // a signed-in caller only, and the path without control characters, so that the log cannot be forged
            Journal.w(TAG, "Méthode inconnue demandée : ${r.method} ${r.path.filter { it >= ' ' }.take(MAX_LOGGED)}")
            // the message of Web API 2.14.0, to tell a missing method from a missing torrent
            HttpResponse.text(404, "Endpoint does not exist")
        }

    // a read-only caller's answers never carry a passkey or an indexer's key (LE-5)
    val routes: List<Route> = QbtSecrets.guard(all)

    /** Every background task of the API stops with the server. */
    override fun close() {
        metadata.close()
        creator.close()
    }

    private companion object {
        const val TAG = "API qBittorrent"
        const val MAX_LOGGED = 200
        val ANY = setOf("GET", "POST", "PUT", "DELETE", "PATCH", "OPTIONS")
    }
}
