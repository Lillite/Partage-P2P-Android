package fr.lillite.partage.search.media

import fr.lillite.partage.core.LangTitle
import fr.lillite.partage.core.MediaDb
import fr.lillite.partage.core.TitleSource
import fr.lillite.partage.core.Work
import fr.lillite.partage.core.WorkIds
import fr.lillite.partage.core.WorkKind
import fr.lillite.partage.search.Http
import fr.lillite.partage.search.SitePolicy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

// ---- small JSON helpers: these APIs leave out what they do not know ----
internal fun JsonElement?.obj(): JsonObject? = this as? JsonObject
internal fun JsonElement?.arr(): List<JsonElement> = (this as? JsonArray).orEmpty()
internal fun JsonObject?.s(k: String): String? = (this?.get(k) as? JsonPrimitive)?.takeIf { it.isString || it.content != "null" }?.content?.takeIf { it.isNotBlank() && it != "null" }
internal fun JsonObject?.i(k: String): Int? = s(k)?.toIntOrNull()
internal fun JsonObject?.o(k: String): JsonObject? = this?.get(k).obj()
internal fun year(date: String?): Int? = date?.take(4)?.toIntOrNull()?.takeIf { it in 1800..2200 }
internal fun plain(html: String?): String? = html?.let { org.jsoup.Jsoup.parse(it).text() }?.takeIf { it.isNotBlank() }
internal fun parse(text: String): JsonElement = Json.parseToJsonElement(text)

/** The app's honest name, as MusicBrainz asks (name, version, where to reach the project). */
internal const val APP_UA = "PartageP2P/1.0 ( https://github.com/Lillite/Partage-P2P-Android )"

/** TVmaze: series, seasons, IMDb and TVDB identifiers. No key. */
class TvMazeDb(private val client: OkHttpClient = Http.client, private val base: String = "https://api.tvmaze.com") : MediaDb, TitleSource {
    override val name = "TVmaze"
    override val kinds = setOf(WorkKind.SERIES, WorkKind.ANIME)

    override suspend fun search(text: String): List<Work> {
        val url = "$base/search/shows".toHttpUrl().newBuilder().addQueryParameter("q", text).build().toString()
        // TVmaze allows 20 calls per 10 s; we stay far below
        SitePolicy.pace("api.tvmaze.com", name, careful = false, delayMs = 500)
        return parseSearch(Http.get(client, url, APP_UA))
    }

    fun parseSearch(json: String): List<Work> = parse(json).arr().mapNotNull { e ->
        val show = e.obj().o("show") ?: return@mapNotNull null
        val title = show.s("name") ?: return@mapNotNull null
        val ext = show.o("externals")
        val anime = show.s("type") == "Animation" && show.s("language") == "Japanese"
        Work(
            title = title,
            kind = if (anime) WorkKind.ANIME else WorkKind.SERIES,
            year = year(show.s("premiered")),
            overview = plain(show.s("summary")),
            poster = show.o("image").s("medium")?.replace("http://", "https://"),
            ids = WorkIds(imdb = ext.s("imdb"), tvdb = ext.i("thetvdb"), tvmaze = show.i("id")),
            sources = setOf(name),
            page = show.s("url"),
            rating = show.o("rating")?.get("average")?.let { (it as? JsonPrimitive)?.content?.toDoubleOrNull() },
            runtime = show.i("runtime") ?: show.i("averageRuntime"),
        )
    }

    /**
     * The show's titles in other countries (OE-17), by its TVmaze number, or found by its IMDb or
     * TVDB number (TVmaze answers a lookup with the show itself).
     */
    override suspend fun titles(work: Work): List<LangTitle> {
        if (work.kind != WorkKind.SERIES && work.kind != WorkKind.ANIME) return emptyList()
        val id = work.ids.tvmaze ?: lookUp(work.ids) ?: return emptyList()
        SitePolicy.pace("api.tvmaze.com", name, careful = false, delayMs = 500)
        return parseAkas(Http.get(client, "$base/shows/$id/akas", APP_UA))
    }

    private suspend fun lookUp(ids: WorkIds): Int? {
        val (k, v) = ids.imdb?.let { "imdb" to it } ?: ids.tvdb?.let { "thetvdb" to it.toString() } ?: return null
        SitePolicy.pace("api.tvmaze.com", name, careful = false, delayMs = 500)
        val url = "$base/lookup/shows".toHttpUrl().newBuilder().addQueryParameter(k, v).build().toString()
        // no show: TVmaze answers 404, which is « not known » here, not a failure
        return notFoundAsNull { parse(Http.get(client, url, APP_UA)).obj().i("id") }
    }

