package fr.lillite.partage.find

import fr.lillite.partage.EmuleSettingsCatalog
import fr.lillite.partage.WhatsNew
import fr.lillite.partage.bittorrent.BtSettingsCatalog
import fr.lillite.partage.core.find.FindEntry
import fr.lillite.partage.core.find.FindKind
import fr.lillite.partage.nav.PageRegistry
import fr.lillite.partage.networks.NetworkCatalog
import fr.lillite.partage.ui.EMULE_FAMILIES
import fr.lillite.partage.ui.Glossary

/**
 * OA-30: what the universal search finds that does not change while the app runs (the pages of
 * the register, every setting of the app, of BitTorrent and of eMule, every line of « Tous les
 * réseaux », the glossary and the Nouveautés), as entries of the index, each with its full place
 * (OA-31). The [FindEntry.id] says where a tap leads: « route:x » a page, « bt:key » a BitTorrent
 * setting, « set:route:section:title » a setting of a page, « net:id » a line of Tous les réseaux,
 * « glo:word » a word of the glossary, « news:n » a line of the Nouveautés.
 */
object AppFind {
    /**
     * A setting of the generated index (assets/reglages.tsv, reglages-en.tsv in English): page,
     * section, title, summary in the language of the app, then (lot L3) the French section and
     * title, which place the setting and read its value whatever the language.
     */
    data class IndexedSetting(
        val page: String,
        val section: String,
        val title: String,
        val summary: String,
        val sectionFr: String = section,
        val titleFr: String = title,
    )

    fun parseSettings(tsv: String): List<IndexedSetting> = tsv.lineSequence().mapNotNull { l ->
        val c = l.split('\t')
        if (c.size >= 3 && c[2].isNotBlank()) {
            IndexedSetting(c[0], c[1], c[2], c.getOrElse(3) { "" }, c.getOrElse(4) { c[1] }, c.getOrElse(5) { c[2] }.ifBlank { c[2] })
        } else {
            null
        }
    }.toList()

    private val pageTitles: Set<String> by lazy { fr.lillite.partage.ui.PAGES.map { it.first }.toSet() }

    /** The full place of a page, as the user goes there (« BitTorrent › Réglages › Connexion »). */
    fun placeOf(route: String): List<String> = PageRegistry.resolve(route)?.target?.toString()?.split(" › ").orEmpty()

    /** OA-30: every page of the register, a tool when it sits in an Outils sub-tab. */
    fun pages(): List<FindEntry> = PageRegistry.searchable().map { p -> entryOf(p) }

    /**
     * Every setting shown on a page of the app (the index generated from the screens), with its page
     * and section; eMule's own lines are placed in their family (OA-60: « eMule › Réglages ›
     * Connexion › Ports »).
     */
    fun settings(index: List<IndexedSetting>): List<FindEntry> = index.filterNot { i ->
        // OA-90: a line of the main list of Réglages that is a page is found as that page, which it opens
        i.page == "app" && (i.title in pageTitles || PageRegistry.searchable().any { it.title == i.title })
    }.map { i ->
        val path = if (i.page == "emule") {
            val family = EMULE_FAMILIES.firstOrNull { (_, sections) -> i.sectionFr in sections }?.first
            listOfNotNull("eMule", "Réglages", family, i.section.ifBlank { null })
        } else {
            // the page itself is part of the place: « Réglages › Apparence et affichage › Texte »
            placeOf(i.page) + listOfNotNull(PageRegistry.resolve(i.page)?.title, i.section.ifBlank { null })
        }
        // the section is part of the id: one page can hold two lines of the same title (« Filtre IP »…);
        // the French words, so an id stays the same in both languages
        val id = "set:" + i.page + ":" + i.sectionFr + ":" + i.titleFr
        FRENCH_TITLES[id] = i.titleFr
        FindEntry(id, FindKind.SETTING, i.title, path.distinct(), i.summary)
    }.distinctBy { it.id }

    /** Every setting of the BitTorrent catalogue, in its family and section (« BitTorrent › Réglages › Connexion › … »). */
    fun btSettings(): List<FindEntry> = BtSettingsCatalog.items.map { item ->
        val family = placeOf(item.section.name).ifEmpty { listOf("BitTorrent", "Réglages") }
        FindEntry("bt:" + item.key, FindKind.SETTING, item.label, (family + item.section.title).distinct(), item.help, listOf(item.key))
    }

