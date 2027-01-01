package fr.lillite.partage.ed2k

import fr.lillite.partage.core.ContentId
import fr.lillite.partage.core.Links
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.index.Ed2kCatalog
import kotlinx.coroutines.Dispatchers

/**
 * RS-105: the eMule catalogue as a search source of the eMule tab: it answers at once, even
 * offline, in pages of 500; each file comes with its full link (AICH and sources the list named),
 * so that it downloads in one gesture. Fakes are marked downstream, as for every eMule answer.
 */
class Ed2kCatalogSource(private val catalog: () -> Ed2kCatalog?) : fr.lillite.partage.core.PagedSearchSource {
    override val liveEveryMillis = fr.lillite.partage.core.LiveSearch.LOCAL_MS
    override val name = NAME
    override val network = NetworkId.KAD

    override fun pager(query: SearchQuery): fr.lillite.partage.core.SearchPager {
        val c = catalog() ?: return fr.lillite.partage.core.SearchPager { false }
        // a search by hash or by link: the file itself, if the catalogue has it
        Ed2kEngine.hashTarget(query.text)?.let { target ->
            return fr.lillite.partage.core.SearchPager { emit ->
                kotlinx.coroutines.withContext(Dispatchers.IO) { runCatching { c.byMd4(target.md4) }.getOrNull() }?.let { emit(hitOf(it)) }
                false
            }
        }
        return fr.lillite.partage.core.NumberedPager { page ->
            kotlinx.coroutines.withContext(Dispatchers.IO) { runCatching { c.search(query.plainText, PAGE, page * PAGE) }.getOrDefault(emptyList()) }.map(::hitOf)
        }
    }

    companion object {
        const val NAME = "Catalogue eMule"
        private const val PAGE = 500

        /** One file of the catalogue as a result, its link carrying what the list gave. */
        fun hitOf(e: fr.lillite.partage.core.index.Ed2kCatalogEntry): SearchHit {
            val name = Links.safeName(e.name)
            return SearchHit(
                title = name, size = e.size, link = Links.ed2kLink(name, e.size, e.md4, e.aich, emptyList(), e.sources),
                // the sources a list names are old addresses, never checked: not counted as sources
                network = NetworkId.KAD, origin = NAME, id = ContentId.Ed2kHash(e.md4),
            )
        }
    }
}
