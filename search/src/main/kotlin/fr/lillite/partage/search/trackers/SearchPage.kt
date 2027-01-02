package fr.lillite.partage.search.trackers

import fr.lillite.partage.core.NeedsVerification
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.i18n.Texts

/**
 * RS-218, RS-219: a site that checks for robots, gives programs no access of its own, and whose
 * pages the app cannot read yet. The app asks it nothing, ever: a search gives the address of the
 * site's own page of results, words filled in, and the user opens it in the app's page.
 * RS-221: no news, and nothing for the automatic rules.
 */
class SearchPage(
    override val id: String,
    override val name: String,
    override val language: String,
    link: String,
    private val path: String,
) : PublicSite() {
    override val description = Texts.get("search.tracker.desc.searchPage.$id")
    override val links = listOf(link)
    override val pageable = false
    override val news = false
    override val byHand = true

    fun address(site: String, words: String): String = site + path + enc(words.trim())

    override suspend fun search(ctx: Ctx, query: SearchQuery, page: Int): List<SearchHit> {
        if (query.recent || query.plainText.isBlank()) return emptyList()
        throw NeedsVerification(address(ctx.site, query.plainText), Texts.get("search.access.page", name), pageOnly = true)
    }

    companion object {
        val ALL = listOf(
            SearchPage("mejortorrent", "MejorTorrent", "es-ES", "https://www48.mejortorrent.eu/", "busqueda?q="),
            SearchPage("comando", "Comando", "pt-BR", "https://comando.la/", "?s="),
            SearchPage("ext", "EXT", "en-US", "https://ext.to/", "browse/?q="),
        )
    }
}