    /** TVmaze's AKAs: a name and the country it is used in (none for the show's own country). */
    fun parseAkas(json: String): List<LangTitle> = parse(json).arr().mapNotNull { e ->
        val o = e.obj() ?: return@mapNotNull null
        val n = o.s("name") ?: return@mapNotNull null
        o.o("country").s("code")?.lowercase().let { c -> LangTitle(n, c, name, region = c != null) }
    }

    /** Every episode of a show with its broadcast time (series follow-up, CF-44). No key. */
    suspend fun episodes(showId: Int): List<fr.lillite.partage.core.search.Series.Episode> {
        SitePolicy.pace("api.tvmaze.com", name, careful = false, delayMs = 500)
        return parseEpisodes(Http.get(client, "$base/shows/$showId/episodes", APP_UA))
    }

    fun parseEpisodes(json: String): List<fr.lillite.partage.core.search.Series.Episode> = parse(json).arr().mapNotNull { e ->
        val o = e.obj() ?: return@mapNotNull null
        fr.lillite.partage.core.search.Series.Episode(
            season = o.i("season") ?: return@mapNotNull null,
            number = o.i("number") ?: return@mapNotNull null,
            name = o.s("name").orEmpty(),
            // An air date can be far ahead or long ago: read as is, not with the publication-date bounds.
            airedAt = o.s("airstamp")?.let { a -> runCatching { java.time.OffsetDateTime.parse(a).toInstant().toEpochMilli() }.getOrNull() },
        )
    }
}

/** AniList: anime with their Japanese, romaji and English titles, and their MyAnimeList number. No key. */
class AniListDb(private val client: OkHttpClient = Http.client, private val endpoint: String = "https://graphql.anilist.co") : MediaDb {
    override val name = "AniList"
    override val kinds = setOf(WorkKind.ANIME)

    override suspend fun search(text: String): List<Work> {
        val body = buildJsonObject {
            put("query", QUERY)
            put("variables", buildJsonObject { put("q", text) })
        }.toString()
        // AniList allows about 90 requests a minute (fewer when busy): one a second at most
        SitePolicy.pace("graphql.anilist.co", name, careful = false, delayMs = 1_000)
        return parseSearch(Http.postJsonWith(client, endpoint, body, mapOf("User-Agent" to APP_UA, "Accept" to "application/json")))
    }

    fun parseSearch(json: String): List<Work> = parse(json).obj().o("data").o("Page")?.get("media").arr().mapNotNull { e ->
        val m = e.obj() ?: return@mapNotNull null
        val t = m.o("title")
        val title = t.s("english") ?: t.s("romaji") ?: return@mapNotNull null
        Work(
            title = title,
            kind = WorkKind.ANIME,
            year = m.o("startDate").i("year"),
            originalTitle = t.s("native"),
            altTitles = listOfNotNull(t.s("romaji"), t.s("english")) + m["synonyms"].arr().mapNotNull { (it as? JsonPrimitive)?.content },
            overview = plain(m.s("description")),
            poster = m.o("coverImage").s("medium"),
            ids = WorkIds(anilist = m.i("id"), mal = m.i("idMal")),
            episodes = m.i("episodes") ?: 0,
            sources = setOf(name),
            page = m.s("siteUrl"),
            // AniList scores out of 100
            rating = m.i("averageScore")?.let { it / 10.0 },
            runtime = m.i("duration"),
            // OE-64: AniList gives the country of origin (JP, KR, CN, TW)
            originalLanguage = m.s("countryOfOrigin")?.let { fr.lillite.partage.core.TitleLanguages.key(it, region = true) }?.takeIf { it.isNotEmpty() },
        )
    }

    private companion object {
        const val QUERY = "query(\$q:String){Page(perPage:15){media(search:\$q,type:ANIME){id idMal siteUrl title{romaji english native} " +
            "synonyms countryOfOrigin startDate{year} episodes duration averageScore description(asHtml:false) coverImage{medium}}}}"
    }
}

