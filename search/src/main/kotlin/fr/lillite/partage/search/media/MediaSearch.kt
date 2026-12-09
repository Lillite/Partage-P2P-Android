package fr.lillite.partage.search.media

import fr.lillite.partage.core.MediaDb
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
        MediaDbInfo("wikidata", "Wikidata", "Relie les numéros IMDb, TMDB, TVDB, AniDB, MusicBrainz… d'une même œuvre", setOf(WorkKind.MOVIE, WorkKind.SERIES, WorkKind.ANIME, WorkKind.MUSIC),
            home = "https://www.wikidata.org/", credit = "Données Wikidata (CC0)"),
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
        return ALL.filter { it.id in on }.mapNotNull { i ->
            when (i.id) {
                "tvmaze" -> TvMazeDb(client)
                "anilist" -> AniListDb(client)
                "kitsu" -> KitsuDb(client)
                "jikan" -> JikanDb(client)
                "musicbrainz" -> MusicBrainzDb(client)
                "openlibrary" -> OpenLibraryDb(client)
                "googlebooks" -> GoogleBooksDb(k("googlebooks", "key"), client)
                "wikidata" -> null // the bridge: used by MediaSearch to complete the cards
                "anidb" -> AniDbTitles(File(dir, "anidb"), client)
                "tmdb" -> k("tmdb", "key")?.let { TmdbDb(it, language, client) }
                "omdb" -> k("omdb", "key")?.let { OmdbDb(it, client) }
                "trakt" -> k("trakt", "clientId")?.let { TraktDb(it, client) }
                "mal" -> k("mal", "clientId")?.let { MalDb(it, client) }
                "discogs" -> k("discogs", "token")?.let { DiscogsDb(it, client) }
                "lastfm" -> k("lastfm", "key")?.let { LastFmDb(it, client) }
                "igdb" -> k("igdb", "clientId")?.let { id -> k("igdb", "secret")?.let { IgdbDb(id, it, client) } }
                "rawg" -> k("rawg", "key")?.let { RawgDb(it, client) }
                "comicvine" -> k("comicvine", "key")?.let { ComicVineDb(it, client) }
                "tvdb" -> k("tvdb", "key")?.let { TvdbDb(it, k("tvdb", "pin"), client) }
                "imdbfiles" -> ImdbDataset(File(dir, "imdb"), client).takeIf { it.ready }
                else -> null
            }
        }
    }

    /** On by default: every database without a key, except the IMDb files (an option). */
    val DEFAULT_ON: Set<String> = ALL.filter { it.defaultOn && !it.needsKey }.map { it.id }.toSet() +
        ALL.filter { it.needsKey }.map { it.id }.toSet()
}

/** What a works search has so far. */
data class WorkResults(val works: List<Work>, val asked: List<String>, val answered: Set<String>, val errors: Map<String, String>) {
    val done get() = answered.size + errors.size >= asked.size
}

/**
 * Asks every chosen database at once, each at its own pace, and gives the merged cards as answers
 * come in (one card per work). Answers are kept 24 hours, so asking again costs the databases nothing.
 * Wikidata then completes the first cards with the numbers the other databases know them by.
 */
class MediaSearch(private val wikidata: WikidataDb? = null, private val now: () -> Long = System::currentTimeMillis) {
    private val cache = object : LinkedHashMap<String, Pair<Long, List<Work>>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, List<Work>>>) = size > 200
    }

    private fun cached(key: String): List<Work>? = synchronized(cache) { cache[key]?.takeIf { now() - it.first < TTL_MS }?.second }
    private fun keep(key: String, works: List<Work>) = synchronized(cache) { cache[key] = now() to works }

    fun search(text: String, dbs: List<MediaDb>, kind: WorkKind? = null): Flow<WorkResults> = channelFlow {
        val chosen = dbs.filter { kind == null || kind in it.kinds }
        val asked = chosen.map { it.name }
        val answers = LinkedHashMap<String, List<Work>>()
        val errors = LinkedHashMap<String, String>()
        val inbox = Channel<Pair<String, Result<List<Work>>>>(Channel.UNLIMITED)
        val q = normalize(text)
        coroutineScope {
            for (db in chosen) launch {
                val key = db.name + "|" + q
                val r = cached(key)?.let { Result.success(it) } ?: runCatching {
                    withTimeoutOrNull(TIMEOUT_MS) { db.search(text) } ?: throw java.io.IOException("pas de réponse en ${TIMEOUT_MS / 1000} s")
                }.onSuccess { keep(key, it) }
                inbox.send(db.name to r)
            }
            fun merged() = WorkMerger.merge(answers.values.flatten()).filter { kind == null || it.kind == kind }
            repeat(chosen.size) {
                val (name, r) = inbox.receive()
                r.onSuccess { answers[name] = it }.onFailure { errors[name] = it.message ?: it.toString() }
                send(WorkResults(merged(), asked, answers.keys.toSet(), errors.toMap()))
            }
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
            send(WorkResults(WorkMerger.merge(enriched + first.drop(ENRICH)), asked, answers.keys.toSet(), errors.toMap()))
        }
    }

    companion object {
        const val TTL_MS = 24L * 3600 * 1000
        const val TIMEOUT_MS = 30_000L
        const val ENRICH = 5
    }
}
