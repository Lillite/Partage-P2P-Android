package fr.lillite.partage.search

import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchPager

/**
 * DG-29: a « site: » feed reads the site's latest uploads page after page until it meets an item
 * it already had, so that a busy public site that uploaded more than a page between two readings
 * loses nothing. Polite: the first reading takes one page only (nothing to catch up), then at most
 * [MAX_PAGES] pages, through the site's own pace rules.
 */
object SiteCatchUp {
    const val MAX_PAGES = 3

    fun keyOf(h: SearchHit): String = h.id?.key ?: h.link

    suspend fun read(pager: SearchPager, known: Set<String>, maxPages: Int = MAX_PAGES): List<SearchHit> {
        val out = ArrayList<SearchHit>()
        val pages = if (known.isEmpty()) 1 else maxPages
        for (page in 0 until pages) {
            var met = false
            val more = pager.next { h -> out += h; if (keyOf(h) in known) met = true }
            if (met || !more) break
        }
        return out
    }
}
