package fr.lillite.partage.search.media

import fr.lillite.partage.core.MediaDb
import fr.lillite.partage.core.TitleVariants
import fr.lillite.partage.core.Work
import fr.lillite.partage.core.WorkKind
import fr.lillite.partage.core.WorkMerger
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

    val ALL: List<MediaDbInfo> = listOf(
        MediaDbInfo("tvmaze", "TVmaze", "Séries, saisons, identifiants IMDb et TVDB", setOf(WorkKind.SERIES, WorkKind.ANIME), home = "https://www.tvmaze.com/",
            credit = "Données séries : TVmaze (CC BY-SA)"),
        MediaDbInfo("anilist", "AniList", "Animés, titres japonais et romaji, numéros MyAnimeList", setOf(WorkKind.ANIME), home = "https://anilist.co/"),
        MediaDbInfo("kitsu", "Kitsu", "Animés, numéros AniDB et MyAnimeList", setOf(WorkKind.ANIME), home = "https://kitsu.app/"),
        MediaDbInfo("jikan", "Jikan (MyAnimeList)", "Animés de MyAnimeList, sans clé (plus lent)", setOf(WorkKind.ANIME), home = "https://jikan.moe/"),
        MediaDbInfo("musicbrainz", "MusicBrainz", "Albums et artistes", setOf(WorkKind.MUSIC), home = "https://musicbrainz.org/"),
        MediaDbInfo("openlibrary", "Open Library", "Livres et auteurs", setOf(WorkKind.BOOK), home = "https://openlibrary.org/"),
        MediaDbInfo("googlebooks", "Google Books", "Livres", setOf(WorkKind.BOOK), home = "https://books.google.com/",
            fields = listOf(MediaKeyField("key", "Clé API (facultative)", optional = true)),
            guide = guide("Sans clé, Google Books marche pour un usage léger.",
                "Pour lever la limite : dans la console Google Cloud, crée un projet, active « Books API », puis crée une clé API.",
                "Colle-la ici. Elle reste chiffrée sur ton téléphone.",
                links = listOf("Ouvrir la console Google Cloud" to "https://console.cloud.google.com/apis/credentials"))),
        MediaDbInfo("wikidata", "Wikidata", "Relie les numéros IMDb, TMDB, TVDB, AniDB, MusicBrainz… d'une même œuvre ; " +
            "cherche aussi films, séries, livres et jeux en français, en anglais et dans toutes les langues, et donne tous les titres d'une œuvre",
            setOf(WorkKind.MOVIE, WorkKind.SERIES, WorkKind.ANIME, WorkKind.MUSIC, WorkKind.BOOK, WorkKind.GAME),
            home = "https://www.wikidata.org/", credit = "Données Wikidata (CC0)"),
        // OE-29 to OE-34: databases without a key, on from the start
        MediaDbInfo("itunes", "iTunes (Apple)", "Films, séries, albums, livres numériques et livres audio du magasin iTunes de ton pays",
            setOf(WorkKind.MOVIE, WorkKind.SERIES, WorkKind.MUSIC, WorkKind.BOOK), home = "https://www.apple.com/itunes/",
            credit = "Données films, séries, albums et livres : iTunes Search API (Apple)"),
        MediaDbInfo("mangadex", "MangaDex", "Mangas, avec leurs titres dans toutes les langues", setOf(WorkKind.BOOK), home = "https://mangadex.org/",
            credit = "Données mangas : MangaDex"),
        MediaDbInfo("anilistmanga", "AniList (mangas)", "Mangas et romans japonais, titres japonais, romaji et anglais", setOf(WorkKind.BOOK), home = "https://anilist.co/"),
        MediaDbInfo("shikimori", "Shikimori", "Animés, titres russes, anglais et japonais, numéros MyAnimeList", setOf(WorkKind.ANIME), home = "https://shikimori.one/",
            credit = "Données animés : Shikimori"),
        MediaDbInfo("deezer", "Deezer", "Albums et artistes", setOf(WorkKind.MUSIC), home = "https://www.deezer.com/", credit = "Données musique : Deezer"),
        MediaDbInfo("gutendex", "Projet Gutenberg", "Livres du domaine public (par Gutendex)", setOf(WorkKind.BOOK), home = "https://www.gutenberg.org/",
            credit = "Livres du domaine public : Projet Gutenberg (par Gutendex)"),
        MediaDbInfo("anidb", "AniDB (titres)", "Tous les titres d'animés, toutes langues, cherchés sur le téléphone (liste mise à jour au plus une fois par jour et demi)",
            setOf(WorkKind.ANIME), home = "https://anidb.net/", credit = "Titres d'animés : AniDB"),
        MediaDbInfo("tmdb", "TMDB", "Films et séries, affiches, titres en français", setOf(WorkKind.MOVIE, WorkKind.SERIES, WorkKind.ANIME),
            fields = listOf(MediaKeyField("key", "Clé API ou jeton de lecture")), home = "https://www.themoviedb.org/",
            credit = "This product uses the TMDB API but is not endorsed or certified by TMDB.",
            guide = guide("Crée un compte gratuit sur TMDB et connecte-toi.",
                "Ouvre Paramètres › API et demande une clé « Developer » (usage personnel, non commercial).",
                "Copie la « Clé d'API » (ou le « Jeton d'accès en lecture ») et colle-la ici.",
                links = listOf("Ouvrir la page API de TMDB" to "https://www.themoviedb.org/settings/api"))),
        MediaDbInfo("omdb", "OMDb", "Films et séries par numéro IMDb", setOf(WorkKind.MOVIE, WorkKind.SERIES),
            fields = listOf(MediaKeyField("key", "Clé API")), home = "https://www.omdbapi.com/",
            guide = guide("Sur la page « API Key » d'OMDb, choisis l'offre gratuite (1 000 requêtes par jour) et entre ton adresse e-mail.",
                "Clique sur le lien d'activation reçu par e-mail : la clé est dans ce même e-mail.",
                "Colle-la ici.",
                links = listOf("Ouvrir la page des clés OMDb" to "https://www.omdbapi.com/apikey.aspx"))),
        MediaDbInfo("trakt", "Trakt", "Films et séries, tous leurs numéros", setOf(WorkKind.MOVIE, WorkKind.SERIES),
            fields = listOf(MediaKeyField("clientId", "Client ID")), home = "https://trakt.tv/",
            guide = guide("Connecte-toi sur Trakt, puis ouvre « Your API Apps » et crée une application (nom au choix ; adresse de redirection : urn:ietf:wg:oauth:2.0:oob).",
                "Copie le « Client ID » de l'application et colle-le ici.",
                links = listOf("Ouvrir les applications Trakt" to "https://trakt.tv/oauth/applications"))),
        MediaDbInfo("mal", "MyAnimeList", "Animés (API officielle)", setOf(WorkKind.ANIME),
            fields = listOf(MediaKeyField("clientId", "Client ID")), home = "https://myanimelist.net/",
            guide = guide("Connecte-toi sur MyAnimeList, ouvre la page « API » de ton compte et crée un identifiant (type d'appli « other », usage non commercial).",
                "Copie le « Client ID » et colle-le ici.",
                links = listOf("Ouvrir la page API de MyAnimeList" to "https://myanimelist.net/apiconfig"))),
        MediaDbInfo("discogs", "Discogs", "Albums, éditions, vinyles", setOf(WorkKind.MUSIC),
            fields = listOf(MediaKeyField("token", "Jeton personnel")), home = "https://www.discogs.com/",
            guide = guide("Connecte-toi sur Discogs, ouvre Paramètres › Développeurs.",
                "Clique sur « Générer un nouveau jeton », copie-le et colle-le ici.",
                links = listOf("Ouvrir la page Développeurs de Discogs" to "https://www.discogs.com/settings/developers")), credit = "Données musique : Discogs"),
        MediaDbInfo("lastfm", "Last.fm", "Albums et artistes", setOf(WorkKind.MUSIC),
            fields = listOf(MediaKeyField("key", "Clé API")), home = "https://www.last.fm/",
            guide = guide("Connecte-toi sur Last.fm, puis ouvre la page de l'API et crée un compte API (nom de l'appli au choix).",
                "Copie la « API key » (pas le « Shared secret ») et colle-la ici.",
                links = listOf("Ouvrir la page API de Last.fm" to "https://www.last.fm/api")), credit = "Données musique : Last.fm"),
        MediaDbInfo("igdb", "IGDB", "Jeux vidéo", setOf(WorkKind.GAME),
            fields = listOf(MediaKeyField("clientId", "Client ID Twitch"), MediaKeyField("secret", "Client secret Twitch")), home = "https://www.igdb.com/",
            guide = guide("IGDB passe par Twitch : connecte-toi sur la console des développeurs Twitch (la validation en deux étapes doit être active sur ton compte Twitch).",
                "Enregistre une application (catégorie « Application Integration », adresse : http://localhost), puis ouvre-la.",
                "Copie le « Client ID », puis clique sur « Nouveau secret » et copie-le : colle les deux ici.",
                links = listOf("Ouvrir la console Twitch" to "https://dev.twitch.tv/console/apps"))),
        MediaDbInfo("rawg", "RAWG", "Jeux vidéo", setOf(WorkKind.GAME),
            fields = listOf(MediaKeyField("key", "Clé API")), home = "https://rawg.io/", credit = "Données jeux : RAWG (rawg.io)",
            guide = guide("Connecte-toi sur RAWG : la page des développeurs affiche ta clé API gratuite (usage non commercial).",
                "Copie-la et colle-la ici.",
                links = listOf("Obtenir une clé RAWG" to "https://rawg.io/login/?forward=developer"))),
        MediaDbInfo("comicvine", "Comic Vine", "BD et comics", setOf(WorkKind.BOOK),
            fields = listOf(MediaKeyField("key", "Clé API")), home = "https://comicvine.gamespot.com/",
            guide = guide("Connecte-toi sur Comic Vine, puis ouvre la page de l'API : ta clé y est affichée.",
                "Copie-la et colle-la ici.",
                links = listOf("Ouvrir la page API de Comic Vine" to "https://comicvine.gamespot.com/api/")), credit = "Données BD : Comic Vine"),
        MediaDbInfo("tvdb", "TheTVDB", "Séries et films (offre payante, ou clé fournie aux logiciels libres)", setOf(WorkKind.SERIES, WorkKind.MOVIE, WorkKind.ANIME),
            fields = listOf(MediaKeyField("key", "Clé API"), MediaKeyField("pin", "PIN d'abonné", optional = true)), home = "https://thetvdb.com/",
            credit = "Metadata provided by TheTVDB. Please consider adding missing information or subscribing.",
            guide = guide("TheTVDB n'a plus de clé gratuite pour tous : sa page « API Information » explique les offres (abonnement, ou accord pour les logiciels libres).",
                "Avec une clé d'abonné, le PIN est sur ta page d'abonnement.",
                "Sans clé, TVmaze et Wikidata donnent déjà les numéros TVDB.",
                links = listOf("Ouvrir la page API de TheTVDB" to "https://thetvdb.com/api-information"))),
        // OE-35: Simkl, with the user's free client id
        MediaDbInfo("simkl", "Simkl", "Films, séries et animés, tous leurs titres, numéros TMDB, IMDb et MyAnimeList", setOf(WorkKind.MOVIE, WorkKind.SERIES, WorkKind.ANIME),
            fields = listOf(MediaKeyField("clientId", "Client ID")), home = "https://simkl.com/",
            credit = "Données films, séries et animés : Simkl (simkl.com), avec un lien vers chaque fiche",
            guide = guide("Crée un compte Simkl gratuit et connecte-toi.",
                "Ouvre la page Développeurs de Simkl et crée une application (nom au choix ; si une adresse de redirection est demandée : urn:ietf:wg:oauth:2.0:oob). L'usage personnel et non commercial est gratuit.",
                "Copie le « Client ID » de l'application et colle-le ici. Il reste chiffré sur ton téléphone.",
                links = listOf("Ouvrir la page Développeurs de Simkl" to "https://simkl.com/settings/developer/"))),
        // OE-36, OE-25: options downloaded on Wi-Fi only, turned on in « Bases »
        MediaDbInfo("animeoffline", "Base hors ligne des animés", "Environ 41 000 animés et tous leurs synonymes (MyAnimeList, AniList, AniDB, Kitsu, Anime-Planet…), cherchés sur le téléphone. " +
            "Option : téléchargée en Wi-Fi seulement, une fois par semaine au plus",
            setOf(WorkKind.ANIME), defaultOn = false, home = "https://github.com/manami-project/anime-offline-database",
            credit = "Données animés : anime-offline-database (manami-project), sous licence ODbL 1.0 (https://opendatacommons.org/licenses/odbl/1-0/)"),
        MediaDbInfo("imdbakas", "IMDb (titres dans toutes les langues)", "Tous les titres des films et séries d'IMDb, dans chaque pays et chaque langue. " +
            "Option : demande les fichiers IMDb ; plusieurs centaines de Mo en Wi-Fi seulement, une fois par mois au plus",
            setOf(WorkKind.MOVIE, WorkKind.SERIES), defaultOn = false, home = "https://www.imdb.com/"),
        MediaDbInfo("imdbfiles", "IMDb (fichiers)", "Tous les films et séries d'IMDb, cherchés sur le téléphone. Option : environ 200 Mo téléchargés en Wi-Fi seulement, une fois par semaine au plus",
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
                    withTimeoutOrNull(TIMEOUT_MS) { db.search(q) } ?: throw java.io.IOException("pas de réponse en ${TIMEOUT_MS / 1000} s")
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
