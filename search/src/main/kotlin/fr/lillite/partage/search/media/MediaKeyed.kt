package fr.lillite.partage.search.media

import fr.lillite.partage.core.LangTitle
import fr.lillite.partage.core.MediaDb
import fr.lillite.partage.core.TitleSource
import fr.lillite.partage.core.Work
import fr.lillite.partage.core.WorkIds
import fr.lillite.partage.core.WorkKind
import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.search.Http
import fr.lillite.partage.search.SitePolicy
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import java.io.IOException

private fun strs(e: kotlinx.serialization.json.JsonElement?): List<String> =
    e.arr().mapNotNull { (it as? JsonPrimitive)?.content?.takeIf { s -> s.isNotBlank() && s != "null" } }

/** OMDb: films and series by IMDb number. The user's free key (1 000 requests a day). */
class OmdbDb(private val key: String, private val client: OkHttpClient = Http.client, private val base: String = "https://www.omdbapi.com/") : MediaDb {
    override val name = "OMDb"
    override val kinds = setOf(WorkKind.MOVIE, WorkKind.SERIES)

    override suspend fun search(text: String): List<Work> {
        val url = base.toHttpUrl().newBuilder().addQueryParameter("apikey", key).addQueryParameter("s", text).build().toString()
        SitePolicy.pace("www.omdbapi.com", name, careful = false, delayMs = 1_000)
        return parseSearch(Http.get(client, url, APP_UA))
    }

    fun parseSearch(json: String): List<Work> {
        val root = parse(json).obj()
        if (root.s("Response") == "False") {
            val err = root.s("Error").orEmpty()
            if (err.contains("key", true) || err.contains("limit", true)) throw IOException("OMDb : $err")
            return emptyList()
        }
        return root?.get("Search").arr().mapNotNull { e ->
            val d = e.obj() ?: return@mapNotNull null
            val title = d.s("Title") ?: return@mapNotNull null
            val type = d.s("Type")
            if (type != "movie" && type != "series") return@mapNotNull null
            Work(
                title = title,
                kind = if (type == "movie") WorkKind.MOVIE else WorkKind.SERIES,
                year = year(d.s("Year")),
                poster = d.s("Poster")?.takeIf { it.startsWith("http") }?.replace("http://", "https://"),
                ids = WorkIds(imdb = d.s("imdbID")),
                sources = setOf(name),
                page = d.s("imdbID")?.let { "https://www.imdb.com/title/$it/" },
            )
        }
    }
}

/** Trakt: films and series with every number (Trakt, IMDb, TMDB, TVDB). The user's free application id. */
class TraktDb(private val clientId: String, private val client: OkHttpClient = Http.client, private val base: String = "https://api.trakt.tv") : MediaDb, TitleSource {
    override val name = "Trakt"
    override val kinds = setOf(WorkKind.MOVIE, WorkKind.SERIES)

    override suspend fun search(text: String): List<Work> {
        val url = "$base/search/movie,show".toHttpUrl().newBuilder().addQueryParameter("query", text)
            .addQueryParameter("extended", "full").addQueryParameter("limit", "15").build().toString()
        SitePolicy.pace("api.trakt.tv", name, careful = false, delayMs = 1_000)
        return parseSearch(Http.fetch(client, url, headers = mapOf("Content-Type" to "application/json",
            "trakt-api-version" to "2", "trakt-api-key" to clientId), userAgent = APP_UA).first)
    }

    /** A film's or show's titles by country (OE-22), by its Trakt or IMDb number (Trakt takes both in the address). */
    override suspend fun titles(work: Work): List<LangTitle> {
        if (work.kind != WorkKind.MOVIE && work.kind != WorkKind.SERIES) return emptyList()
        val id = work.ids.trakt?.toString() ?: work.ids.imdb ?: return emptyList()
        val type = if (work.kind == WorkKind.MOVIE) "movies" else "shows"
        SitePolicy.pace("api.trakt.tv", name, careful = false, delayMs = 1_000)
        return parseAliases(Http.fetch(client, "$base/$type/$id/aliases", headers = mapOf("Content-Type" to "application/json",
            "trakt-api-version" to "2", "trakt-api-key" to clientId), userAgent = APP_UA).first)
    }

