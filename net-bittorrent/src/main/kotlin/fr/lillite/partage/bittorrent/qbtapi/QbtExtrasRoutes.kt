package fr.lillite.partage.bittorrent.qbtapi

import fr.lillite.partage.bittorrent.web.HttpError
import fr.lillite.partage.bittorrent.web.HttpRequest
import fr.lillite.partage.bittorrent.web.HttpResponse
import fr.lillite.partage.bittorrent.web.Right
import fr.lillite.partage.bittorrent.web.Route
import fr.lillite.partage.bittorrent.web.Router
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** rss/, search/ and torrentcreator/ of the qBittorrent Web API (LE-23), through the app's hooks. */
object QbtExtrasRoutes {
    private const val API = QbtAppRoutes.API

    private fun need(r: HttpRequest, key: String) = r.param(key)?.takeIf { it.isNotEmpty() } ?: throw HttpError(400, "$key manquant")

    private fun list(r: HttpRequest, key: String) = r.param(key).orEmpty().split('|').map { it.trim() }.filter { it.isNotEmpty() }

    private fun ok(act: () -> Unit): HttpResponse {
        act()
        return HttpResponse.empty(200)
    }

    fun routes(ctx: QbtContext, creator: QbtCreator): List<Route> = rss(ctx) + search(ctx) + creator(creator)

    private fun rss(ctx: QbtContext): List<Route> {
        fun rss() = ctx.hooks.rss ?: throw HttpError(409, "Le RSS n'est pas disponible")
        fun post(path: String, act: (QbtRss, HttpRequest) -> Unit) = Route(Router.POST, "$API/rss/$path", Right.WRITE) { r, _ -> ok { act(rss(), r) } }
        return listOf(
            Route(Router.GET_POST, "$API/rss/items", Right.READ) { r, _ -> HttpResponse.json(rss().items(r.param("withData") == "true").toString()) },
            Route(Router.GET_POST, "$API/rss/rules", Right.READ) { _, _ -> HttpResponse.json(rss().rules().toString()) },
            Route(Router.GET_POST, "$API/rss/matchingArticles", Right.READ) { r, _ -> HttpResponse.json(rss().matching(need(r, "ruleName")).toString()) },
            post("addFolder") { s, r -> s.addFolder(need(r, "path")) },
            post("addFeed") { s, r -> s.addFeed(need(r, "url"), r.param("path").orEmpty()) },
            post("setFeedURL") { s, r -> s.setFeedUrl(need(r, "path"), need(r, "url")) },
            post("removeItem") { s, r -> s.removeItem(need(r, "path")) },
            post("moveItem") { s, r -> s.moveItem(need(r, "itemPath"), need(r, "destPath")) },
            post("refreshItem") { s, r -> s.refresh(need(r, "itemPath")) },
            post("markAsRead") { s, r -> s.markAsRead(need(r, "itemPath"), r.param("articleId")) },
            post("setRule") { s, r ->
                val def = runCatching { ctx.json.parseToJsonElement(need(r, "ruleDef")).jsonObject }.getOrElse { throw HttpError(400, "ruleDef invalide") }
                s.setRule(need(r, "ruleName"), def)
            },
            post("renameRule") { s, r -> s.renameRule(need(r, "ruleName"), need(r, "newRuleName")) },
            post("removeRule") { s, r -> s.removeRule(need(r, "ruleName")) },
        )
    }

    private fun search(ctx: QbtContext): List<Route> {
        fun search() = ctx.hooks.search ?: throw HttpError(409, "La recherche n'est pas disponible")
        fun id(r: HttpRequest) = need(r, "id").toIntOrNull() ?: throw HttpError(400, "id invalide")
        return listOf(
            Route(Router.POST, "$API/search/start", Right.WRITE) { r, _ ->
                val plugins = r.param("plugins").orEmpty().ifEmpty { "enabled" }.split('|').map { it.trim() }.filter { it.isNotEmpty() }
                val id = search().start(need(r, "pattern"), r.param("category").orEmpty().ifEmpty { "all" }, plugins)
                HttpResponse.json(JsonObject(mapOf("id" to JsonPrimitive(id))).toString())
            },
            Route(Router.POST, "$API/search/stop", Right.WRITE) { r, _ -> ok { search().stop(id(r)) } },
            Route(Router.POST, "$API/search/delete", Right.WRITE) { r, _ -> ok { search().delete(id(r)) } },
            Route(Router.GET_POST, "$API/search/status", Right.READ) { r, _ -> HttpResponse.json(search().status(r.param("id")?.toIntOrNull()).toString()) },
            Route(Router.GET_POST, "$API/search/results", Right.READ) { r, _ ->
                val limit = r.param("limit")?.toIntOrNull() ?: 0
                val offset = r.param("offset")?.toIntOrNull() ?: 0
                HttpResponse.json(search().results(id(r), limit, offset).toString())
            },
            Route(Router.GET_POST, "$API/search/plugins", Right.READ) { _, _ -> HttpResponse.json(search().plugins().toString()) },
            // plugins run code: full accounts with the admin right only (LE-23)
            Route(Router.POST, "$API/search/installPlugin", Right.ADMIN) { r, _ -> ok { search().install(list(r, "sources")) } },
            Route(Router.POST, "$API/search/uninstallPlugin", Right.ADMIN) { r, _ -> ok { search().uninstall(list(r, "names")) } },
            Route(Router.POST, "$API/search/enablePlugin", Right.ADMIN) { r, _ -> ok { search().enable(list(r, "names"), r.param("enable") == "true") } },
            Route(Router.POST, "$API/search/updatePlugins", Right.ADMIN) { _, _ -> ok { search().update() } },
        )
    }

    // reads and writes any folder of the phone: admin right only (LE-23)
    private fun creator(c: QbtCreator): List<Route> = listOf(
        Route(Router.POST, "$API/torrentcreator/addTask", Right.ADMIN) { r, _ ->
            HttpResponse.json(JsonObject(mapOf("taskID" to JsonPrimitive(c.add(r)))).toString())
        },
        Route(Router.GET_POST, "$API/torrentcreator/status", Right.ADMIN) { r, _ -> HttpResponse.json(c.status(r.param("taskID")).toString()) },
        Route(Router.GET_POST, "$API/torrentcreator/torrentFile", Right.ADMIN) { r, _ -> HttpResponse.bytes("application/x-bittorrent", c.file(need(r, "taskID"))) },
        Route(Router.POST, "$API/torrentcreator/deleteTask", Right.ADMIN) { r, _ -> ok { c.delete(need(r, "taskID")) } },
    )
}
