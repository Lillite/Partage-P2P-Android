package fr.lillite.partage.search.media

import fr.lillite.partage.core.LangTitle
import fr.lillite.partage.core.MediaDb
import fr.lillite.partage.core.TitleSource
import fr.lillite.partage.core.Work
import fr.lillite.partage.core.WorkIds
import fr.lillite.partage.core.WorkKind
import fr.lillite.partage.search.Http
import fr.lillite.partage.search.SitePolicy
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

private fun texts(e: kotlinx.serialization.json.JsonElement?): List<String> =
    e.arr().mapNotNull { (it as? JsonPrimitive)?.content?.takeIf { s -> s.isNotBlank() && s != "null" } }

/**
 * iTunes Search (Apple), OE-29: films, series, albums, e-books and audiobooks, no key. Apple allows
 * about 20 calls a minute: every iTunes database of the app shares one pace of 3.5 s. One object per
 * kind of media, so that each answers as soon as its own request is back and a search by kind asks
 * only the one it needs.
 */
class ItunesDb(
    val media: Media,
    private val country: String = "FR",
    private val client: OkHttpClient = Http.client,
    private val base: String = "https://itunes.apple.com",
) : MediaDb {
    enum class Media(val label: String, val media: String, val entity: String, val kind: WorkKind) {
        MOVIE("films", "movie", "movie", WorkKind.MOVIE),
        SERIES("séries", "tvShow", "tvSeason", WorkKind.SERIES),
        ALBUM("albums", "music", "album", WorkKind.MUSIC),
        EBOOK("livres", "ebook", "ebook", WorkKind.BOOK),
        AUDIOBOOK("livres audio", "audiobook", "audiobook", WorkKind.BOOK),
    }

    override val name = "iTunes (${media.label})"
    override val kinds = setOf(media.kind)

    override suspend fun search(text: String): List<Work> {
        val url = "$base/search".toHttpUrl().newBuilder().addQueryParameter("term", text).addQueryParameter("country", country)
            .addQueryParameter("media", media.media).addQueryParameter("entity", media.entity).addQueryParameter("limit", "15").build().toString()
        SitePolicy.pace("itunes.apple.com", "iTunes", careful = false, delayMs = 3_500)
        return parseSearch(Http.get(client, url, APP_UA))
    }

    fun parseSearch(json: String): List<Work> =
        parse(json).obj()?.get("results").arr().mapNotNull { e -> e.obj()?.let { work(it) } }.distinctBy { it.title.lowercase() + "|" + it.year }

    /** Films and e-books are « tracks », series, albums and audiobooks « collections ». */
    private val byTrack get() = media == Media.MOVIE || media == Media.EBOOK

    private fun work(r: JsonObject): Work? {
        val raw = (if (byTrack) r.s("trackName") else r.s("collectionName")) ?: return null
        // a season is « Show, Season 2 » (or « Saison 2 »): the show is the work
        val title = if (media == Media.SERIES) raw.replace(SEASON, "").trim() else raw
        val creator = r.s("artistName")
        return Work(
            title = if (media == Media.ALBUM && creator != null) "$creator - $title" else title,
            kind = media.kind,
            year = year(r.s("releaseDate")),
            altTitles = altTitles(title, creator),
            overview = r.s("longDescription") ?: plain(r.s("description")),
            poster = r.s("artworkUrl100")?.replace("http://", "https://"),
            creator = creator,
            ids = WorkIds(itunes = (if (byTrack) r.s("trackId") else r.s("collectionId"))?.toLongOrNull()),
            sources = setOf("iTunes"),
            page = (r.s("trackViewUrl") ?: r.s("collectionViewUrl"))?.replace("http://", "https://"),
            runtime = r.s("trackTimeMillis")?.toLongOrNull()?.let { (it / 60_000).toInt() }?.takeIf { it > 0 && media == Media.MOVIE },
        )
    }

    private fun altTitles(title: String, creator: String?): List<String> = when (media) {
        Media.ALBUM -> listOf(title)
        Media.EBOOK, Media.AUDIOBOOK -> listOfNotNull(creator?.let { "$it $title" })
        else -> emptyList()
    }

    companion object {
        private val SEASON = Regex(""",?\s*(Season|Saison|Staffel|Temporada|Stagione)\s*\d+.*$""", RegexOption.IGNORE_CASE)

        /** The country of the store from the app's language (« fr-FR » → FR). */
        fun country(language: String): String = language.substringAfter('-', "").takeIf { it.length == 2 }?.uppercase() ?: "FR"
    }
}

/** MangaDex, OE-30: manga with their titles in every language, no key. MangaDex guarantees 5 requests a second: one a second. */
class MangaDexDb(private val client: OkHttpClient = Http.client, private val base: String = "https://api.mangadex.org") : MediaDb {
    override val name = "MangaDex"
    override val kinds = setOf(WorkKind.BOOK)

