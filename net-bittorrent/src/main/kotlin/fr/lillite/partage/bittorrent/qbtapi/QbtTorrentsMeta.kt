package fr.lillite.partage.bittorrent.qbtapi

import fr.lillite.partage.bittorrent.web.HttpError
import fr.lillite.partage.bittorrent.web.HttpRequest
import fr.lillite.partage.bittorrent.web.HttpResponse
import fr.lillite.partage.bittorrent.web.Right
import fr.lillite.partage.bittorrent.web.Route
import fr.lillite.partage.bittorrent.web.Router

/**
 * Categories and tags of the qBittorrent Web API (LE-21). A category is the app's own category;
 * its folder is the « category folder » of the lot 3a. Tags are the app's own tags.
 */
object QbtTorrentsMeta {
    private const val API = QbtAppRoutes.API

    private fun names(r: HttpRequest, key: String, vararg separators: Char): List<String> =
        r.param(key).orEmpty().split(*separators).map { it.trim() }.filter { it.isNotEmpty() }

    private fun post(path: String, act: (HttpRequest) -> Unit) = Route(Router.POST, "$API/torrents/$path", Right.WRITE) { r, _ ->
        act(r)
        HttpResponse.empty(200)
    }

    fun routes(ctx: QbtContext): List<Route> = categories(ctx) + tags(ctx)

    private fun categories(ctx: QbtContext): List<Route> = listOf(
        post("setCategory") { r ->
            val c = r.param("category")?.trim() ?: throw HttpError(400, "category manquant")
            if (c.isNotEmpty() && c !in ctx.categories()) throw HttpError(409, "Catégorie inconnue")
            ctx.pick(r).forEach { t ->
                ctx.engine.setCategoryAndMove(t.id, c)
                ctx.forget(t.id)
            }
        },
        post("createCategory") { r ->
            val c = category(r)
            if (c in ctx.categories()) throw HttpError(409, "Catégorie déjà présente")
            setFolder(ctx, c, r.param("savePath").orEmpty())
        },
        post("editCategory") { r ->
            val c = category(r)
            if (c !in ctx.categories()) throw HttpError(409, "Catégorie inconnue")
            setFolder(ctx, c, r.param("savePath").orEmpty())
        },
        post("removeCategories") { r ->
            val gone = names(r, "categories", '\n').toSet()
            ctx.changeSettings { s -> s.copy(organize = s.organize.copy(categoryFolders = s.organize.categoryFolders - gone)) }
            ctx.torrents().filter { it.category in gone }.forEach { t ->
                ctx.engine.setCategory(t.id, "")
                ctx.forget(t.id)
            }
        },
    )

    private fun category(r: HttpRequest): String {
        val c = r.param("category")?.trim().orEmpty()
        // qBittorrent refuses empty names, names starting or ending with « / », and « // »
        if (!c.matches(CATEGORY)) throw HttpError(400, "Nom de catégorie invalide")
        return c
    }

    /** Not empty, no « / » at either end, no « // ». */
    private val CATEGORY = Regex("[^/](?:/?[^/])*")

    private fun setFolder(ctx: QbtContext, c: String, path: String) {
        val p = path.trim().takeIf { it.isEmpty() } ?: ctx.folder(path)
        ctx.changeSettings { s -> s.copy(organize = s.organize.copy(categoryFolders = s.organize.categoryFolders + (c to p))) }
    }

    private fun tags(ctx: QbtContext): List<Route> = listOf(
        post("addTags") { r ->
            val add = names(r, "tags", ',').toSet()
            ctx.pick(r).forEach { t ->
                ctx.engine.setTags(t.id, t.tags + add)
                ctx.forget(t.id)
            }
            ctx.saveTags(ctx.createdTags() + add)
        },
        post("removeTags") { r ->
            val gone = names(r, "tags", ',').toSet()
            // qBittorrent: no tags named = every tag of these torrents
            ctx.pick(r).forEach { t ->
                ctx.engine.setTags(t.id, if (gone.isEmpty()) emptySet() else t.tags - gone)
                ctx.forget(t.id)
            }
        },
        post("setTags") { r ->
            val tags = names(r, "tags", ',').toSet()
            ctx.pick(r).forEach { t ->
                ctx.engine.setTags(t.id, tags)
                ctx.forget(t.id)
            }
            ctx.saveTags(ctx.createdTags() + tags)
        },
        post("createTags") { r -> ctx.saveTags(ctx.createdTags() + names(r, "tags", ',')) },
        post("deleteTags") { r ->
            val gone = names(r, "tags", ',').toSet()
            ctx.saveTags(ctx.createdTags() - gone)
            ctx.torrents().filter { t -> t.tags.any { it in gone } }.forEach { t ->
                ctx.engine.setTags(t.id, t.tags - gone)
                ctx.forget(t.id)
            }
        },
    )
}