    fun parseAliases(json: String): List<LangTitle> = parse(json).arr().mapNotNull { e ->
        val a = e.obj() ?: return@mapNotNull null
        a.s("title")?.let { a.s("country").let { c -> LangTitle(it, c, name, region = c != null) } }
    }

    fun parseSearch(json: String): List<Work> = parse(json).arr().mapNotNull { e ->
        val r = e.obj() ?: return@mapNotNull null
        val type = r.s("type")
        val m = r.o(type ?: return@mapNotNull null) ?: return@mapNotNull null
        val title = m.s("title") ?: return@mapNotNull null
        val ids = m.o("ids")
        Work(
            title = title,
            kind = if (type == "movie") WorkKind.MOVIE else WorkKind.SERIES,
            year = m.i("year"),
            overview = m.s("overview"),
            ids = WorkIds(imdb = ids.s("imdb"), tmdb = ids.i("tmdb"), tvdb = ids.i("tvdb"), trakt = ids.i("trakt")),
            sources = setOf(name),
            page = ids.s("slug")?.let { "https://trakt.tv/${if (type == "movie") "movies" else "shows"}/$it" },
        )
    }
}

/** MyAnimeList, official API: anime with all their titles. The user's free client id. */
class MalDb(private val clientId: String, private val client: OkHttpClient = Http.client, private val base: String = "https://api.myanimelist.net/v2") : MediaDb {
    override val name = "MyAnimeList"
    override val kinds = setOf(WorkKind.ANIME)

    override suspend fun search(text: String): List<Work> {
        // MAL takes 3 to 64 characters
        val q = text.trim().take(64).takeIf { it.length >= 3 } ?: return emptyList()
        val url = "$base/anime".toHttpUrl().newBuilder().addQueryParameter("q", q).addQueryParameter("limit", "15")
            .addQueryParameter("fields", "alternative_titles,start_date,num_episodes,synopsis").build().toString()
        SitePolicy.pace("api.myanimelist.net", name, careful = false, delayMs = 1_000)
        return parseSearch(Http.fetch(client, url, headers = mapOf("X-MAL-CLIENT-ID" to clientId), userAgent = APP_UA).first)
    }

    fun parseSearch(json: String): List<Work> = parse(json).obj()?.get("data").arr().mapNotNull { e ->
        val n = e.obj().o("node") ?: return@mapNotNull null
        val alt = n.o("alternative_titles")
        val title = alt.s("en") ?: n.s("title") ?: return@mapNotNull null
        Work(
            title = title,
            kind = WorkKind.ANIME,
            year = year(n.s("start_date")),
            originalTitle = alt.s("ja"),
            altTitles = listOfNotNull(n.s("title"), alt.s("en")) + strs(alt?.get("synonyms")),
            overview = n.s("synopsis"),
            poster = n.o("main_picture").s("medium"),
            ids = WorkIds(mal = n.i("id")),
            episodes = n.i("num_episodes") ?: 0,
            sources = setOf(name),
            page = n.i("id")?.let { "https://myanimelist.net/anime/$it" },
        )
    }
}

/** Discogs: albums (« masters »), every edition. The user's personal token; 60 requests a minute. */
class DiscogsDb(private val token: String, private val client: OkHttpClient = Http.client, private val base: String = "https://api.discogs.com") : MediaDb {
    override val name = "Discogs"
    override val kinds = setOf(WorkKind.MUSIC)

    override suspend fun search(text: String): List<Work> {
        val url = "$base/database/search".toHttpUrl().newBuilder().addQueryParameter("q", text)
            .addQueryParameter("type", "master").addQueryParameter("per_page", "15").build().toString()
        SitePolicy.pace("api.discogs.com", name, careful = false, delayMs = 1_100)
        return parseSearch(Http.fetch(client, url, headers = mapOf("Authorization" to "Discogs token=$token"), userAgent = APP_UA).first)
    }