    override suspend fun search(text: String): List<Work> {
        val url = "$base/manga".toHttpUrl().newBuilder().addQueryParameter("title", text).addQueryParameter("limit", "15")
            .addQueryParameter("includes[]", "cover_art").addQueryParameter("order[relevance]", "desc")
            .apply { listOf("safe", "suggestive", "erotica", "pornographic").forEach { addQueryParameter("contentRating[]", it) } }
            .build().toString()
        SitePolicy.pace("api.mangadex.org", name, careful = false, delayMs = 1_000)
        return parseSearch(Http.get(client, url, APP_UA))
    }

    /** Every title of each manga, with its language (for the collection of titles, OE-16). */
    fun titlesOf(a: JsonObject?): List<LangTitle> {
        val out = ArrayList<LangTitle>()
        a.o("title")?.forEach { (l, v) -> (v as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }?.let { out += LangTitle(it, l, name) } }
        a?.get("altTitles").arr().forEach { e -> e.obj()?.forEach { (l, v) -> (v as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }?.let { out += LangTitle(it, l, name) } } }
        return out
    }

    fun parseSearch(json: String): List<Work> = parse(json).obj()?.get("data").arr().mapNotNull { e ->
        val d = e.obj() ?: return@mapNotNull null
        val id = d.s("id") ?: return@mapNotNull null
        val a = d.o("attributes") ?: return@mapNotNull null
        val all = titlesOf(a)
        val main = a.o("title")
        val title = main.s("fr") ?: main.s("en") ?: all.firstOrNull { it.lang == "fr" }?.text ?: all.firstOrNull { it.lang == "en" }?.text
            ?: all.firstOrNull()?.text ?: return@mapNotNull null
        val cover = d["relationships"].arr().mapNotNull { it.obj() }.firstOrNull { it.s("type") == "cover_art" }.o("attributes").s("fileName")
        val links = a.o("links")
        Work(
            title = title,
            kind = WorkKind.BOOK,
            year = a.i("year"),
            originalTitle = all.firstOrNull { it.lang == a.s("originalLanguage") }?.text,
            altTitles = all.map { it.text },
            overview = a.o("description").let { it.s("fr") ?: it.s("en") },
            poster = cover?.let { "https://uploads.mangadex.org/covers/$id/$it.256.jpg" },
            ids = WorkIds(mangadex = id, anilist = links.s("al")?.toIntOrNull(), mal = links.s("mal")?.toIntOrNull(), kitsu = links.s("kt")?.toIntOrNull()),
            sources = setOf(name),
            page = "https://mangadex.org/title/$id",
            originalLanguage = a.s("originalLanguage"),
        )
    }
}

/** AniList, OE-31: manga and light novels (type MANGA), the same titles as for anime. No key, one request a second. */
class AniListMangaDb(private val client: OkHttpClient = Http.client, private val endpoint: String = "https://graphql.anilist.co") : MediaDb {
    override val name = "AniList (mangas)"
    override val kinds = setOf(WorkKind.BOOK)

    override suspend fun search(text: String): List<Work> {
        val body = buildJsonObject {
            put("query", QUERY)
            put("variables", buildJsonObject { put("q", text) })
        }.toString()
        SitePolicy.pace("graphql.anilist.co", "AniList", careful = false, delayMs = 1_000)
        return parseSearch(Http.postJsonWith(client, endpoint, body, mapOf("User-Agent" to APP_UA, "Accept" to "application/json")))
    }

    fun parseSearch(json: String): List<Work> = parse(json).obj().o("data").o("Page")?.get("media").arr().mapNotNull { e ->
        val m = e.obj() ?: return@mapNotNull null
        val t = m.o("title")
        val title = t.s("english") ?: t.s("romaji") ?: return@mapNotNull null
        Work(
            title = title,
            kind = WorkKind.BOOK,
            year = m.o("startDate").i("year"),
            originalTitle = t.s("native"),
            altTitles = listOfNotNull(t.s("romaji"), t.s("english")) + texts(m["synonyms"]),
            overview = plain(m.s("description")),
            poster = m.o("coverImage").s("medium"),
            ids = WorkIds(anilist = m.i("id"), mal = m.i("idMal")),
            sources = setOf(name),
            page = m.s("siteUrl"),
            rating = m.i("averageScore")?.let { it / 10.0 },
            creator = m.s("format")?.let { if (it == "NOVEL") "Roman" else null },
            // OE-64: AniList gives the country of origin (JP, KR, CN, TW)
            originalLanguage = m.s("countryOfOrigin")?.let { fr.lillite.partage.core.TitleLanguages.key(it, region = true) }?.takeIf { it.isNotEmpty() },
        )
    }

