package fr.lillite.partage.core

/** What a work is, for the media databases. */
enum class WorkKind(val label: String, val category: Category) {
    MOVIE("Film", Category.VIDEO),
    SERIES("Série", Category.VIDEO),
    ANIME("Animé", Category.VIDEO),
    MUSIC("Musique", Category.AUDIO),
    BOOK("Livre", Category.DOCUMENT),
    GAME("Jeu", Category.PROGRAM),
    OTHER("Autre", Category.ALL),
}

/**
 * A work as a media database describes it (film, series, anime, album, book…): its titles in every
 * language, year, picture and identifiers, from which the file search is built.
 */
data class Work(
    val title: String,
    val kind: WorkKind,
    val year: Int? = null,
    val originalTitle: String? = null,
    /** Other titles (other languages, romaji, synonyms), most useful first. */
    val altTitles: List<String> = emptyList(),
    val overview: String? = null,
    val poster: String? = null,
    val ids: WorkIds = WorkIds(),
    /** Number of seasons (series) or episodes (anime), when known. */
    val seasons: Int = 0,
    val episodes: Int = 0,
    /** Author, artist or studio. */
    val creator: String? = null,
    /** Databases that gave it. */
    val sources: Set<String> = emptySet(),
    /** Page of the work on the database that gave it. */
    val page: String? = null,
    /** Average rating out of 10, when the database gives one (CF-42). */
    val rating: Double? = null,
    /** Length in minutes (a film, or an episode of a series), when known (CF-42). */
    val runtime: Int? = null,
    /**
     * OE-64: the language the work was first made in (« ja », « en », « zh-hant »…), when a database
     * says it: TMDB's original language, AniList's country of origin, TVDB's original language.
     */
    val originalLanguage: String? = null,
) {
    /** The titles to search files with: the main one, the original, then the others, without repeats. */
    fun searchTitles(max: Int = 4): List<String> =
        (listOf(title) + listOfNotNull(originalTitle) + altTitles).map { it.trim() }.filter { it.isNotEmpty() }
            .distinctBy { normalize(it) }.take(max)

    /** The file search for this work: its identifiers go to the sites that take them, with the title. */
    fun query(title: String = this.title, season: Int = 0, episode: Int = 0, variants: List<String> = emptyList()): SearchQuery = SearchQuery(
        text = title,
        category = kind.category,
        ids = ids.copy(year = ids.year ?: year),
        season = season,
        episode = episode,
        variants = variants,
        series = isSeries(),
    )

    /** RS-17: series, film, or not known (an anime is a series with seasons or several episodes; one episode may be a film or a special). */
    private fun isSeries(): Boolean? = when {
        kind == WorkKind.SERIES -> true
        kind == WorkKind.MOVIE -> false
        kind != WorkKind.ANIME -> null
        seasons > 0 || episodes > 1 -> true
        else -> null
    }

    /** Every title known for this work, as language-less titles (the original first, then the others). */
    fun knownTitles(): List<LangTitle> =
        listOfNotNull(originalTitle?.let { LangTitle(it, originalLanguage) }) + altTitles.map { LangTitle(it) }
}

/** A media database (TMDB, TVmaze, AniList…). */
interface MediaDb {
    val name: String
    /** Kinds of works it knows. */
    val kinds: Set<WorkKind>
    suspend fun search(text: String): List<Work>
}

/** One answer per work: the same identifiers (or the same title and year) from two databases make one card. */
object WorkMerger {
    fun merge(works: List<Work>): List<Work> {
        val out = ArrayList<Work>()
        for (w in works) {
            val i = out.indexOfFirst { same(it, w) }
            if (i < 0) out += w else out[i] = combine(out[i], w)
        }
        return out
    }

    private fun same(a: Work, b: Work): Boolean {
        val x = a.ids; val y = b.ids
        if (x.imdb != null && x.imdb == y.imdb) return true
        if (x.tvdb != null && x.tvdb == y.tvdb) return true
        if (x.mal != null && x.mal == y.mal) return true
        if (x.anilist != null && x.anilist == y.anilist) return true
        if (x.musicbrainz != null && x.musicbrainz == y.musicbrainz) return true
        if (x.tmdb != null && x.tmdb == y.tmdb && a.kind == b.kind) return true
        // OE-40: the numbers of the databases added by the OE list
        if (x.simkl != null && x.simkl == y.simkl) return true
        if (x.kitsu != null && x.kitsu == y.kitsu) return true
        if (x.mangadex != null && x.mangadex == y.mangadex) return true
        if (x.steam != null && x.steam == y.steam) return true
        if (x.igdb != null && x.igdb == y.igdb) return true
        if (x.openlibrary != null && x.openlibrary == y.openlibrary) return true
        if (x.itunes != null && x.itunes == y.itunes) return true
        return a.kind == b.kind && a.year != null && a.year == b.year && normalize(a.title) == normalize(b.title)
    }

    private fun combine(a: Work, b: Work) = a.copy(
        year = a.year ?: b.year,
        originalTitle = a.originalTitle ?: b.originalTitle,
        originalLanguage = a.originalLanguage ?: b.originalLanguage,
        altTitles = (a.altTitles + listOfNotNull(b.title, b.originalTitle) + b.altTitles).distinctBy { normalize(it) }.filter { normalize(it) != normalize(a.title) },
        overview = a.overview ?: b.overview,
        poster = a.poster ?: b.poster,
        ids = WorkIds(
            imdb = a.ids.imdb ?: b.ids.imdb, tmdb = a.ids.tmdb ?: b.ids.tmdb, tvdb = a.ids.tvdb ?: b.ids.tvdb,
            tvmaze = a.ids.tvmaze ?: b.ids.tvmaze, trakt = a.ids.trakt ?: b.ids.trakt, douban = a.ids.douban ?: b.ids.douban,
            anilist = a.ids.anilist ?: b.ids.anilist, mal = a.ids.mal ?: b.ids.mal, anidb = a.ids.anidb ?: b.ids.anidb,
            musicbrainz = a.ids.musicbrainz ?: b.ids.musicbrainz, year = a.ids.year ?: b.ids.year,
            simkl = a.ids.simkl ?: b.ids.simkl, kitsu = a.ids.kitsu ?: b.ids.kitsu, mangadex = a.ids.mangadex ?: b.ids.mangadex,
            steam = a.ids.steam ?: b.ids.steam, igdb = a.ids.igdb ?: b.ids.igdb, openlibrary = a.ids.openlibrary ?: b.ids.openlibrary,
            itunes = a.ids.itunes ?: b.ids.itunes,
        ),
        seasons = maxOf(a.seasons, b.seasons),
        episodes = maxOf(a.episodes, b.episodes),
        creator = a.creator ?: b.creator,
        sources = a.sources + b.sources,
        page = a.page ?: b.page,
        rating = a.rating ?: b.rating,
        runtime = a.runtime ?: b.runtime,
    )
}
