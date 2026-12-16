package fr.lillite.partage.search.media

import fr.lillite.partage.core.MediaDb
import fr.lillite.partage.core.TitleVariants
import fr.lillite.partage.core.Work
import fr.lillite.partage.core.WorkKind
import fr.lillite.partage.core.WorkMerger
import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.core.normalize
import fr.lillite.partage.search.KeyGuide
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import java.io.File

/** A field of a media database's settings: a key, an id, a password… */
data class MediaKeyField(val id: String, val label: String, val secret: Boolean = true, val optional: Boolean = false)

/**
 * A media database the app knows: what it holds, what it needs, how to get it (with links to the
 * database's own pages), and the credit it asks for.
 */
data class MediaDbInfo(
    val id: String,
    val name: String,
    val content: String,
    val kinds: Set<WorkKind>,
    val fields: List<MediaKeyField> = emptyList(),
    /** On by default (databases without a key), or as soon as its key is entered. */
    val defaultOn: Boolean = true,
    val guide: KeyGuide? = null,
    /** The credit the database's terms ask for, shown in « À propos ». */
    val credit: String? = null,
    val home: String,
) {
    val needsKey get() = fields.any { !it.optional }
}

object MediaCatalog {
    private fun guide(vararg steps: String, links: List<Pair<String, String>>) = KeyGuide(steps.toList(), links)

    private val byLanguage = java.util.concurrent.ConcurrentHashMap<String, List<MediaDbInfo>>()

    /** Every database, its words in the user's language (CF-62): built once per language. */
    val ALL: List<MediaDbInfo> get() = byLanguage.getOrPut(Texts.language) { build() }