    private companion object {
        const val QUERY = "query(\$q:String){Page(perPage:15){media(search:\$q,type:MANGA){id idMal siteUrl format title{romaji english native} " +
            "synonyms countryOfOrigin startDate{year} averageScore description(asHtml:false) coverImage{medium}}}}"
    }
}

/**
 * Shikimori, OE-32: anime with their Russian, English and Japanese titles and synonyms, and their
 * MyAnimeList number. No key; Shikimori allows 5 requests a second and 90 a minute: one a second.
 */
class ShikimoriDb(private val client: OkHttpClient = Http.client, private val base: String = "https://shikimori.io") : MediaDb {
    override val name = "Shikimori"
    override val kinds = setOf(WorkKind.ANIME)

    override suspend fun search(text: String): List<Work> {
        val body = buildJsonObject {
            put("query", QUERY)
            put("variables", buildJsonObject { put("q", text) })
        }.toString()
        SitePolicy.pace("shikimori.io", name, careful = false, delayMs = 1_000)
        return parseSearch(Http.postJsonWith(client, "$base/api/graphql", body, mapOf("User-Agent" to APP_UA, "Accept" to "application/json")))
    }

    fun parseSearch(json: String): List<Work> = parse(json).obj().o("data")?.get("animes").arr().mapNotNull { e ->
        val a = e.obj() ?: return@mapNotNull null
        val title = a.s("english") ?: a.s("name") ?: return@mapNotNull null
        Work(
            title = title,
            kind = WorkKind.ANIME,
            year = a.o("airedOn").i("year"),
            originalTitle = a.s("japanese"),
            altTitles = listOfNotNull(a.s("name"), a.s("russian"), a.s("english")) + texts(a["synonyms"]),
            poster = a.o("poster").s("mainUrl"),
            ids = WorkIds(mal = a.s("malId")?.toIntOrNull()),
            episodes = a.i("episodes") ?: 0,
            sources = setOf(name),
            page = a.s("url"),
            rating = a.s("score")?.toDoubleOrNull()?.takeIf { it > 0 },
        )
    }

    private companion object {
        const val QUERY = "query(\$q:String){animes(search:\$q,limit:10){id malId name russian english japanese synonyms episodes score " +
            "url airedOn{year} poster{mainUrl}}}"
    }
}

/** Deezer, OE-33: albums and their artists, no key; one request every half second. */
class DeezerDb(private val client: OkHttpClient = Http.client, private val base: String = "https://api.deezer.com") : MediaDb {
    override val name = "Deezer"
    override val kinds = setOf(WorkKind.MUSIC)

    override suspend fun search(text: String): List<Work> {
        val url = "$base/search/album".toHttpUrl().newBuilder().addQueryParameter("q", text).addQueryParameter("limit", "15").build().toString()
        SitePolicy.pace("api.deezer.com", name, careful = false, delayMs = 500)
        return parseSearch(Http.get(client, url, APP_UA))
    }

    fun parseSearch(json: String): List<Work> = parse(json).obj()?.get("data").arr().mapNotNull { e ->
        val d = e.obj() ?: return@mapNotNull null
        val title = d.s("title") ?: return@mapNotNull null
        val artist = d.o("artist").s("name")
        Work(
            title = if (artist != null) "$artist - $title" else title,
            kind = WorkKind.MUSIC,
            altTitles = listOf(title),
            creator = artist,
            poster = d.s("cover_medium"),
            sources = setOf(name),
            page = d.s("link"),
        )
    }
}

/** Gutendex (Project Gutenberg), OE-34: public-domain books, no key; one request a second. */
class GutendexDb(private val client: OkHttpClient = Http.client, private val base: String = "https://gutendex.com") : MediaDb {
    override val name = "Gutendex (Projet Gutenberg)"
    override val kinds = setOf(WorkKind.BOOK)

    override suspend fun search(text: String): List<Work> {
        val url = "$base/books".toHttpUrl().newBuilder().addQueryParameter("search", text).build().toString()
        SitePolicy.pace("gutendex.com", name, careful = false, delayMs = 1_000)
        return parseSearch(Http.get(client, url, APP_UA))
    }

    fun parseSearch(json: String): List<Work> = parse(json).obj()?.get("results").arr().take(15).mapNotNull { e ->
        val b = e.obj() ?: return@mapNotNull null
        val title = b.s("title") ?: return@mapNotNull null
        val id = b.i("id")
        // Gutenberg writes « Dumas, Alexandre »: the usual order reads better and searches better
        val author = b["authors"].arr().firstOrNull()?.obj().s("name")?.let { n ->
            if (',' in n) n.substringAfter(',').trim() + " " + n.substringBefore(',').trim() else n
        }
        Work(
            title = title,
            kind = WorkKind.BOOK,
            altTitles = listOfNotNull(author?.let { "$it $title" }),
            creator = author,
            poster = b.o("formats").s("image/jpeg"),
            sources = setOf(name),
            page = id?.let { "https://www.gutenberg.org/ebooks/$it" },
        )
    }
}