/** MusicBrainz: albums and their artists. No key; one request a second, and the app says who it is. */
class MusicBrainzDb(private val client: OkHttpClient = Http.client, private val base: String = "https://musicbrainz.org") : MediaDb {
    override val name = "MusicBrainz"
    override val kinds = setOf(WorkKind.MUSIC)

    override suspend fun search(text: String): List<Work> {
        val url = "$base/ws/2/release-group/".toHttpUrl().newBuilder()
            .addQueryParameter("query", text).addQueryParameter("fmt", "json").addQueryParameter("limit", "15").build().toString()
        SitePolicy.pace("musicbrainz.org", name, careful = false, delayMs = 1_100)
        return parseSearch(Http.get(client, url, APP_UA))
    }

    fun parseSearch(json: String): List<Work> = parse(json).obj()?.get("release-groups").arr().mapNotNull { e ->
        val g = e.obj() ?: return@mapNotNull null
        val title = g.s("title") ?: return@mapNotNull null
        val artist = g["artist-credit"].arr().mapNotNull { it.obj().s("name") }.joinToString(", ").ifBlank { null }
        val id = g.s("id")
        Work(
            title = if (artist != null) "$artist - $title" else title,
            kind = WorkKind.MUSIC,
            year = year(g.s("first-release-date")),
            altTitles = listOf(title),
            creator = artist,
            ids = WorkIds(musicbrainz = id),
            sources = setOf(name),
            page = id?.let { "https://musicbrainz.org/release-group/$it" },
        )
    }
}

/** Open Library: books and their authors. No key. */
class OpenLibraryDb(private val client: OkHttpClient = Http.client, private val base: String = "https://openlibrary.org") : MediaDb {
    override val name = "Open Library"
    override val kinds = setOf(WorkKind.BOOK)

    override suspend fun search(text: String): List<Work> {
        val url = "$base/search.json".toHttpUrl().newBuilder()
            .addQueryParameter("q", text).addQueryParameter("limit", "15")
            .addQueryParameter("fields", "key,title,author_name,first_publish_year,cover_i").build().toString()
        SitePolicy.pace("openlibrary.org", name, careful = false, delayMs = 1_000)
        return parseSearch(Http.get(client, url, APP_UA))
    }

    fun parseSearch(json: String): List<Work> = parse(json).obj()?.get("docs").arr().mapNotNull { e ->
        val d = e.obj() ?: return@mapNotNull null
        val title = d.s("title") ?: return@mapNotNull null
        val author = d["author_name"].arr().mapNotNull { (it as? JsonPrimitive)?.content }.firstOrNull()
        Work(
            title = title,
            kind = WorkKind.BOOK,
            year = d.i("first_publish_year"),
            altTitles = listOfNotNull(author?.let { "$author $title" }),
            creator = author,
            poster = d.i("cover_i")?.let { "https://covers.openlibrary.org/b/id/$it-M.jpg" },
            sources = setOf(name),
            page = d.s("key")?.let { "https://openlibrary.org$it" },
        )
    }
}

/**
 * TMDB: films and series, French titles, posters; IMDb and TVDB numbers on demand. Needs the user's
 * own key (free for non-commercial use, « This product uses the TMDB API but is not endorsed or
 * certified by TMDB »). A v3 key goes in the address, a v4 read token in the header.
 */
