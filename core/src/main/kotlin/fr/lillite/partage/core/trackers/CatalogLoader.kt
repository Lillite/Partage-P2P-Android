package fr.lillite.partage.core.trackers

import fr.lillite.partage.core.readUpTo
import java.io.File
import java.net.HttpURLConnection
import java.net.URI

/**
 * Gets the catalogue on the phone, in this order: the fresh cache; our robot's catalogue (and its
 * mirror); the public lists read directly (with their mirrors); the old cache; the catalogue
 * frozen in the app at build time. Never returns less than what it had: a list that suddenly
 * shrinks by half is ignored.
 */
class CatalogLoader(
    private val cacheFile: File,
    private val fetch: (String) -> ByteArray? = ::httpsGet,
    private val builtIn: () -> TrackerCatalog? = ::bundled,
    private val log: (String) -> Unit = {},
) {
    /** Refresh period: lists change daily, new trackers appear during the day. */
    var maxAgeMs: Long = 6 * 3_600_000L

    fun cached(): TrackerCatalog? = if (cacheFile.isFile) runCatching { TrackerCatalog.fromJson(cacheFile.readText()) }.getOrNull() else null

    fun isFresh(nowMs: Long = System.currentTimeMillis()): Boolean = cacheFile.isFile && nowMs - cacheFile.lastModified() < maxAgeMs

    /** The best catalogue available now; downloads only when the cache is older than [maxAgeMs]. */
    fun load(nowMs: Long = System.currentTimeMillis(), force: Boolean = false): TrackerCatalog {
        val cache = cached()
        if (!force && cache != null && isFresh(nowMs)) return cache
        val fresh = fromRobot() ?: fromLists(cache, nowMs / 1000)
        val base = cache ?: builtIn()
        if (fresh != null) {
            val before = base?.usable?.size ?: 0
            if (fresh.usable.size * 2 >= before || fresh.usable.size >= 200) {
                save(fresh)
                return fresh
            }
            log("Catalogue de trackers ignoré : ${fresh.usable.size} utilisables contre $before avant")
        }
        if (cache != null) { cacheFile.setLastModified(nowMs); return cache }
        return builtIn() ?: TrackerCatalog(origin = "vide")
    }

    private fun save(c: TrackerCatalog) {
        runCatching {
            cacheFile.parentFile?.mkdirs()
            val tmp = File(cacheFile.path + ".tmp")
            tmp.writeText(c.toJson())
            if (!tmp.renameTo(cacheFile)) { cacheFile.delete(); tmp.renameTo(cacheFile) }
        }.onFailure { log("Catalogue de trackers non enregistré : ${it.message}") }
    }

    private fun fromRobot(): TrackerCatalog? {
        for (url in TrackerSources.catalogue) {
            val bytes = runCatching { fetch(url) }.getOrNull() ?: continue
            val c = TrackerCatalog.fromJson(bytes.toString(Charsets.UTF_8)) ?: continue
            if (c.usable.size >= MIN_USABLE) return c
            log("Catalogue du robot trop court (${c.usable.size}) : $url")
        }
        return null
    }

    /** The public lists read directly; our tests are missing, so checked lists only are used. */
    private fun fromLists(previous: TrackerCatalog?, nowSec: Long): TrackerCatalog? {
        val lists = HashMap<String, List<String>>()
        val black = HashMap<String, List<TrackerLists.Listed>>()
        val status = ArrayList<SourceStatus>()
        for (s in TrackerSources.forPhones) {
            var done = false
            for (m in s.mirrors) {
                val bytes = runCatching { fetch(m) }.getOrNull() ?: continue
                val text = bytes.toString(Charsets.UTF_8)
                when (s.format) {
                    TrackerSources.Format.LINES -> lists[s.id] = TrackerLists.parseLines(text)
                    TrackerSources.Format.HTML -> lists[s.id] = TrackerLists.parseHtml(text)
                    TrackerSources.Format.BLACKLIST -> black[s.id] = TrackerLists.parseBlacklist(text, "liste noire de ${s.name}")
                }
                status += SourceStatus(s.id, true, (lists[s.id]?.size ?: black[s.id]?.size ?: 0), m)
                done = true
                break
            }
            if (!done) status += SourceStatus(s.id, false, error = "injoignable")
        }
        if (lists.isEmpty()) return null
        val c = CatalogBuilder.build(previous, lists, black, emptyMap(), status, nowSec, origin = "telephone")
        return c.takeIf { it.usable.size >= MIN_USABLE }
    }

    companion object {
        /** Fewer usable trackers than this means a broken download, not a real list. */
        const val MIN_USABLE = 15
        const val RESOURCE = "/fr/lillite/partage/core/trackers/catalogue.json"
        private const val USER_AGENT = "PartageP2P (listes de trackers publics)"

        /** The catalogue frozen in the app when it was built. */
        fun bundled(): TrackerCatalog? = CatalogLoader::class.java.getResourceAsStream(RESOURCE)?.use { s ->
            TrackerCatalog.fromJson(s.readUpTo(8 shl 20).toString(Charsets.UTF_8))
        }

        /**
         * HTTPS GET, 1 MB at most, 15 s timeouts. Redirections are followed only on the same site,
         * in HTTPS: a list never sends the app elsewhere.
         */
        fun httpsGet(url: String): ByteArray? = httpsGet(url, java.net.Proxy.NO_PROXY)

        /** [httpsGet] through [proxy] ([java.net.Proxy.NO_PROXY]: direct). */
        fun httpsGet(url: String, proxy: java.net.Proxy): ByteArray? = fetch(url, proxy).body

        /** Result of [fetch]: the body, or why there is none (shown by the catalogue robot). */
        class Fetched(val body: ByteArray?, val reason: String?)

        /** Result of [fetchMirrors]: the body and the mirror that gave it, or the last reason; [rounds] made (1 or 2). */
        class FromMirrors(val body: ByteArray?, val from: String?, val reason: String?, val rounds: Int)

        /**
         * Ticket 82: the first mirror of a list that answers. When at least one mirror failed for a
         * passing reason (any I/O error: time-out, connection refused or reset, DNS; or HTTP 5xx), all the
         * mirrors are asked once more after [pauseMs]: a slow site one day out of two no longer counts as
         * unreachable. A list whose mirrors only refused (HTTP 4xx, redirection to another site, too
         * large, outside HTTPS, any other error) is not asked again.
         */
        fun fetchMirrors(mirrors: List<String>, pauseMs: Long = 30_000, fetchOne: (String) -> Fetched = { fetch(it) }): FromMirrors {
            var reason: String? = null
            var round = 1
            while (true) {
                var passing = false
                for (m in mirrors) {
                    val (f, passingFailure) = tryMirror(m, fetchOne)
                    if (f.body != null) return FromMirrors(f.body, m, null, round)
                    passing = passing || passingFailure
                    reason = f.reason
                }
                if (!passing || round == 2) return FromMirrors(null, null, reason, round)
                Thread.sleep(pauseMs)
                round++
            }
        }

        /** One mirror: its answer (a failure as its reason) and whether that failure may be passing. */
        private fun tryMirror(m: String, fetchOne: (String) -> Fetched): Pair<Fetched, Boolean> {
            val r = runCatching { fetchOne(m) }
            val e = r.exceptionOrNull()
            if (e != null) return Fetched(null, "${e.javaClass.simpleName} : ${e.message}") to (e is java.io.IOException)
            val f = r.getOrThrow()
            if (f.body != null) return f to false
            val why = f.reason ?: "réponse refusée"
            return Fetched(null, why) to why.startsWith("HTTP 5")
        }

        /**
         * Same rules as [httpsGet], but says why a list gave nothing (HTTP code, redirection to
         * another site, size), so that a list that moved can be told from one that blocks robots.
         */
        fun fetch(url: String, proxy: java.net.Proxy = java.net.Proxy.NO_PROXY): Fetched {
            var target = URI(url)
            repeat(4) {
                when (val step = fetchOnce(target, proxy)) {
                    is URI -> target = step
                    else -> return step as Fetched
                }
            }
            return Fetched(null, "trop de redirections")
        }

        /** One request: the [Fetched] result, or the next [URI] for a redirection on the same site. */
        private fun fetchOnce(target: URI, proxy: java.net.Proxy): Any {
            if (target.scheme != "https") return Fetched(null, "adresse hors HTTPS ($target)")
            val c = fr.lillite.partage.core.net.NetGuard.open(target.toURL(), proxy)
            c.connectTimeout = 15_000
            c.readTimeout = 15_000
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", USER_AGENT)
            try {
                val code = c.responseCode
                return when {
                    code in 300..399 -> redirection(target, code, c.getHeaderField("Location"))
                    code != 200 -> Fetched(null, "HTTP $code${c.responseMessage?.let { " $it" } ?: ""}")
                    else -> readBody(c)
                }
            } finally {
                c.disconnect()
            }
        }

        /** A redirection: the next address on the same site, or why it is not followed. */
        private fun redirection(target: URI, code: Int, location: String?): Any {
            val next = location?.let { target.resolve(it) } ?: return Fetched(null, "HTTP $code sans adresse de redirection")
            return if (next.host.equals(target.host, true)) next else Fetched(null, "redirigée vers un autre site : $next")
        }

        /** The body of a 200 answer, refused above [TrackerLists.MAX_BYTES]. */
        private fun readBody(c: HttpURLConnection): Fetched {
            if (c.contentLengthLong > TrackerLists.MAX_BYTES) return Fetched(null, "trop grande (${c.contentLengthLong} octets)")
            val body = c.inputStream.use { it.readUpTo(TrackerLists.MAX_BYTES + 1) }
            return if (body.size > TrackerLists.MAX_BYTES) Fetched(null, "trop grande") else Fetched(body, null)
        }
    }
}