    fun parseSearch(json: String): List<Work> = parse(json).obj()?.get("results").arr().mapNotNull { e ->
        val r = e.obj() ?: return@mapNotNull null
        val full = r.s("title") ?: return@mapNotNull null
        val artist = full.substringBefore(" - ", "").ifBlank { null }
        val album = full.substringAfter(" - ")
        Work(
            title = full,
            kind = WorkKind.MUSIC,
            year = r.i("year"),
            altTitles = listOf(album),
            poster = r.s("thumb") ?: r.s("cover_image"),
            creator = artist,
            sources = setOf(name),
            page = r.s("uri")?.let { if (it.startsWith("http")) it else "https://www.discogs.com$it" },
        )
    }
}

/** Last.fm: albums and artists. The user's free key. */
class LastFmDb(private val key: String, private val client: OkHttpClient = Http.client, private val base: String = "https://ws.audioscrobbler.com/2.0/") : MediaDb {
    override val name = "Last.fm"
    override val kinds = setOf(WorkKind.MUSIC)

    override suspend fun search(text: String): List<Work> {
        val url = base.toHttpUrl().newBuilder().addQueryParameter("method", "album.search").addQueryParameter("album", text)
            .addQueryParameter("api_key", key).addQueryParameter("format", "json").addQueryParameter("limit", "15").build().toString()
        SitePolicy.pace("ws.audioscrobbler.com", name, careful = false, delayMs = 1_000)
        return parseSearch(Http.get(client, url, APP_UA))
    }

    fun parseSearch(json: String): List<Work> {
        val root = parse(json).obj()
        root.s("message")?.let { if (root.i("error") != null) throw IOException("Last.fm : $it") }
        return root.o("results").o("albummatches")?.get("album").arr().mapNotNull { e ->
            val a = e.obj() ?: return@mapNotNull null
            val album = a.s("name") ?: return@mapNotNull null
            val artist = a.s("artist")
            Work(
                title = if (artist != null) "$artist - $album" else album,
                kind = WorkKind.MUSIC,
                altTitles = listOf(album),
                poster = a["image"].arr().mapNotNull { it.obj() }.firstOrNull { it.s("size") == "large" }.s("#text"),
                creator = artist,
                ids = WorkIds(musicbrainz = a.s("mbid")),
                sources = setOf(name),
                page = a.s("url"),
            )
        }
    }
}

/**
 * IGDB: video games. Needs the user's Twitch application (id and secret): the app asks Twitch for
 * a token, keeps it until it expires, and stays under IGDB's 4 requests a second.
 */
class IgdbDb(private val clientId: String, private val secret: String, private val client: OkHttpClient = Http.client,
             private val base: String = "https://api.igdb.com/v4", private val auth: String = "https://id.twitch.tv/oauth2/token") : MediaDb {
    override val name = "IGDB"
    override val kinds = setOf(WorkKind.GAME)
    @Volatile private var token: Pair<String, Long>? = null

    private suspend fun token(): String {
        token?.let { (t, until) -> if (System.currentTimeMillis() < until) return t }
        val url = auth.toHttpUrl().newBuilder().addQueryParameter("client_id", clientId).addQueryParameter("client_secret", secret)
            .addQueryParameter("grant_type", "client_credentials").build().toString()
        SitePolicy.pace("id.twitch.tv", name, careful = false, delayMs = 2_000)
        val o = parse(Http.postText(client, url, "", "application/x-www-form-urlencoded", mapOf("User-Agent" to APP_UA))).obj()
        val t = o.s("access_token") ?: throw IOException(Texts.get("search.igdb.refused"))
        val life = (o.s("expires_in")?.toLongOrNull() ?: 3600L) * 1000L
        token = t to System.currentTimeMillis() + life - 60_000L
        return t
    }

    override suspend fun search(text: String): List<Work> {
        val q = text.replace("\"", " ")
        val body = "search \"$q\"; fields name,first_release_date,summary,cover.image_id,alternative_names.name,url,involved_companies.company.name; limit 15;"
        val t = token()
        SitePolicy.pace("api.igdb.com", name, careful = false, delayMs = 300)
        return parseSearch(Http.postText(client, "$base/games", body, "text/plain",
            mapOf("Client-ID" to clientId, "Authorization" to "Bearer $t", "Accept" to "application/json", "User-Agent" to APP_UA)))
    }

    fun parseSearch(json: String): List<Work> = parse(json).arr().mapNotNull { e ->
        val g = e.obj() ?: return@mapNotNull null
        val title = g.s("name") ?: return@mapNotNull null
        Work(
            title = title,
            kind = WorkKind.GAME,
            year = g.s("first_release_date")?.toLongOrNull()?.let { java.time.Instant.ofEpochSecond(it).atZone(java.time.ZoneOffset.UTC).year },
            altTitles = g["alternative_names"].arr().mapNotNull { it.obj().s("name") },
            overview = g.s("summary"),
            poster = g.o("cover").s("image_id")?.let { "https://images.igdb.com/igdb/image/upload/t_cover_small/$it.jpg" },
            creator = g["involved_companies"].arr().firstNotNullOfOrNull { it.obj().o("company").s("name") },
            sources = setOf(name),
            page = g.s("url"),
        )
    }
}

