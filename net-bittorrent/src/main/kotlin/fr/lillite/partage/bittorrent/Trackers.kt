package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.readUpTo
import java.io.File
import java.net.HttpURLConnection
import java.net.URI

/**
 * Tracker address checks and the user's own list ([BtSettings.fallbackTrackersUrl]).
 * The public trackers themselves come from the daily catalogue ([PublicTrackers]); [builtIn] and
 * [builtInWebTorrent] are the lists earlier versions added, kept to recognise them on a torrent
 * that turned out private. Never added to private torrents: their tracker must stay the only one.
 */
object Trackers {
    val builtIn = listOf(
        "udp://tracker.opentrackr.org:1337/announce",
        "udp://open.demonii.com:1337/announce",
        "udp://open.stealth.si:80/announce",
        "udp://tracker.torrent.eu.org:451/announce",
        "udp://exodus.desync.com:6969/announce",
        "udp://explodie.org:6969/announce",
        "udp://tracker.dler.org:6969/announce",
        "udp://tracker.openbittorrent.com:6969/announce",
        "https://tracker.opentrackr.org:443/announce",
    )

    /**
     * Public WebTorrent trackers (WebSocket): they introduce us to the peers of browser swarms.
     * They only answer announces; they cannot be searched.
     */
    val builtInWebTorrent = listOf(
        "wss://tracker.openwebtorrent.com:443/announce",
        "wss://tracker.webtorrent.dev:443/announce",
        "wss://open.ftorrent.com:443/announce",
        "wss://tracker.files.fm:7073/announce",
    )

    /** Community-maintained list of the WebTorrent trackers that currently answer (checked daily). */
    const val WEBTORRENT_LIST_URL = "https://raw.githubusercontent.com/ngosang/trackerslist/master/trackers_all_ws.txt"

    /** Community-maintained list of trackers that currently answer. */
    const val LIST_URL = "https://raw.githubusercontent.com/ngosang/trackerslist/master/trackers_best.txt"

    fun sanitize(lines: Sequence<String>): List<String> = lines
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .filter { valid(it) }
        .distinct()
        .take(5_000)
        .toList()

    fun valid(url: String): Boolean = try {
        val u = URI(url)
        // UDP has no default port; http, https and wss do (80, 443, 443): « https://host/announce » is valid
        (u.scheme == "udp" || u.scheme == "https" || u.scheme == "http" || u.scheme == "wss") &&
            !u.host.isNullOrBlank() && (u.port in 1..65535 || (u.scheme != "udp" && u.port == -1)) && url.length < 300
    } catch (_: Exception) {
        false
    }

    /** Refreshes [cache] at most once a day; returns the best list available. */
    fun load(cache: File, url: String = LIST_URL, builtInList: List<String> = builtIn, minimum: Int = 5, proxy: java.net.Proxy? = java.net.Proxy.NO_PROXY): List<String> {
        val fresh = cache.isFile && System.currentTimeMillis() - cache.lastModified() < 24 * 3600_000L
        // proxy null: the BitTorrent proxy cannot carry it, nothing is downloaded (the cache is used)
        if (!fresh && proxy != null) runCatching {
            require(url.startsWith("https://")) { "HTTPS obligatoire" }
            val c = URI(url).toURL().openConnection(proxy) as HttpURLConnection
            c.connectTimeout = 10_000
            c.readTimeout = 10_000
            c.instanceFollowRedirects = false
            try {
                if (c.responseCode == 200) {
                    val text = c.inputStream.use { it.readUpTo(1024 * 1024) }.toString(Charsets.UTF_8)
                    val list = sanitize(text.lineSequence())
                    if (list.size >= minimum) {
                        val tmp = File(cache.path + ".tmp")
                        tmp.writeText(list.joinToString("\n"))
                        tmp.renameTo(cache)
                    }
                }
            } finally {
                c.disconnect()
            }
        }
        val cached = if (cache.isFile) sanitize(cache.readLines().asSequence()) else emptyList()
        return (cached + builtInList).distinct()
    }
}
