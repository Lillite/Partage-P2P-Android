package fr.lillite.partage.search.media

import fr.lillite.partage.core.LangTitle
import fr.lillite.partage.core.MediaDb
import fr.lillite.partage.core.TitleSource
import fr.lillite.partage.core.Work
import fr.lillite.partage.core.WorkIds
import fr.lillite.partage.core.WorkKind
import fr.lillite.partage.search.Http
import fr.lillite.partage.search.SitePolicy
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient

private fun strings(e: kotlinx.serialization.json.JsonElement?): List<String> =
    e.arr().mapNotNull { (it as? JsonPrimitive)?.content?.takeIf { s -> s.isNotBlank() && s != "null" } }

/** Kitsu: anime with their titles and, through its mappings, the AniDB, MyAnimeList and TVDB numbers. No key. */
class KitsuDb(private val client: OkHttpClient = Http.client, private val base: String = "https://kitsu.io/api/edge") : MediaDb {
    override val name = "Kitsu"
    override val kinds = setOf(WorkKind.ANIME)

    override suspend fun search(text: String): List<Work> {
        val url = "$base/anime".toHttpUrl().newBuilder()
            .addQueryParameter("filter[text]", text).addQueryParameter("page[limit]", "15")
            .addQueryParameter("include", "mappings").build().toString()
        SitePolicy.pace("kitsu.io", name, careful = false, delayMs = 1_000)
        return parseSearch(Http.fetch(client, url, headers = mapOf("Accept" to "application/vnd.api+json"), userAgent = APP_UA).first)
    }

    fun parseSearch(json: String): List<Work> {
        val root = parse(json).obj()
        // mappings come apart from the anime, in "included", linked by their id
        val mappings = root?.get("included").arr().mapNotNull { it.obj() }.filter { it.s("type") == "mappings" }
            .associate { m -> m.s("id") to m.o("attributes") }
        return root?.get("data").arr().mapNotNull { e ->
            val d = e.obj() ?: return@mapNotNull null
            val a = d.o("attributes") ?: return@mapNotNull null
            val titles = a.o("titles")
            val title = titles.s("en") ?: a.s("canonicalTitle") ?: titles.s("en_jp") ?: return@mapNotNull null
            var ids = WorkIds()
            d.o("relationships").o("mappings")?.get("data").arr().mapNotNull { mappings[it.obj().s("id")] }.forEach { m ->
                val site = m.s("externalSite").orEmpty(); val id = m.s("externalId")
                ids = when (site) {
                    "anidb" -> ids.copy(anidb = id?.toIntOrNull())
                    "myanimelist/anime" -> ids.copy(mal = id?.toIntOrNull())
                    "anilist/anime" -> ids.copy(anilist = id?.toIntOrNull())
                    "thetvdb/series", "thetvdb" -> ids.copy(tvdb = id?.substringBefore('/')?.toIntOrNull())
                    else -> ids
                }
            }
            Work(
                title = title,
                kind = WorkKind.ANIME,
                year = year(a.s("startDate")),
                originalTitle = titles.s("ja_jp"),
                altTitles = listOfNotNull(a.s("canonicalTitle"), titles.s("en_jp"), titles.s("en")) + strings(a["abbreviatedTitles"]),
                overview = a.s("synopsis"),
                poster = a.o("posterImage").s("small"),
                ids = ids,
                episodes = a.i("episodeCount") ?: 0,
                sources = setOf(name),
                page = a.s("slug")?.let { "https://kitsu.app/anime/$it" },
            )
        }
    }
}

/** Jikan: MyAnimeList's anime, without a key. Strict limits (3 a second, 60 a minute): one a second and a bit. */
class JikanDb(private val client: OkHttpClient = Http.client, private val base: String = "https://api.jikan.moe/v4") : MediaDb, TitleSource {
    override val name = "Jikan (MyAnimeList)"
    override val kinds = setOf(WorkKind.ANIME)

    override suspend fun search(text: String): List<Work> {
        val url = "$base/anime".toHttpUrl().newBuilder().addQueryParameter("q", text).addQueryParameter("limit", "15").build().toString()
        SitePolicy.pace("api.jikan.moe", name, careful = false, delayMs = 1_200)
        return parseSearch(Http.get(client, url, APP_UA))
    }

    /** Every title MyAnimeList has for an anime (OE-21), by its MyAnimeList number. */
    override suspend fun titles(work: Work): List<LangTitle> {
        val id = work.ids.mal ?: return emptyList()
        if (work.kind != WorkKind.ANIME) return emptyList()
        SitePolicy.pace("api.jikan.moe", name, careful = false, delayMs = 1_200)
        return parseTitles(Http.get(client, "$base/anime/$id", APP_UA))
    }