    // a plain list of data, one entry per database: long by nature
    @Suppress("LongMethod")
    private fun build(): List<MediaDbInfo> = listOf(
        MediaDbInfo("tvmaze", "TVmaze", Texts.get("search.media.tvmaze.1"), setOf(WorkKind.SERIES, WorkKind.ANIME), home = "https://www.tvmaze.com/",
            credit = Texts.get("search.media.tvmaze.2")),
        MediaDbInfo("anilist", "AniList", Texts.get("search.media.anilist.1"), setOf(WorkKind.ANIME), home = "https://anilist.co/"),
        MediaDbInfo("kitsu", "Kitsu", Texts.get("search.media.kitsu.1"), setOf(WorkKind.ANIME), home = "https://kitsu.app/"),
        MediaDbInfo("jikan", "Jikan (MyAnimeList)", Texts.get("search.media.jikan.1"), setOf(WorkKind.ANIME), home = "https://jikan.moe/"),
        MediaDbInfo("musicbrainz", "MusicBrainz", Texts.get("search.media.musicbrainz.1"), setOf(WorkKind.MUSIC), home = "https://musicbrainz.org/"),
        MediaDbInfo("openlibrary", "Open Library", Texts.get("search.media.openlibrary.1"), setOf(WorkKind.BOOK), home = "https://openlibrary.org/"),
        MediaDbInfo("googlebooks", "Google Books", Texts.get("search.media.googlebooks.1"), setOf(WorkKind.BOOK), home = "https://books.google.com/",
            fields = listOf(MediaKeyField("key", Texts.get("search.media.googlebooks.2"), optional = true)),
            guide = guide(Texts.get("search.media.googlebooks.3"),
                Texts.get("search.media.googlebooks.4"),
                Texts.get("search.media.googlebooks.5"),
                links = listOf(Texts.get("search.media.googlebooks.6") to "https://console.cloud.google.com/apis/credentials"))),
        MediaDbInfo("wikidata", "Wikidata", Texts.get("search.media.wikidata.1") +
            Texts.get("search.media.wikidata.2"),
            setOf(WorkKind.MOVIE, WorkKind.SERIES, WorkKind.ANIME, WorkKind.MUSIC, WorkKind.BOOK, WorkKind.GAME),
            home = "https://www.wikidata.org/", credit = Texts.get("search.media.wikidata.3")),
        // OE-29 to OE-34: databases without a key, on from the start
        MediaDbInfo("itunes", "iTunes (Apple)", Texts.get("search.media.itunes.1"),
            setOf(WorkKind.MOVIE, WorkKind.SERIES, WorkKind.MUSIC, WorkKind.BOOK), home = "https://www.apple.com/itunes/",
            credit = Texts.get("search.media.itunes.2")),
        MediaDbInfo("mangadex", "MangaDex", Texts.get("search.media.mangadex.1"), setOf(WorkKind.BOOK), home = "https://mangadex.org/",
            credit = Texts.get("search.media.mangadex.2")),
        MediaDbInfo("anilistmanga", "AniList (mangas)", Texts.get("search.media.anilistmanga.1"), setOf(WorkKind.BOOK), home = "https://anilist.co/"),
        MediaDbInfo("shikimori", "Shikimori", Texts.get("search.media.shikimori.1"), setOf(WorkKind.ANIME), home = "https://shikimori.io/",
            credit = Texts.get("search.media.shikimori.2")),
        MediaDbInfo("deezer", "Deezer", Texts.get("search.media.deezer.1"), setOf(WorkKind.MUSIC), home = "https://www.deezer.com/", credit = Texts.get("search.media.deezer.2")),
        MediaDbInfo("gutendex", "Projet Gutenberg", Texts.get("search.media.gutendex.1"), setOf(WorkKind.BOOK), home = "https://www.gutenberg.org/",
            credit = Texts.get("search.media.gutendex.2")),
        MediaDbInfo("anidb", "AniDB (titres)", Texts.get("search.media.anidb.1"),
            setOf(WorkKind.ANIME), home = "https://anidb.net/", credit = Texts.get("search.media.anidb.2")),
        MediaDbInfo("tmdb", "TMDB", Texts.get("search.media.tmdb.1"), setOf(WorkKind.MOVIE, WorkKind.SERIES, WorkKind.ANIME),
            fields = listOf(MediaKeyField("key", Texts.get("search.media.tmdb.2"))), home = "https://www.themoviedb.org/",
            credit = "This product uses the TMDB API but is not endorsed or certified by TMDB.",
            guide = guide(Texts.get("search.media.tmdb.4"),
                Texts.get("search.media.tmdb.5"),
                Texts.get("search.media.tmdb.6"),
                links = listOf(Texts.get("search.media.tmdb.7") to "https://www.themoviedb.org/settings/api"))),
        MediaDbInfo("omdb", "OMDb", Texts.get("search.media.omdb.1"), setOf(WorkKind.MOVIE, WorkKind.SERIES),
            fields = listOf(MediaKeyField("key", Texts.get("search.media.omdb.2"))), home = "https://www.omdbapi.com/",
            guide = guide(Texts.get("search.media.omdb.3"),
                Texts.get("search.media.omdb.4"),
                Texts.get("search.media.omdb.5"),
                links = listOf(Texts.get("search.media.omdb.6") to "https://www.omdbapi.com/apikey.aspx"))),
        MediaDbInfo("trakt", "Trakt", Texts.get("search.media.trakt.1"), setOf(WorkKind.MOVIE, WorkKind.SERIES),
            fields = listOf(MediaKeyField("clientId", "Client ID")), home = "https://trakt.tv/",
            guide = guide(Texts.get("search.media.trakt.3"),
                Texts.get("search.media.trakt.4"),
                links = listOf(Texts.get("search.media.trakt.5") to "https://trakt.tv/oauth/applications"))),
        MediaDbInfo("mal", "MyAnimeList", Texts.get("search.media.mal.1"), setOf(WorkKind.ANIME),
            fields = listOf(MediaKeyField("clientId", "Client ID")), home = "https://myanimelist.net/",
            guide = guide(Texts.get("search.media.mal.3"),
                Texts.get("search.media.mal.4"),
                links = listOf(Texts.get("search.media.mal.5") to "https://myanimelist.net/apiconfig"))),
        MediaDbInfo("discogs", "Discogs", Texts.get("search.media.discogs.1"), setOf(WorkKind.MUSIC),
            fields = listOf(MediaKeyField("token", Texts.get("search.media.discogs.2"))), home = "https://www.discogs.com/",
            guide = guide(Texts.get("search.media.discogs.3"),
                Texts.get("search.media.discogs.4"),
                links = listOf(Texts.get("search.media.discogs.5") to "https://www.discogs.com/settings/developers")), credit = Texts.get("search.media.discogs.6")),
        MediaDbInfo("lastfm", "Last.fm", Texts.get("search.media.lastfm.1"), setOf(WorkKind.MUSIC),
            fields = listOf(MediaKeyField("key", Texts.get("search.media.lastfm.2"))), home = "https://www.last.fm/",
            guide = guide(Texts.get("search.media.lastfm.3"),
                Texts.get("search.media.lastfm.4"),
                links = listOf(Texts.get("search.media.lastfm.5") to "https://www.last.fm/api")), credit = Texts.get("search.media.lastfm.6")),
        MediaDbInfo("igdb", "IGDB", Texts.get("search.media.igdb.1"), setOf(WorkKind.GAME),
            fields = listOf(MediaKeyField("clientId", Texts.get("search.media.igdb.2")), MediaKeyField("secret", Texts.get("search.media.igdb.3"))), home = "https://www.igdb.com/",
            guide = guide(Texts.get("search.media.igdb.4"),
                Texts.get("search.media.igdb.5"),
                Texts.get("search.media.igdb.6"),
                links = listOf(Texts.get("search.media.igdb.7") to "https://dev.twitch.tv/console/apps"))),
        MediaDbInfo("rawg", "RAWG", Texts.get("search.media.rawg.1"), setOf(WorkKind.GAME),
            fields = listOf(MediaKeyField("key", Texts.get("search.media.rawg.2"))), home = "https://rawg.io/", credit = Texts.get("search.media.rawg.3"),
            guide = guide(Texts.get("search.media.rawg.4"),
                Texts.get("search.media.rawg.5"),
                links = listOf(Texts.get("search.media.rawg.6") to "https://rawg.io/login/?forward=developer"))),
        MediaDbInfo("comicvine", "Comic Vine", Texts.get("search.media.comicvine.1"), setOf(WorkKind.BOOK),
            fields = listOf(MediaKeyField("key", Texts.get("search.media.comicvine.2"))), home = "https://comicvine.gamespot.com/",
            guide = guide(Texts.get("search.media.comicvine.3"),
                Texts.get("search.media.comicvine.4"),
                links = listOf(Texts.get("search.media.comicvine.5") to "https://comicvine.gamespot.com/api/")), credit = Texts.get("search.media.comicvine.6")),
        MediaDbInfo("tvdb", "TheTVDB", Texts.get("search.media.tvdb.1"), setOf(WorkKind.SERIES, WorkKind.MOVIE, WorkKind.ANIME),
            fields = listOf(MediaKeyField("key", Texts.get("search.media.tvdb.2")), MediaKeyField("pin", Texts.get("search.media.tvdb.3"), optional = true)), home = "https://thetvdb.com/",
            credit = "Metadata provided by TheTVDB. Please consider adding missing information or subscribing.",
            guide = guide(Texts.get("search.media.tvdb.5"),
                Texts.get("search.media.tvdb.6"),
                Texts.get("search.media.tvdb.7"),
                links = listOf(Texts.get("search.media.tvdb.8") to "https://thetvdb.com/api-information"))),
        // OE-35: Simkl, with the user's free client id
        MediaDbInfo("simkl", "Simkl", Texts.get("search.media.simkl.1"), setOf(WorkKind.MOVIE, WorkKind.SERIES, WorkKind.ANIME),
            fields = listOf(MediaKeyField("clientId", "Client ID")), home = "https://simkl.com/",
            credit = Texts.get("search.media.simkl.3"),
            guide = guide(Texts.get("search.media.simkl.4"),
                Texts.get("search.media.simkl.5"),
                Texts.get("search.media.simkl.6"),
                links = listOf(Texts.get("search.media.simkl.7") to "https://simkl.com/settings/developer/"))),
        // OE-36, OE-25: options downloaded on Wi-Fi only, turned on in « Bases »
        MediaDbInfo("animeoffline", Texts.get("search.media.animeoffline.name"), Texts.get("search.media.animeoffline.1") +
            Texts.get("search.media.animeoffline.2"),
            setOf(WorkKind.ANIME), defaultOn = false, home = "https://github.com/manami-project/anime-offline-database",
            credit = Texts.get("search.media.animeoffline.3")),
        MediaDbInfo("imdbakas", Texts.get("search.media.imdbakas.name"), Texts.get("search.media.imdbakas.1") +
            Texts.get("search.media.imdbakas.2"),
            setOf(WorkKind.MOVIE, WorkKind.SERIES), defaultOn = false, home = "https://www.imdb.com/"),
        MediaDbInfo("imdbfiles", "IMDb (fichiers)", Texts.get("search.media.imdbfiles.1"),
            setOf(WorkKind.MOVIE, WorkKind.SERIES, WorkKind.GAME), defaultOn = false, home = "https://www.imdb.com/",
            credit = "Information courtesy of IMDb (https://www.imdb.com). Used with permission."),
    )

