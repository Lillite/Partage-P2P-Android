package fr.lillite.partage.core.index

import fr.lillite.partage.core.Classifier
import fr.lillite.partage.core.ContentKind
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * RS-101: the torrents of Internet Archive, harvested by collection through its scrape API (a
 * cursor, [PAGE] items a call), each with its torrent's hash (field `btih`) and its size: every
 * Internet Archive torrent downloads from the archive's own web seeds (written in its metadata,
 * read when it is downloaded). One call a second at most ([gapMs]); a collection read to its end
 * is then asked only for what was added since a week before the day its pass started.
 */
class ArchiveHarvest(
    /** Reads one answer of the API (the app goes through its network rule and proxy). */
    private val get: (String) -> String,
    private val state: ArchiveState,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: (Long) -> Unit = Thread::sleep,
    private val gapMs: Long = GAP_MS,
) {
    private var lastCall = Long.MIN_VALUE / 2

    /**
     * One answer of the API: its torrents, the exact .torrent of each ([links], by hash: the
     * item's `<item>_archive.torrent`, with its metadata and web seeds), the items without a
     * torrent, and where to go on.
     */
    class Page(val torrents: List<IndexedTorrent>, val withoutTorrent: Int, val cursor: String?, val total: Long?, val links: Map<String, String> = emptyMap())

    /**
     * The pages of [collection] still to read, from where the last pass stopped. The cursor moves
     * on only when the next page is asked for, once the caller wrote the one before: a harvest
     * cut short reads that page again, never skips it.
     */
    fun pages(collection: String, stopped: () -> Boolean = { false }): Sequence<Page> = sequence {
        val start = state.of(collection)
        var cursor = start.cursor
        val since = start.since
        val passStarted = start.passStarted ?: day(clock())
        while (true) {
            // asked before the call: a harvest stopped spends no call
            if (stopped()) throw java.util.concurrent.CancellationException("moisson arrêtée")
            pace()
            val page = try {
                parse(
                    try {
                        get(url(collection, since, cursor))
                    } finally {
                        // the gap runs from the end of an answer: never two calls closer than [gapMs] on the archive's side
                        lastCall = clock()
                    },
                    clock(), collection,
                )
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                // a cursor refused (too old) would fail every day: the pass starts again from its start (merged, never doubled)
                if (cursor != null) state.put(collection, ArchiveState.Mark(cursor = null, since = since, passStarted = passStarted))
                throw e
            }
            yield(page)
            cursor = page.cursor
            if (cursor == null) {
                // read to its end: next time, only what was added since this pass began (a week before,
                // for the items whose torrent the archive makes some days after them)
                state.put(collection, ArchiveState.Mark(cursor = null, since = dayBefore(passStarted, SINCE_MARGIN_DAYS), passStarted = null))
                break
            }
            state.put(collection, ArchiveState.Mark(cursor = cursor, since = since, passStarted = passStarted))
        }
    }

    private fun pace() {
        val wait = lastCall + gapMs - clock()
        if (wait > 0) sleep(wait)
    }

    companion object {
        /** RS-101: the collections harvested unless the user chose others. */
        val DEFAULT_COLLECTIONS = listOf("feature_films", "opensource_movies", "etree", "librivoxaudio", "softwarelibrary")
        const val ORIGIN = "Internet Archive"
        const val GAP_MS = 1_000L
        const val PAGE = 1_000
        private const val API = "https://archive.org/services/search/v1/scrape"
        private val NAME = Regex("[A-Za-z0-9._-]{1,100}")
        private val HASH = Regex("[0-9a-fA-F]{40}")
        private val DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC)
        private val json = Json { ignoreUnknownKeys = true }

        /** Whether [name] can be a collection's identifier (letters, digits, « . », « _ », « - »). */
        fun validCollection(name: String) = NAME.matches(name)

        fun day(at: Long): String = DAY.format(Instant.ofEpochMilli(at))

        /** RS-101: a week before the day a pass began, for the torrents the archive makes late. */
        const val SINCE_MARGIN_DAYS = 7L

        private fun dayBefore(day: String, days: Long): String =
            runCatching { java.time.LocalDate.parse(day).minusDays(days).toString() }.getOrDefault(day)

        /** RS-101: the item's own .torrent (its metadata and the archive's web seeds). */
        fun torrentUrl(item: String): String? = if (validCollection(item)) "https://archive.org/download/$item/${item}_archive.torrent" else null

        /** The scrape call for [collection], only the items added from [since] on when given, going on at [cursor]. */
        fun url(collection: String, since: String?, cursor: String?): String {
            require(validCollection(collection)) { "collection invalide : $collection" }
            val q = "collection:$collection" + (since?.let { " AND addeddate:[$it TO *]" } ?: "")
            fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
            return "$API?fields=identifier,title,btih,item_size,mediatype,addeddate&count=$PAGE&q=${enc(q)}" +
                (cursor?.let { "&cursor=${enc(it)}" } ?: "")
        }

        /** One answer of the scrape API; an item without a torrent hash is counted, never kept. */
        fun parse(body: String, now: Long, collection: String? = null): Page {
            val root = json.parseToJsonElement(body).jsonObject
            (root["error"] as? JsonPrimitive)?.contentOrNull?.let { error("Internet Archive : $it") }
            val items = (root["items"] as? JsonArray) ?: error("Internet Archive : réponse sans « items »")
            var without = 0
            val links = HashMap<String, String>()
            val torrents = items.mapNotNull { e ->
                val o = e as? JsonObject ?: return@mapNotNull null
                val hash = text(o["btih"])?.takeIf { HASH.matches(it) }?.lowercase()
                val id = text(o["identifier"])
                if (hash == null || id == null) {
                    without++
                    return@mapNotNull null
                }
                val name = text(o["title"])?.takeIf { it.isNotBlank() } ?: id
                torrentUrl(id)?.let { links[hash] = it }
                IndexedTorrent(
                    hash, name, (o["item_size"] as? JsonPrimitive)?.longOrNull ?: 0L, 0,
                    seen = now, kind = kindOf(text(o["mediatype"]), name, collection ?: id),
                    published = text(o["addeddate"])?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() },
                )
            }
            return Page(torrents, without, text(root["cursor"])?.takeIf { it.isNotEmpty() }, (root["total"] as? JsonPrimitive)?.longOrNull, links)
        }

        /** A field may come as a value or as a list of values (the first is kept). */
        private fun text(e: JsonElement?): String? = when (e) {
            is JsonPrimitive -> e.contentOrNull
            is JsonArray -> e.firstOrNull()?.let { text(it) }
            else -> null
        }

        /** LibriVox titles rarely say it: its collection (or the item's identifier) does. */
        private fun audioKind(name: String, where: String) =
            if (where.contains("librivox", true) || name.contains("librivox", true)) ContentKind.AUDIOBOOK else ContentKind.MUSIC

        private fun kindOf(mediatype: String?, name: String, where: String): String = when (mediatype) {
            "movies" -> ContentKind.MOVIE
            "audio", "etree" -> audioKind(name, where)
            "software" -> ContentKind.SOFTWARE
            "texts" -> ContentKind.EBOOK
            else -> Classifier.classify(name).kind
        }.name
    }
}

/** RS-101: where each collection's harvest stands (its cursor, the day from which to ask the new ones). */
class ArchiveState(private val file: File) {
    @Serializable
    data class Mark(val cursor: String? = null, val since: String? = null, val passStarted: String? = null)

    private val json = Json { ignoreUnknownKeys = true }
    private val marks: MutableMap<String, Mark> = runCatching {
        json.decodeFromString<Map<String, Mark>>(file.readText()).toMutableMap()
    }.getOrDefault(mutableMapOf())

    @Synchronized fun of(collection: String): Mark = marks[collection] ?: Mark()

    /** RS-101: the list « Internet Archive » removed from the index: the next pass reads every collection again. */
    @Synchronized fun clear() {
        marks.clear()
        file.delete()
    }

    @Synchronized fun put(collection: String, mark: Mark) {
        marks[collection] = mark
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        java.io.FileOutputStream(tmp).use { out ->
            out.write(json.encodeToString(marks.toMap()).toByteArray())
            out.fd.sync()
        }
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }
}
