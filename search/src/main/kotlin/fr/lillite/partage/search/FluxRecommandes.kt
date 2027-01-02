package fr.lillite.partage.search

import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.search.cardigann.CardigannCatalog
import fr.lillite.partage.search.trackers.NativeTrackers

/**
 * Cahier DG-18 / DG-19 : des flux prêts à l'emploi pour que le Flux ne soit jamais vide.
 *
 * Chaque flux du catalogue est un flux « site:id » : les dernières mises en ligne d'un site public
 * que la Recherche interroge déjà, lues par la définition du site (aucune adresse inventée ici),
 * plus Internet Archive. Jamais un tracker privé, un site à compte ni un site bloqué.
 *
 * Au premier lancement (une seule fois, [firstRun]), si aucun flux n'existe, les flux de contenu
 * libre ([free]) sont ajoutés : ils ne posent aucun problème de droits et donnent tout de suite
 * des nouveautés. Les autres s'ajoutent d'un geste.
 */
object FluxRecommandes {
    /** Pseudo-identifiant du flux Internet Archive (pas un site de la Recherche par définition). */
    const val ARCHIVE = "internet-archive"

    /** DG-32: the PeerTube server whose latest videos feed the Flux when none is added (Sepia Search has no such list). */
    const val PEERTUBE_NAME = "PeerTube (Framatube)"
    const val PEERTUBE_URL = "https://framatube.org"

    /** Contenu libre : ajouté d'office la première fois. */
    val FREE = listOf("linuxtracker", "academictorrents", ARCHIVE)

    /** Noms des sites libres, pour les proposer avant même que la liste des sites soit téléchargée (installation neuve). */
    private val FREE_NAMES = mapOf("linuxtracker" to "LinuxTracker", "academictorrents" to "Academic Torrents")

    enum class Theme(private val labelKey: String) {
        FREE("search.flux.theme.free"), ANIME("search.flux.theme.anime"), SERIES("search.flux.theme.series"), BOOKS("search.flux.theme.books"),
        MUSIC("search.flux.theme.music"), GAMES("search.flux.theme.games"), RUSSIAN("search.flux.theme.russian"), ASIAN("search.flux.theme.asian"), GENERAL("search.flux.theme.general"),
        ;

        /** In the user's language (CF-62). */
        val label: String get() = Texts.get(labelKey)
    }

    /** Le thème de chaque site public activé par défaut dans la Recherche ; un site absent d'ici va dans « Généralistes ». */
    private val THEMES: Map<String, Theme> = mapOf(
        "linuxtracker" to Theme.FREE, "academictorrents" to Theme.FREE, ARCHIVE to Theme.FREE, "btetree" to Theme.FREE,
        "nyaasi" to Theme.ANIME, "subsplease" to Theme.ANIME, "anisource" to Theme.ANIME, "acgrip" to Theme.ANIME,
        "anibt" to Theme.ANIME, "bangumi-moe" to Theme.ANIME, "dmhy" to Theme.ANIME, "mikan" to Theme.ANIME,
        "nipponsei" to Theme.ANIME, "shanaproject" to Theme.ANIME, "tokyotosho" to Theme.ANIME, "anirena" to Theme.ANIME,
        "nekobt" to Theme.ANIME, "anilibria" to Theme.ANIME,
        "eztv" to Theme.SERIES, "newstudio" to Theme.SERIES,
        "ebookbay" to Theme.BOOKS, "audiobookbay" to Theme.BOOKS, "epublibre" to Theme.BOOKS,
        "pandacd" to Theme.MUSIC,
        "fitgirl" to Theme.GAMES, "dodi" to Theme.GAMES, "byrutor" to Theme.GAMES, "blueroms" to Theme.GAMES,
        "mactorrentsdownload" to Theme.GAMES, "pctorrent" to Theme.GAMES,
        "rutor" to Theme.RUSSIAN, "noname-club" to Theme.RUSSIAN, "megapeer" to Theme.RUSSIAN, "rutracker-ru" to Theme.RUSSIAN,
        "bigfangroup" to Theme.RUSSIAN, "world-torrent" to Theme.RUSSIAN, "torrentby" to Theme.RUSSIAN, "zamundalife" to Theme.RUSSIAN,
        "52bt" to Theme.ASIAN, "torrentsome" to Theme.ASIAN, "torrenttip" to Theme.ASIAN,
    )

    data class Entry(val id: String, val name: String, val theme: Theme) {
        /** L'adresse du flux, telle que l'automatisation RSS la lit. */
        val url: String get() = RssAutomation.SITE + id
        val free: Boolean get() = id in FREE
    }

    data class Site(val id: String, val name: String, val needsAccount: Boolean)

    fun site(s: CardigannCatalog.Site) = Site(s.id, s.name, s.needsAccount)

    /**
     * Le catalogue : chaque site public activé dans la Recherche (jamais un site à compte ni bloqué),
     * Internet Archive s'il est activé, trié par thème puis par nom.
     */
    fun catalog(sites: List<Site>, enabled: Set<String>, internetArchive: Boolean): List<Entry> {
        val list = sites.asSequence()
            .filter { it.id in enabled && !it.needsAccount && it.id !in CardigannCatalog.BLOCKED && it.id != ARCHIVE && NativeTrackers.get(it.id)?.news != false }
            .distinctBy { it.id }
            .map { Entry(it.id, it.name, THEMES[it.id] ?: Theme.GENERAL) }
            .toMutableList()
        // relecture : la liste des sites n'est pas encore là au tout premier lancement ; les sites libres activés restent proposés
        FREE_NAMES.forEach { (id, name) -> if (id in enabled && list.none { it.id == id }) list += Entry(id, name, Theme.FREE) }
        if (internetArchive) list += Entry(ARCHIVE, "Internet Archive", Theme.FREE)
        return list.sortedWith(compareBy<Entry>({ it.theme.ordinal }, { it.name.lowercase() }))
    }

    /** Les flux libres à ajouter la première fois : seulement ceux que le catalogue propose (site activé). */
    fun freeOf(catalog: List<Entry>): List<Entry> = catalog.filter { it.free }

    /** Version de l'ajout automatique : l'augmenter un jour rejouerait [firstRun] une fois chez tout le monde. */
    const val REV = 1

    /**
     * Ce que le premier lancement ajoute : les flux libres si l'utilisateur n'a encore aucun flux,
     * rien sinon ; rien non plus une fois [doneRev] à jour (un flux retiré n'est jamais réajouté).
     */
    fun firstRun(doneRev: Int, existingFeeds: List<String>, catalog: List<Entry>): List<Entry> =
        if (doneRev >= REV || existingFeeds.isNotEmpty()) emptyList() else freeOf(catalog)
}