    fun info(id: String) = ALL.firstOrNull { it.id == id }

    /**
     * The databases to ask, built from what the user turned on and the keys they entered
     * ([keys] holds « base.champ » → value). A database without its key is left out.
     */
    fun build(on: Set<String>, keys: Map<String, String>, dir: File, client: OkHttpClient, language: String = "fr-FR"): List<MediaDb> {
        fun k(db: String, f: String) = keys["$db.$f"]?.trim()?.takeIf { it.isNotEmpty() }
        return ALL.filter { it.id in on }.flatMap { i ->
            when (i.id) {
                // one iTunes database per kind of media, sharing Apple's pace (OE-29)
                "itunes" -> ItunesDb.Media.entries.map { ItunesDb(it, ItunesDb.country(language), client) }
                else -> listOfNotNull(one(i, ::k, dir, client, language))
            }
        }
    }

    private fun one(i: MediaDbInfo, k: (String, String) -> String?, dir: File, client: OkHttpClient, language: String): MediaDb? =
        FREE[i.id]?.invoke(client) ?: KEYED[i.id]?.invoke(k, client) ?: when (i.id) {
            // the bridge (MediaSearch completes the cards with it) and, since OE-28, a database searched too
            "wikidata" -> WikidataDb(client, language = language)
            "anidb" -> AniDbTitles(File(dir, "anidb"), client)
            "tmdb" -> k("tmdb", "key")?.let { TmdbDb(it, language, client) }
            "imdbfiles" -> ImdbDataset(File(dir, "imdb"), client).takeIf { it.ready }
            "animeoffline" -> AnimeOfflineDb(File(dir, "animes"), client).takeIf { it.ready }
            else -> null // imdbakas: titles only, see [titleSources]
        }