/** RAWG: video games. The user's free key (non-commercial, 20 000 requests a month; link back to RAWG). */
class RawgDb(private val key: String, private val client: OkHttpClient = Http.client, private val base: String = "https://api.rawg.io/api") : MediaDb {
    override val name = "RAWG"
    override val kinds = setOf(WorkKind.GAME)

    override suspend fun search(text: String): List<Work> {
        val url = "$base/games".toHttpUrl().newBuilder().addQueryParameter("key", key).addQueryParameter("search", text)
            .addQueryParameter("page_size", "15").build().toString()
        SitePolicy.pace("api.rawg.io", name, careful = false, delayMs = 1_000)
        return parseSearch(Http.get(client, url, APP_UA))
    }

    fun parseSearch(json: String): List<Work> = parse(json).obj()?.get("results").arr().mapNotNull { e ->
        val g = e.obj() ?: return@mapNotNull null
        val title = g.s("name") ?: return@mapNotNull null
        Work(
            title = title,
            kind = WorkKind.GAME,
            year = year(g.s("released")),
            poster = g.s("background_image"),
            sources = setOf(name),
            page = g.s("slug")?.let { "https://rawg.io/games/$it" },
        )
    }
}

/** Comic Vine: comics and their series. The user's free key; 200 requests an hour, so one every 2 s at most. */
class ComicVineDb(private val key: String, private val client: OkHttpClient = Http.client, private val base: String = "https://comicvine.gamespot.com/api") : MediaDb {
    override val name = "Comic Vine"
    override val kinds = setOf(WorkKind.BOOK)

    override suspend fun search(text: String): List<Work> {
        val url = "$base/search/".toHttpUrl().newBuilder().addQueryParameter("api_key", key).addQueryParameter("format", "json")
            .addQueryParameter("resources", "volume").addQueryParameter("query", text).addQueryParameter("limit", "15").build().toString()
        SitePolicy.pace("comicvine.gamespot.com", name, careful = true, delayMs = 2_000)
        return parseSearch(Http.get(client, url, APP_UA))
    }

    fun parseSearch(json: String): List<Work> {
        val root = parse(json).obj()
        if (root.i("status_code").let { it != null && it != 1 }) throw IOException("Comic Vine : ${root.s("error") ?: "erreur"}")
        return root?.get("results").arr().mapNotNull { e ->
            val v = e.obj() ?: return@mapNotNull null
            val title = v.s("name") ?: return@mapNotNull null
            Work(
                title = title,
                kind = WorkKind.BOOK,
                year = v.i("start_year"),
                overview = plain(v.s("deck") ?: v.s("description")),
                poster = v.o("image").s("small_url"),
                creator = v.o("publisher").s("name"),
                sources = setOf(name),
                page = v.s("site_detail_url"),
            )
        }
    }
}

/**
 * TheTVDB v4: series and films. Only with the user's key (and the PIN of a subscriber's key): the
 * app logs in once and keeps the token about a month, as TheTVDB asks.
 */