/**
 * Simkl, OE-35: films, series and anime with every title and their TMDB, IMDb and MyAnimeList
 * numbers. The user's free client id (non-commercial use); Simkl allows 10 requests a second: two.
 * Simkl asks that its name and a link to the work's page be shown with its data (the card does).
 */
class SimklDb(private val clientId: String, private val client: OkHttpClient = Http.client, private val base: String = "https://api.simkl.com") : MediaDb, TitleSource {
    override val name = "Simkl"
    override val kinds = setOf(WorkKind.MOVIE, WorkKind.SERIES, WorkKind.ANIME)

    private fun url(text: String) = "$base/search/all".toHttpUrl().newBuilder().addQueryParameter("q", text)
        .addQueryParameter("client_id", clientId).addQueryParameter("app-name", "partagep2p").addQueryParameter("app-version", "1.0")
        .addQueryParameter("extended", "full").addQueryParameter("limit", "20").build().toString()

    private suspend fun call(text: String): String {
        SitePolicy.pace("api.simkl.com", name, careful = false, delayMs = 500)
        return Http.fetch(client, url(text), headers = mapOf("simkl-api-key" to clientId, "Accept" to "application/json"), userAgent = APP_UA).first
    }

    override suspend fun search(text: String): List<Work> = parseSearch(call(text))

    /** The titles of a work Simkl knows, found by its title and checked against its numbers. */
    override suspend fun titles(work: Work): List<LangTitle> {
        val i = work.ids
        if (listOf(i.simkl, i.tmdb, i.imdb, i.mal).all { it == null }) return emptyList()
        val raw = parse(call(work.title)).arr().mapNotNull { it.obj() }
        val hit = raw.firstOrNull { o ->
            val ids = o.o("ids")
            (i.simkl != null && ids.i("simkl_id") == i.simkl) || (i.imdb != null && ids.s("imdb") == i.imdb) ||
                (i.tmdb != null && ids.s("tmdb")?.toIntOrNull() == i.tmdb) || (i.mal != null && ids.s("mal")?.toIntOrNull() == i.mal)
        } ?: return emptyList()
        return allTitles(hit)
    }

    fun allTitles(o: JsonObject): List<LangTitle> = buildList {
        o.s("title")?.let { add(LangTitle(it, null, name)) }
        o.s("title_romaji")?.let { add(LangTitle(it, "x-jat", name)) }
        o.s("title_en")?.let { add(LangTitle(it, "en", name)) }
        // all_titles: a list of strings, or of { title / name, lang }
        o["all_titles"].arr().forEach { e ->
            (e as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }?.let { add(LangTitle(it, null, name)) }
            e.obj()?.let { t -> (t.s("title") ?: t.s("name"))?.let { add(LangTitle(it, t.s("lang") ?: t.s("language"), name)) } }
        }
    }

    fun parseSearch(json: String): List<Work> = parse(json).arr().mapNotNull { e ->
        val o = e.obj() ?: return@mapNotNull null
        val title = o.s("title") ?: return@mapNotNull null
        val type = o.s("endpoint_type") ?: o.s("type")
        val ids = o.o("ids")
        val kind = when (type) { "movies", "movie" -> WorkKind.MOVIE; "anime" -> WorkKind.ANIME; else -> WorkKind.SERIES }
        val simkl = ids.i("simkl_id") ?: ids.i("simkl")
        Work(
            title = o.s("title_en")?.takeIf { kind == WorkKind.ANIME } ?: title,
            kind = kind,
            year = o.i("year"),
            altTitles = allTitles(o).map { it.text },
            poster = o.s("poster")?.let { "https://simkl.in/posters/${it}_m.jpg" },
            ids = WorkIds(simkl = simkl, tmdb = ids.s("tmdb")?.toIntOrNull(), imdb = ids.s("imdb")?.takeIf { it.startsWith("tt") }, mal = ids.s("mal")?.toIntOrNull()),
            episodes = o.i("ep_count") ?: 0,
            sources = setOf(name),
            page = pageOf(o, kind, simkl, ids.s("slug")),
        )
    }

    private fun pageOf(o: JsonObject, kind: WorkKind, simkl: Int?, slug: String?): String? {
        o.s("url")?.let { return if (it.startsWith("http")) it else "https://simkl.com$it" }
        val path = when (kind) { WorkKind.MOVIE -> "movies"; WorkKind.ANIME -> "anime"; else -> "tv" }
        return simkl?.let { "https://simkl.com/$path/$it" + (slug?.let { s -> "/$s" } ?: "") }
    }
}