    /** The databases without key or file. */
    private val FREE: Map<String, (OkHttpClient) -> MediaDb> = mapOf(
        "tvmaze" to { c -> TvMazeDb(c) },
        "anilist" to { c -> AniListDb(c) },
        "kitsu" to { c -> KitsuDb(c) },
        "jikan" to { c -> JikanDb(c) },
        "musicbrainz" to { c -> MusicBrainzDb(c) },
        "openlibrary" to { c -> OpenLibraryDb(c) },
        "mangadex" to { c -> MangaDexDb(c) },
        "anilistmanga" to { c -> AniListMangaDb(c) },
        "shikimori" to { c -> ShikimoriDb(c) },
        "deezer" to { c -> DeezerDb(c) },
        "gutendex" to { c -> GutendexDb(c) },
    )

    /** The databases that need the user's key (none without it), Google Books with or without. */
    private val KEYED: Map<String, ((String, String) -> String?, OkHttpClient) -> MediaDb?> = mapOf(
        "googlebooks" to { k, c -> GoogleBooksDb(k("googlebooks", "key"), c) },
        "omdb" to { k, c -> k("omdb", "key")?.let { OmdbDb(it, c) } },
        "trakt" to { k, c -> k("trakt", "clientId")?.let { TraktDb(it, c) } },
        "mal" to { k, c -> k("mal", "clientId")?.let { MalDb(it, c) } },
        "discogs" to { k, c -> k("discogs", "token")?.let { DiscogsDb(it, c) } },
        "lastfm" to { k, c -> k("lastfm", "key")?.let { LastFmDb(it, c) } },
        "igdb" to { k, c -> k("igdb", "clientId")?.let { id -> k("igdb", "secret")?.let { IgdbDb(id, it, c) } } },
        "rawg" to { k, c -> k("rawg", "key")?.let { RawgDb(it, c) } },
        "comicvine" to { k, c -> k("comicvine", "key")?.let { ComicVineDb(it, c) } },
        "tvdb" to { k, c -> k("tvdb", "key")?.let { TvdbDb(it, k("tvdb", "pin"), c) } },
        "simkl" to { k, c -> k("simkl", "clientId")?.let { SimklDb(it, c) } },
    )