class TmdbDb(private val key: String, private val language: String = "fr-FR", private val client: OkHttpClient = Http.client,
             private val base: String = "https://api.themoviedb.org/3") : MediaDb, TitleSource {
    override val name = "TMDB"
    override val kinds = setOf(WorkKind.MOVIE, WorkKind.SERIES, WorkKind.ANIME)
    private val bearer = key.length > 40

    private suspend fun call(path: String, vararg params: Pair<String, String>): String {
        val b = "$base$path".toHttpUrl().newBuilder()
        params.forEach { (k, v) -> b.addQueryParameter(k, v) }
        if (!bearer) b.addQueryParameter("api_key", key)
        SitePolicy.pace("api.themoviedb.org", name, careful = false, delayMs = 100)
        val headers = if (bearer) mapOf("Authorization" to "Bearer $key", "Accept" to "application/json") else mapOf("Accept" to "application/json")
        return Http.fetch(client, b.build().toString(), "GET", emptyList(), headers + ("User-Agent" to APP_UA)).first
    }

    override suspend fun search(text: String): List<Work> {
        val works = parseSearch(call("/search/multi", "query" to text, "language" to language, "include_adult" to "true"))
        // IMDb and TVDB numbers for the first few: what the sites take best
        return works.mapIndexed { i, w ->
            if (i >= 6 || w.ids.tmdb == null) return@mapIndexed w
            runCatching {
                val kind = if (w.kind == WorkKind.MOVIE) "movie" else "tv"
                val ext = parse(call("/$kind/${w.ids.tmdb}/external_ids")).obj()
                w.copy(ids = w.ids.copy(imdb = ext.s("imdb_id") ?: w.ids.imdb, tvdb = ext.i("tvdb_id") ?: w.ids.tvdb))
            }.getOrDefault(w)
        }
    }

    /** A film's or series' alternative titles and translations (OE-18), by its TMDB number or found by its IMDb number. */
    override suspend fun titles(work: Work): List<LangTitle> {
        if (work.kind !in kinds) return emptyList()
        val tv = work.kind != WorkKind.MOVIE
        val id = work.ids.tmdb ?: work.ids.imdb?.let { imdb ->
            val found = parse(call("/find/$imdb", "external_source" to "imdb_id")).obj()
            found?.get(if (tv) "tv_results" else "movie_results").arr().firstOrNull()?.obj().i("id")
        } ?: return emptyList()
        val kind = if (tv) "tv" else "movie"
        // a 404 is « none known »; any other failure is passed on, so that it is not kept as « no titles »
        val alt = notFoundAsNull { parseAlternative(call("/$kind/$id/alternative_titles")) }.orEmpty()
        val tr = notFoundAsNull { parseTranslations(call("/$kind/$id/translations")) }.orEmpty()
        return alt + tr
    }

    /** Films give « titles », series « results »: a title and the country it is used in. */
    fun parseAlternative(json: String): List<LangTitle> {
        val o = parse(json).obj()
        return (o?.get("titles") ?: o?.get("results")).arr().mapNotNull { e ->
            val t = e.obj() ?: return@mapNotNull null
            t.s("title")?.let { t.s("iso_3166_1")?.lowercase().let { c -> LangTitle(it, c, name, region = c != null) } }
        }
    }

    /** The title in each language TMDB has a translation for (« title » for a film, « name » for a series). */
    fun parseTranslations(json: String): List<LangTitle> = parse(json).obj()?.get("translations").arr().mapNotNull { e ->
        val t = e.obj() ?: return@mapNotNull null
        val d = t.o("data")
        (d.s("title") ?: d.s("name"))?.let { LangTitle(it, t.s("iso_639_1"), name) }
    }

    fun parseSearch(json: String): List<Work> = parse(json).obj()?.get("results").arr().mapNotNull { e ->
        val r = e.obj() ?: return@mapNotNull null
        val type = r.s("media_type")
        if (type != "movie" && type != "tv") return@mapNotNull null
        val movie = type == "movie"
        val title = (if (movie) r.s("title") else r.s("name")) ?: return@mapNotNull null
        val original = if (movie) r.s("original_title") else r.s("original_name")
        val anime = !movie && r.s("original_language") == "ja" && r["genre_ids"].arr().any { (it as? JsonPrimitive)?.content == "16" }
        Work(
            title = title,
            kind = if (movie) WorkKind.MOVIE else if (anime) WorkKind.ANIME else WorkKind.SERIES,
            year = year(if (movie) r.s("release_date") else r.s("first_air_date")),
            originalTitle = original?.takeIf { it != title },
            overview = r.s("overview"),
            poster = r.s("poster_path")?.let { "https://image.tmdb.org/t/p/w185$it" },
            ids = WorkIds(tmdb = r.i("id")),
            sources = setOf(name),
            page = r.i("id")?.let { "https://www.themoviedb.org/${if (movie) "movie" else "tv"}/$it" },
            // TMDB gives 0 when nobody voted yet: no rating then
            rating = r.s("vote_average")?.toDoubleOrNull()?.takeIf { it > 0 && (r.i("vote_count") ?: 1) > 0 },
            // OE-64: the language the work was made in
            originalLanguage = r.s("original_language")?.takeIf { it.isNotBlank() && it != "xx" },
        )
    }
}

/** « HTTP 404 » means the site does not know it: null. Any other failure (network, cancel) is passed on. */
internal inline fun <T> notFoundAsNull(block: () -> T): T? = try {
    block()
} catch (e: java.io.IOException) {
    if (e.message?.startsWith("HTTP 404") == true) null else throw e
}