    /** Jikan's « titles »: Default (romaji), Synonym, Japanese, English, French, German, Spanish… */
    fun parseTitles(json: String): List<LangTitle> {
        val d = parse(json).obj().o("data") ?: return emptyList()
        val langs = mapOf("default" to "x-jat", "japanese" to "ja", "english" to "en", "french" to "fr", "german" to "de",
            "spanish" to "es", "italian" to "it", "portuguese" to "pt", "korean" to "ko", "chinese" to "zh", "russian" to "ru",
        )
        return d["titles"].arr().mapNotNull { e ->
            val t = e.obj() ?: return@mapNotNull null
            t.s("title")?.let { LangTitle(it, langs[t.s("type")?.lowercase()], name) }
        } + strings(d["title_synonyms"]).map { LangTitle(it, null, name) }
    }

    fun parseSearch(json: String): List<Work> = parse(json).obj()?.get("data").arr().mapNotNull { e ->
        val d = e.obj() ?: return@mapNotNull null
        val title = d.s("title_english") ?: d.s("title") ?: return@mapNotNull null
        Work(
            title = title,
            kind = WorkKind.ANIME,
            year = d.i("year") ?: year(d.o("aired").s("from")),
            originalTitle = d.s("title_japanese"),
            altTitles = listOfNotNull(d.s("title"), d.s("title_english")) + d["titles"].arr().mapNotNull { it.obj().s("title") } + strings(d["title_synonyms"]),
            overview = d.s("synopsis"),
            poster = d.o("images").o("jpg").s("image_url"),
            ids = WorkIds(mal = d.i("mal_id")),
            episodes = d.i("episodes") ?: 0,
            sources = setOf(name),
            page = d.s("url"),
        )
    }
}

/** Google Books: books. No key for light use; the user's key, when given, lifts the limit. */
class GoogleBooksDb(private val key: String? = null, private val client: OkHttpClient = Http.client,
                    private val base: String = "https://www.googleapis.com/books/v1") : MediaDb {
    override val name = "Google Books"
    override val kinds = setOf(WorkKind.BOOK)

    override suspend fun search(text: String): List<Work> {
        val b = "$base/volumes".toHttpUrl().newBuilder().addQueryParameter("q", text).addQueryParameter("maxResults", "15")
        key?.takeIf { it.isNotBlank() }?.let { b.addQueryParameter("key", it) }
        SitePolicy.pace("www.googleapis.com", name, careful = false, delayMs = 1_000)
        return parseSearch(Http.get(client, b.build().toString(), APP_UA))
    }

    fun parseSearch(json: String): List<Work> = parse(json).obj()?.get("items").arr().mapNotNull { e ->
        val v = e.obj().o("volumeInfo") ?: return@mapNotNull null
        val title = v.s("title") ?: return@mapNotNull null
        val author = strings(v["authors"]).firstOrNull()
        Work(
            title = v.s("subtitle")?.let { "$title : $it" } ?: title,
            kind = WorkKind.BOOK,
            year = year(v.s("publishedDate")),
            altTitles = listOfNotNull(title, author?.let { "$it $title" }),
            overview = v.s("description"),
            poster = v.o("imageLinks").s("thumbnail")?.replace("http://", "https://"),
            creator = author,
            sources = setOf(name),
            page = v.s("infoLink")?.replace("http://", "https://"),
        )
    }
}

/**
 * Wikidata: the bridge between the databases. A work found anywhere gets the numbers the others
 * know it by (IMDb, TMDB, TVDB, TVmaze, AniDB, MyAnimeList, AniList, MusicBrainz, Douban). Free (CC0).
 *
 * The property numbers below are checked against their names on Wikidata once (one request), and a
 * number whose name does not match is left out, rather than trusting a number blindly.
 */