    /**
     * The databases that give every title of a work (OE-16): those of [dbs] that can, and the
     * [extra] ones that are not searched for works (Wikidata as the bridge, IMDb's titles).
     */
    fun titleSources(dbs: List<MediaDb>, extra: List<fr.lillite.partage.core.TitleSource> = emptyList()): List<fr.lillite.partage.core.TitleSource> =
        (dbs.filterIsInstance<fr.lillite.partage.core.TitleSource>() + extra).distinctBy { it.name }

    /** On by default: every database without a key, except the IMDb files (an option). */
    val DEFAULT_ON: Set<String> = ALL.filter { it.defaultOn && !it.needsKey }.map { it.id }.toSet() +
        ALL.filter { it.needsKey }.map { it.id }.toSet()
}

/** What a works search has so far. [retry]: the other spelling tried when nothing was found (OE-38). */
data class WorkResults(val works: List<Work>, val asked: List<String>, val answered: Set<String>, val errors: Map<String, String>, val retry: String? = null) {
    val done get() = answered.size + errors.size >= asked.size
}

/**
 * Asks every chosen database at once, each at its own pace, and gives the merged cards as answers
 * come in (one card per work). Answers are kept 24 hours, so asking again costs the databases nothing.
 * Wikidata then completes the first cards with the numbers the other databases know them by.
 * When every database answered and none found anything, the text is tried again without accents,
 * punctuation, leading article or subtitle (OE-38).
 */