class TvdbDb(private val key: String, private val pin: String? = null, private val client: OkHttpClient = Http.client,
             private val base: String = "https://api4.thetvdb.com/v4") : MediaDb, TitleSource {
    override val name = "TheTVDB"
    override val kinds = setOf(WorkKind.SERIES, WorkKind.MOVIE, WorkKind.ANIME)
    @Volatile private var token: Pair<String, Long>? = null

    private suspend fun token(): String {
        token?.let { (t, until) -> if (System.currentTimeMillis() < until) return t }
        val body = buildJsonObject { put("apikey", key); pin?.takeIf { it.isNotBlank() }?.let { put("pin", it) } }.toString()
        SitePolicy.pace("api4.thetvdb.com", name, careful = false, delayMs = 2_000)
        val t = parse(Http.postJsonWith(client, "$base/login", body, mapOf("User-Agent" to APP_UA))).obj().o("data").s("token")
            ?: throw IOException(Texts.get("search.tvdb.refused"))
        token = t to System.currentTimeMillis() + 25L * 24 * 3600 * 1000
        return t
    }

    override suspend fun search(text: String): List<Work> {
        val t = token()
        val url = "$base/search".toHttpUrl().newBuilder().addQueryParameter("query", text).addQueryParameter("limit", "15").build().toString()
        SitePolicy.pace("api4.thetvdb.com", name, careful = false, delayMs = 1_000)
        return parseSearch(Http.fetch(client, url, headers = mapOf("Authorization" to "Bearer $t", "Accept" to "application/json"), userAgent = APP_UA).first)
    }

    /** A series' name and aliases in every language (OE-23), by its TVDB number. */
    override suspend fun titles(work: Work): List<LangTitle> {
        val id = work.ids.tvdb ?: return emptyList()
        if (work.kind != WorkKind.SERIES && work.kind != WorkKind.ANIME) return emptyList()
        val t = token()
        SitePolicy.pace("api4.thetvdb.com", name, careful = false, delayMs = 1_000)
        return parseExtended(Http.fetch(client, "$base/series/$id/extended?short=true", headers = mapOf("Authorization" to "Bearer $t", "Accept" to "application/json"), userAgent = APP_UA).first)
    }

    /** TheTVDB's « aliases »: a name and its three-letter language (« fra », « jpn »…). */
    fun parseExtended(json: String): List<LangTitle> {
        val d = parse(json).obj().o("data") ?: return emptyList()
        return listOfNotNull(d.s("name")?.let { LangTitle(it, d.s("originalLanguage"), name) }) + d["aliases"].arr().mapNotNull { e ->
            val a = e.obj() ?: return@mapNotNull null
            a.s("name")?.let { LangTitle(it, a.s("language")?.let(::iso2) ?: a.s("language"), name) }
        }
    }

    private fun iso2(l: String) = mapOf("fra" to "fr", "eng" to "en", "jpn" to "ja", "deu" to "de", "spa" to "es", "ita" to "it", "por" to "pt",
        "rus" to "ru", "zho" to "zh", "kor" to "ko", "nld" to "nl", "pol" to "pl", "swe" to "sv", "tur" to "tr", "ara" to "ar",
    )[l]

    fun parseSearch(json: String): List<Work> = parse(json).obj()?.get("data").arr().mapNotNull { e ->
        val d = e.obj() ?: return@mapNotNull null
        val type = d.s("type")
        if (type != "series" && type != "movie") return@mapNotNull null
        val translations = d.o("translations")
        val title = translations.s("fra") ?: d.s("name") ?: return@mapNotNull null
        val remote = d["remote_ids"].arr().mapNotNull { it.obj() }
        fun remote(src: String) = remote.firstOrNull { it.s("sourceName").orEmpty().contains(src, true) }.s("id")
        val tvdbId = d.s("tvdb_id")?.toIntOrNull()
        Work(
            title = title,
            kind = if (type == "movie") WorkKind.MOVIE else WorkKind.SERIES,
            year = d.i("year") ?: year(d.s("first_air_time")),
            originalTitle = d.s("name")?.takeIf { it != title },
            altTitles = listOfNotNull(translations.s("eng")) + strs(d["aliases"]),
            overview = d.o("overviews").s("fra") ?: d.s("overview"),
            poster = d.s("thumbnail") ?: d.s("image_url"),
            ids = WorkIds(tvdb = tvdbId.takeIf { type == "series" }, imdb = remote("imdb"), tmdb = remote("themoviedb")?.toIntOrNull()),
            sources = setOf(name),
            page = d.s("slug")?.let { "https://thetvdb.com/${if (type == "movie") "movies" else "series"}/$it" },
            // OE-64: three letters (« jpn »), made a language key by TitleLanguages
            originalLanguage = d.s("primary_language"),
        )
    }
}