class WikidataDb(
    private val client: OkHttpClient = Http.client,
    private val base: String = "https://www.wikidata.org/w/api.php",
    /** The phone's language, searched too besides French and English (OE-28). */
    private val language: String = "fr",
) : MediaDb, TitleSource {
    override val name = "Wikidata"
    override val kinds = setOf(WorkKind.MOVIE, WorkKind.SERIES, WorkKind.ANIME, WorkKind.MUSIC, WorkKind.BOOK, WorkKind.GAME)

    /** Property → words its English name must contain. */
    internal val expected = linkedMapOf(
        "P345" to "imdb", "P4947" to "tmdb movie", "P4983" to "tmdb tv", "P4835" to "tvdb", "P8600" to "tvmaze",
        "P5646" to "anidb anime", "P4086" to "myanimelist anime", "P8729" to "anilist anime",
        "P436" to "musicbrainz release group", "P4529" to "douban film",
        // OE-28: books and games
        "P1733" to "steam application", "P5794" to "igdb game", "P648" to "open library",
    )
    @Volatile private var checked: Set<String>? = null

    private suspend fun call(vararg params: Pair<String, String>): String {
        val b = base.toHttpUrl().newBuilder()
        (params.toList() + ("format" to "json")).forEach { (k, v) -> b.addQueryParameter(k, v) }
        // Wikimedia asks for a real name and few parallel requests
        SitePolicy.pace("www.wikidata.org", name, careful = false, delayMs = 500)
        return Http.get(client, b.build().toString(), APP_UA)
    }

    /** The property numbers whose names matched; asked once. */
    private suspend fun properties(): Set<String> = checked ?: run {
        val ok = checkProperties(call("action" to "wbgetentities", "ids" to expected.keys.joinToString("|"), "props" to "labels", "languages" to "en"))
        checked = ok
        ok
    }

    fun checkProperties(json: String): Set<String> {
        val ents = parse(json).obj().o("entities") ?: return emptySet()
        return expected.filter { (p, words) ->
            val label = ents.o(p).o("labels").o("en").s("value")?.lowercase()?.replace(".", "") ?: return@filter false
            words.split(' ').all { label.contains(it) }
        }.keys
    }

    /** The languages searched (OE-28): French, English and the phone's own, without repeats. */
    private val searchLanguages: List<String> get() = listOf("fr", "en", language.substringBefore('-').lowercase()).filter { it.length in 2..3 }.distinct()

    override suspend fun search(text: String): List<Work> {
        val props = properties()
        val found = LinkedHashSet<String>()
        // the labels and aliases in each language (as before for French), then the full-text search,
        // which matches a title in any language (OE-28)
        for (l in searchLanguages) {
            runCatching {
                parse(call("action" to "wbsearchentities", "search" to text, "language" to l, "uselang" to "fr", "limit" to "10", "type" to "item"))
                    .obj()?.get("search").arr().mapNotNull { it.obj().s("id") }.forEach { found += it }
            }.onFailure { if (l == "fr") throw it }
        }
        runCatching {
            parse(call("action" to "query", "list" to "search", "srsearch" to text, "srnamespace" to "0", "srlimit" to "10"))
                .obj().o("query")?.get("search").arr().mapNotNull { it.obj().s("title")?.takeIf { t -> t.startsWith("Q") } }.forEach { found += it }
        }
        if (found.isEmpty()) return emptyList()
        val langs = (listOf("fr", "en", "ja") + searchLanguages).distinct().joinToString("|")
        return parseEntities(call("action" to "wbgetentities", "ids" to found.take(MAX_ITEMS).joinToString("|"),
            "props" to "labels|aliases|descriptions|claims|sitelinks/urls", "languages" to langs), props)
    }

    /** The Wikidata item of a work, found by one of the numbers it has. */
    private suspend fun itemOf(work: Work, props: Set<String>): String? {
        val i = work.ids
        val (p, v) = listOfNotNull(
            i.imdb?.let { "P345" to it }, i.mal?.let { "P4086" to it.toString() }, i.anidb?.let { "P5646" to it.toString() },
            i.anilist?.let { "P8729" to it.toString() }, i.tvdb?.let { "P4835" to it.toString() }, i.musicbrainz?.let { "P436" to it },
            i.tmdb?.let { (if (work.kind == WorkKind.MOVIE) "P4947" else "P4983") to it.toString() },
            i.tvmaze?.let { "P8600" to it.toString() }, i.steam?.let { "P1733" to it.toString() }, i.igdb?.let { "P5794" to it },
            i.openlibrary?.let { "P648" to it },
        ).firstOrNull { it.first in props } ?: return null
        return parse(call("action" to "query", "list" to "search", "srsearch" to "haswbstatement:$p=$v", "srlimit" to "1"))
            .obj().o("query")?.get("search").arr().firstOrNull()?.obj().s("title")
    }

    /** The labels and aliases of the work's item in every language Wikidata has (OE-19). */
    override suspend fun titles(work: Work): List<LangTitle> {
        val q = (work.page?.substringAfter("wikidata.org/wiki/", "")?.takeIf { it.startsWith("Q") }) ?: itemOf(work, properties()) ?: return emptyList()
        return parseAllTitles(call("action" to "wbgetentities", "ids" to q, "props" to "labels|aliases"))
    }

    /** Every label and alias of the items in [json], with their language. */
    fun parseAllTitles(json: String): List<LangTitle> {
        val ents = parse(json).obj().o("entities") ?: return emptyList()
        return ents.values.flatMap { e ->
            val o = e.obj()
            val labels = o.o("labels")?.values?.mapNotNull { v -> v.obj()?.let { l -> l.s("value")?.let { LangTitle(it, l.s("language"), name) } } }.orEmpty()
            val aliases = o.o("aliases")?.values?.flatMap { list -> list.arr().mapNotNull { v -> v.obj()?.let { l -> l.s("value")?.let { LangTitle(it, l.s("language"), name) } } } }.orEmpty()
            labels + aliases
        }
    }

    /** Fills in the numbers a work lacks, from the Wikidata item that shares one it has. */
    suspend fun enrich(work: Work): Work {
        val props = properties()
        val i = work.ids
        val (p, v) = listOfNotNull(
            i.imdb?.let { "P345" to it }, i.mal?.let { "P4086" to it.toString() }, i.anidb?.let { "P5646" to it.toString() },
            i.anilist?.let { "P8729" to it.toString() }, i.tvdb?.let { "P4835" to it.toString() }, i.musicbrainz?.let { "P436" to it },
            i.tmdb?.let { (if (work.kind == WorkKind.MOVIE) "P4947" else "P4983") to it.toString() },
        ).firstOrNull { it.first in props } ?: return work
        val q = parse(call("action" to "query", "list" to "search", "srsearch" to "haswbstatement:$p=$v", "srlimit" to "1"))
            .obj().o("query")?.get("search").arr().firstOrNull()?.obj().s("title") ?: return work
        val other = parseEntities(call("action" to "wbgetentities", "ids" to q, "props" to "labels|aliases|claims", "languages" to "fr|en|ja"), props).firstOrNull()
            ?: return work
        return fr.lillite.partage.core.WorkMerger.merge(listOf(work, other.copy(kind = work.kind, year = work.year ?: other.year))).first()
    }

    fun parseEntities(json: String, props: Set<String> = expected.keys): List<Work> {
        val ents = parse(json).obj().o("entities") ?: return emptyList()
        return ents.values.mapNotNull { e ->
            val o = e.obj() ?: return@mapNotNull null
            val claims = o.o("claims")
            fun claim(p: String): String? = if (p !in props) null else
                claims?.get(p).arr().firstOrNull()?.obj().o("mainsnak").o("datavalue")?.get("value")?.let { (it as? JsonPrimitive)?.content }
            fun date(p: String): Int? = claims?.get(p).arr().mapNotNull {
                it.obj().o("mainsnak").o("datavalue").o("value").s("time")?.removePrefix("+")?.let(::year)
            }.minOrNull()
            val ids = WorkIds(
                imdb = claim("P345")?.takeIf { it.startsWith("tt") }, tmdb = (claim("P4947") ?: claim("P4983"))?.toIntOrNull(),
                tvdb = claim("P4835")?.toIntOrNull(), tvmaze = claim("P8600")?.toIntOrNull(), anidb = claim("P5646")?.toIntOrNull(),
                mal = claim("P4086")?.toIntOrNull(), anilist = claim("P8729")?.toIntOrNull(), musicbrainz = claim("P436"),
                douban = claim("P4529"),
                steam = claim("P1733")?.toIntOrNull(), igdb = claim("P5794"), openlibrary = claim("P648"),
            )
            // only items that are works some database knows: the rest (people, places…) is noise here
            val kind = when {
                ids.anidb != null || ids.mal != null || ids.anilist != null -> WorkKind.ANIME
                claim("P4947") != null -> WorkKind.MOVIE
                ids.tvdb != null || ids.tvmaze != null || claim("P4983") != null -> WorkKind.SERIES
                ids.musicbrainz != null -> WorkKind.MUSIC
                ids.steam != null || ids.igdb != null -> WorkKind.GAME
                ids.openlibrary != null -> WorkKind.BOOK
                ids.imdb != null -> WorkKind.MOVIE
                else -> return@mapNotNull null
            }
            val labels = o.o("labels")
            fun label(l: String) = labels.o(l).s("value")
            // a work with no French or English label yet (a Russian film, a Japanese manga…) keeps its own (OE-28)
            val title = label("fr") ?: label("en") ?: label(language.substringBefore('-').lowercase())
                ?: labels?.values?.firstNotNullOfOrNull { it.obj().s("value") } ?: return@mapNotNull null
            Work(
                title = title,
                kind = kind,
                year = date("P577") ?: date("P580"),
                originalTitle = label("ja")?.takeIf { kind == WorkKind.ANIME },
                altTitles = listOfNotNull(label("en")) + listOf("fr", "en").flatMap { l -> o.o("aliases")?.get(l).arr().mapNotNull { it.obj().s("value") } }.take(6),
                overview = o.o("descriptions").o("fr").s("value") ?: o.o("descriptions").o("en").s("value"),
                ids = ids,
                sources = setOf(name),
                page = o.s("id")?.let { "https://www.wikidata.org/wiki/$it" },
            )
        }
    }

    private companion object {
        /** Items read at once (Wikidata takes at most 50 per request). */
        const val MAX_ITEMS = 30
    }
}