class MediaSearch(private val wikidata: WikidataDb? = null, private val now: () -> Long = System::currentTimeMillis) {
    private val cache = object : LinkedHashMap<String, Pair<Long, List<Work>>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, List<Work>>>) = size > 200
    }

    private fun cached(key: String): List<Work>? = synchronized(cache) { cache[key]?.takeIf { now() - it.first < TTL_MS }?.second }
    private fun keep(key: String, works: List<Work>) = synchronized(cache) { cache[key] = now() to works }

    /** Other spellings of [text] worth a second try (OE-38), in order, without repeats. */
    fun retries(text: String): List<String> {
        val t = text.trim()
        return listOfNotNull(
            TitleVariants.withoutAccents(t),
            TitleVariants.withoutPunctuation(TitleVariants.withoutAccents(t)),
            TitleVariants.withoutArticle(TitleVariants.withoutPunctuation(TitleVariants.withoutAccents(t))),
            TitleVariants.withoutSubtitle(t),
        ).map { it.trim() }.filter { it.isNotEmpty() && TitleVariants.key(it) != TitleVariants.key(t) }.distinctBy { TitleVariants.key(it) }.take(MAX_RETRIES)
    }

    fun search(text: String, dbs: List<MediaDb>, kind: WorkKind? = null): Flow<WorkResults> = channelFlow {
        val chosen = dbs.filter { kind == null || kind in it.kinds }
        val asked = chosen.map { it.name }
        val answers = LinkedHashMap<String, List<Work>>()
        val errors = LinkedHashMap<String, String>()
        var retry: String? = null
        fun merged() = WorkMerger.merge(answers.values.flatten()).filter { kind == null || it.kind == kind }

        /** Every chosen database for [q], answers in as they come. */
        suspend fun round(q: String, report: Boolean) = coroutineScope {
            val inbox = Channel<Pair<String, Result<List<Work>>>>(Channel.UNLIMITED)
            // same words, same accents: the same answer (a spelling without accents is asked for real)
            val k = TitleVariants.key(q)
            for (db in chosen) launch {
                val key = db.name + "|" + k
                val r = cached(key)?.let { Result.success(it) } ?: runCatching {
                    withTimeoutOrNull(TIMEOUT_MS) { db.search(q) } ?: throw java.io.IOException(Texts.get("search.media.timeout", TIMEOUT_MS / 1000))
                }.onSuccess { keep(key, it) }
                inbox.send(db.name to r)
            }
            repeat(chosen.size) {
                val (name, r) = inbox.receive()
                if (report) {
                    r.onSuccess { answers[name] = it }.onFailure { errors[name] = it.message ?: it.toString() }
                    send(WorkResults(merged(), asked, answers.keys.toSet(), errors.toMap()))
                } else r.onSuccess { if (it.isNotEmpty()) answers[name] = (answers[name].orEmpty() + it) }
            }
        }
        round(text, report = true)
        // OE-38: nothing at all, though some database answered: other spellings, one after the other
        if (merged().isEmpty() && answers.isNotEmpty()) for (other in retries(text)) {
            round(other, report = false)
            if (merged().isNotEmpty()) {
                retry = other
                send(WorkResults(merged(), asked, answers.keys.toSet(), errors.toMap(), retry))
                break
            }
        }
        coroutineScope {
            // the bridge: the first cards get the numbers they lack (IMDb for an anime, AniDB for a film…)
            val wd = wikidata ?: return@coroutineScope
            val first = merged()
            if (first.isEmpty()) return@coroutineScope
            val enriched = first.take(ENRICH).map { w ->
                async {
                    if (w.ids.copy(year = null).isEmpty) return@async w // nothing to look it up by
                    val key = "wikidata-enrich|" + w.kind + "|" + w.ids + "|" + normalize(w.title)
                    cached(key)?.firstOrNull() ?: runCatching { withTimeoutOrNull(TIMEOUT_MS) { wd.enrich(w) } }.getOrNull()?.also { keep(key, listOf(it)) } ?: w
                }
            }.map { it.await() }
            send(WorkResults(WorkMerger.merge(enriched + first.drop(ENRICH)), asked, answers.keys.toSet(), errors.toMap(), retry))
        }
    }

    companion object {
        const val TTL_MS = 24L * 3600 * 1000
        const val TIMEOUT_MS = 30_000L
        const val ENRICH = 5

        /** Other spellings tried at most when nothing was found (OE-38). */
        const val MAX_RETRIES = 3
    }
}
