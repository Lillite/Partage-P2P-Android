package fr.lillite.partage.core.index

import fr.lillite.partage.core.Classifier
import fr.lillite.partage.core.ContentKind
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.time.Instant

/**
 * RS-102: the user's own DHT crawler, imported whole then only what is new:
 * - bitmagnet, by its GraphQL API (`/graphql`, `torrentContent.search`), newest change first
 *   (`updated_at`), 100 a page; once read to its end, a pass stops at the first torrent it
 *   already had (changed no later than the newest of the pass before);
 * - magneticow (magnetico's web interface), by its API (`/api/v0.1/torrents`), oldest found
 *   first, going on after the last torrent read (its date and its id).
 * One call at a time with [gapMs] between, the place reached kept after each page.
 */
class InstanceHarvest(
    private val instance: Instance,
    /** One call to the instance: the address, and the body to send (POST) or null (GET); the app adds the password. */
    private val call: (url: String, body: String?) -> String,
    private val state: InstanceState,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: (Long) -> Unit = Thread::sleep,
    private val gapMs: Long = GAP_MS,
) {
    enum class Kind { BITMAGNET, MAGNETICOW }

    /** The instance: what it is and where (its password is kept apart, sealed). */
    @Serializable
    data class Instance(val kind: Kind, val url: String, val user: String = "") {
        /** The address without its last « / », http or https only. */
        val base: String get() = url.trim().trimEnd('/')

        fun valid(): Boolean = runCatching {
            val u = URI(base)
            (u.scheme == "http" || u.scheme == "https") && !u.host.isNullOrBlank() && u.userInfo == null
        }.getOrDefault(false)

        /** The list its torrents enter in the index. */
        val origin: String get() = when (kind) {
            Kind.BITMAGNET -> "bitmagnet ($host)"
            Kind.MAGNETICOW -> "magneticow ($host)"
        }

        private val host: String get() = runCatching { URI(base).host.orEmpty() }.getOrDefault("")
    }

    class Page(val torrents: List<IndexedTorrent>, val done: Boolean)

    private var lastCall = Long.MIN_VALUE / 2

    /** The pages still to read, from where the last pass stopped; the place moves on only when the next page is asked for. */
    fun pages(stopped: () -> Boolean = { false }): Sequence<Page> = when (instance.kind) {
        Kind.BITMAGNET -> bitmagnet(stopped)
        Kind.MAGNETICOW -> magneticow(stopped)
    }

    private fun get(url: String, body: String?): String {
        val wait = lastCall + gapMs - clock()
        if (wait > 0) sleep(wait)
        return try {
            call(url, body)
        } finally {
            lastCall = clock()
        }
    }

    private fun bitmagnet(stopped: () -> Boolean): Sequence<Page> = sequence {
        val key = instance.base
        val start = state.of(key)
        var offset = start.offset
        // the newest change of the pass before: a pass stops on reaching it; this pass's newest, kept for the next
        val known = start.mark
        var newest = start.passMark
        while (true) {
            if (stopped()) throw java.util.concurrent.CancellationException("import arrêté")
            val answer = Json.parseToJsonElement(get("${instance.base}/graphql", bitmagnetQuery(offset))).jsonObject
            graphQlError(answer)?.let { error("bitmagnet : $it") }
            val search = answer.obj("data")?.obj("torrentContent")?.obj("search") ?: error("bitmagnet : réponse sans « search »")
            val items = (search["items"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            val dated = items.map { it to (text(it["updatedAt"])?.let(::millis) ?: 0L) }
            if (newest == null) newest = dated.maxOfOrNull { it.second }?.takeIf { it > 0 }
            val fresh = if (known == null) dated else dated.filter { it.second > known }
            val reached = known != null && fresh.size < dated.size
            val last = reached || items.isEmpty() || (search["hasNextPage"] as? JsonPrimitive)?.contentOrNull == "false"
            yield(Page(fresh.mapNotNull { (o, _) -> bitmagnetTorrent(o, clock()) }, last))
            if (last) {
                state.put(key, InstanceState.Mark(offset = 0, mark = newest ?: known, passMark = null))
                break
            }
            offset += items.size
            state.put(key, InstanceState.Mark(offset = offset, mark = known, passMark = newest))
        }
    }

    private fun magneticow(stopped: () -> Boolean): Sequence<Page> = sequence {
        val key = instance.base
        var mark = state.of(key)
        while (true) {
            if (stopped()) throw java.util.concurrent.CancellationException("import arrêté")
            val url = "${instance.base}/api/v0.1/torrents?epoch=${clock() / 1000}&orderBy=DISCOVERED_ON&ascending=true&limit=$PAGE" +
                (mark.lastValue?.let { "&lastOrderedValue=${enc(it)}&lastID=${mark.lastId}" } ?: "")
            val items = (Json.parseToJsonElement(get(url, null)) as? JsonArray ?: error("magneticow : réponse illisible")).mapNotNull { it as? JsonObject }
            val last = items.size < PAGE
            yield(Page(items.mapNotNull { magneticowTorrent(it, clock()) }, last))
            val end = items.lastOrNull()
            if (end != null) {
                mark = mark.copy(lastValue = text(end["discoveredOn"]), lastId = (end["id"] as? JsonPrimitive)?.longOrNull ?: mark.lastId)
                state.put(key, mark)
            }
            if (last) break
        }
    }

    companion object {
        const val PAGE = 100
        const val GAP_MS = 250L
        private val HASH = Regex("[0-9a-fA-F]{40}")

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

        private val order = buildJsonObject {
            put("field", "updated_at")
            put("descending", true)
        }

        /** The GraphQL call of one page (newest change first). */
        fun bitmagnetQuery(offset: Int): String = buildJsonObject {
            put(
                "query",
                "query(\$input: TorrentContentSearchQueryInput!) { torrentContent { search(input: \$input) { hasNextPage " +
                    "items { infoHash title contentType seeders leechers publishedAt updatedAt " +
                    "torrent { name size filesCount seeders leechers } } } } }",
            )
            put(
                "variables",
                buildJsonObject {
                    put(
                        "input",
                        buildJsonObject {
                            put("limit", PAGE)
                            put("offset", offset)
                            put("hasNextPage", true)
                            put("totalCount", false)
                            put("orderBy", buildJsonArray { add(order) })
                        },
                    )
                },
            )
        }.toString()

        private fun graphQlError(answer: JsonObject): String? =
            (answer["errors"] as? JsonArray)?.firstOrNull()?.let { (it as? JsonObject)?.let { e -> text(e["message"]) } ?: "erreur" }

        internal fun bitmagnetTorrent(o: JsonObject, now: Long): IndexedTorrent? {
            val hash = text(o["infoHash"])?.takeIf { HASH.matches(it) }?.lowercase() ?: return null
            val t = o.obj("torrent")
            val name = text(t?.get("name"))?.takeIf { it.isNotBlank() } ?: text(o["title"]) ?: return null
            val kind = text(o["contentType"])?.let { c -> ContentKind.entries.firstOrNull { it.name.equals(c, true) } } ?: Classifier.classify(name).kind
            return IndexedTorrent(
                hash, name, (t?.get("size") as? JsonPrimitive)?.longOrNull ?: 0L, (t?.get("filesCount") as? JsonPrimitive)?.intOrNull ?: 0,
                seen = now, kind = kind.name,
                seeds = int(o["seeders"]) ?: int(t?.get("seeders")), peers = int(o["leechers"]) ?: int(t?.get("leechers")),
                published = text(o["publishedAt"])?.let(::millis),
            )
        }

        internal fun magneticowTorrent(o: JsonObject, now: Long): IndexedTorrent? {
            val hash = text(o["infoHash"])?.takeIf { HASH.matches(it) }?.lowercase() ?: return null
            val name = text(o["name"])?.takeIf { it.isNotBlank() } ?: return null
            return IndexedTorrent(
                hash, name, (o["size"] as? JsonPrimitive)?.longOrNull ?: 0L, int(o["nFiles"]) ?: 0,
                seen = now, kind = Classifier.classify(name).kind.name,
                // magneticow gives the date it found the torrent, in seconds
                published = (o["discoveredOn"] as? JsonPrimitive)?.longOrNull?.let { it * 1000 },
            )
        }

        private fun JsonObject.obj(name: String) = this[name] as? JsonObject

        private fun int(e: JsonElement?) = (e as? JsonPrimitive)?.takeIf { it !is JsonNull }?.intOrNull

        private fun text(e: JsonElement?): String? = (e as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull

        private fun millis(s: String): Long? = runCatching { Instant.parse(s).toEpochMilli() }.getOrNull()
    }
}

/** RS-102: where the import of each instance stands (by its address). */
class InstanceState(private val file: File) {
    @Serializable
    data class Mark(
        /** bitmagnet: the next page of a pass under way (0: none). */
        val offset: Int = 0,
        /** bitmagnet: the newest change read by the last finished pass (null: never read to its end). */
        val mark: Long? = null,
        /** bitmagnet: the newest change of the pass under way. */
        val passMark: Long? = null,
        /** magneticow: the date and the id of the last torrent read. */
        val lastValue: String? = null,
        val lastId: Long = 0,
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val marks: MutableMap<String, Mark> = runCatching {
        json.decodeFromString<Map<String, Mark>>(file.readText()).toMutableMap()
    }.getOrDefault(mutableMapOf())

    @Synchronized fun of(key: String): Mark = marks[key] ?: Mark()

    @Synchronized fun put(key: String, mark: Mark) {
        marks[key] = mark
        write()
    }

    /** The instance's list removed from the index: its import starts again from the beginning. */
    @Synchronized fun forget(key: String) {
        if (marks.remove(key) != null) write()
    }

    private fun write() {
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