    /** OA-30: every line of « Tous les réseaux », in its family (its state is read when it is shown). */
    fun networks(): List<FindEntry> = NetworkCatalog.items.map { n ->
        FindEntry("net:" + n.id, FindKind.NETWORK, n.title, listOf("Réglages", "Tous les réseaux", n.family.title), n.help, n.keys)
    }

    fun glossary(): List<FindEntry> = Glossary.terms.map { t ->
        FindEntry("glo:" + t.word, FindKind.GLOSSARY, t.word, listOf("Réglages", "Aide et glossaire"), t.text, t.also)
    }

    /** Each line of the Nouveautés, under the title of its section. */
    fun news(sections: List<WhatsNew.Section>): List<FindEntry> = sections.flatMapIndexed { s, sec ->
        sec.lines.mapIndexed { l, line ->
            FindEntry("news:$s:$l", FindKind.NEWS, sec.title, listOf("Réglages", "Nouveautés") + listOfNotNull(sec.date?.toString()), line)
        }
    }

    /** OA-31: the value of an eMule setting found by its title on the page, or null when the line holds none. */
    fun emuleValue(title: String, e: fr.lillite.partage.EmuleSettings): String? = emuleValue(title, EmuleSettingsCatalog.values(e))

    /** The same, [values] read once for all the lines of a search. */
    fun emuleValue(title: String, values: (String) -> String): String? =
        EmuleSettingsCatalog.forScreen(title).firstOrNull()?.let { values(it.key) }?.takeIf { it.isNotBlank() }

    /** OA-31: the value of a BitTorrent setting (a secret one is never shown). */
    fun btValue(key: String, s: fr.lillite.partage.bittorrent.BtSettings): String? {
        val item = BtSettingsCatalog.items.firstOrNull { it.key == key } ?: return null
        if (item is fr.lillite.partage.bittorrent.SettingItem.Text && item.secret) return null
        return item.display(s).takeIf { it.isNotBlank() }
    }
}

/** OA-30: the line of a page of the register, a tool when it sits in an Outils sub-tab. */
private fun entryOf(p: PageRegistry.AppPage): FindEntry {
    val place = p.target.toString().split(" › ")
    return FindEntry(
        "route:" + p.id, if ("Outils" in place) FindKind.TOOL else FindKind.PAGE, p.title, place,
        words = p.keywords + p.aliases,
    )
}

/** OA-70, OA-71: the line of the page a route (or an old route) opens, as the search shows it; null for no page. */
fun findPageEntry(route: String): FindEntry? = PageRegistry.resolve(route)?.let { entryOf(it).copy(words = emptyList()) }

/** Lot L3: the French title of each setting found, by the id of its entry (its value is read by that title). */
private val FRENCH_TITLES = java.util.concurrent.ConcurrentHashMap<String, String>()

/** The French title of [e], the one the catalogue of eMule knows; [FindEntry.title] when it has none. */
internal fun frenchTitleOf(e: FindEntry): String = FRENCH_TITLES[e.id] ?: e.title

/**
 * The pages of the register alone, searched like « Rechercher partout » (same words, synonyms,
 * accents, plurals, one letter wrong), for the other search fields of the app: Réglages and
 * BitTorrent › Réglages find every page, not only their own settings.
 */
object PageFind {
    /** Pages listed at most by one search field. */
    const val MAX = 12

    /** The index once made, or null: a field opened again shows its pages at once. */
    @Volatile var cached: fr.lillite.partage.core.find.FindIndex? = null
        private set

    /** The index of the pages, made once ([synonyms]: the text of the synonyms file; not kept when it could not be read). */
    fun index(synonyms: () -> String): fr.lillite.partage.core.find.FindIndex = cached ?: synonyms().let { text ->
        fr.lillite.partage.core.find.FindIndex.EMPTY.withSynonyms(fr.lillite.partage.core.find.FindSynonyms.parse(text))
            .withPart("pages", AppFind.pages()).also { if (text.isNotBlank()) cached = it }
    }

    /** The ids of the pages [query] finds, best first. */
    fun search(index: fr.lillite.partage.core.find.FindIndex, query: String, max: Int = MAX): List<String> =
        index.search(query, setOf(fr.lillite.partage.core.find.FindGroup.PAGES), max).map { it.entry.id.removePrefix("route:") }
}
