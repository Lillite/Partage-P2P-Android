package fr.lillite.partage.core

import java.net.URI

/**
 * Private trackers (maintainer's rule, 9 Dec. 2026): a torrent is private when it carries the « private »
 * flag OR when one of its trackers is a known private tracker, even without the flag. A private
 * torrent talks to its own tracker only: none of our features that find peers elsewhere
 * (trackers we add, DHT, PEX, local discovery, hole punching, WebTorrent, I2P, our index, the
 * directory, swarm merging, cross-seeding, eMule cross-downloading…) may touch it, or the user's
 * account on that tracker may be banned.
 *
 * Every such feature asks [isPrivate] before acting: it is the only rule, in one place.
 *
 * Known private trackers: the domains of [RESOURCE], made by core/outils/trackers-prives.py from
 * Prowlarr's private indexers (refreshed by the « Veille trackers privés » robot). A tracker of
 * an unknown private site is still recognised by the personal key (passkey) in its address,
 * which only trackers that keep accounts use.
 */
object PrivateTrackers {
    const val RESOURCE = "/fr/lillite/partage/core/trackers-prives.txt"

    /** Known private tracker domains, lower case, without « www. ». */
    val domains: Set<String> by lazy {
        PrivateTrackers::class.java.getResourceAsStream(RESOURCE)?.bufferedReader()?.useLines { lines ->
            lines.map { it.trim().lowercase() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toSet()
        } ?: emptySet()
    }

    /** Query keys private trackers use for the user's personal key. */
    private val KEY_PARAMS = setOf("passkey", "authkey", "torrent_pass", "pk", "pid", "apikey", "api_token", "secure", "uid", "auth")
    private val KEY_VALUE = Regex("[A-Za-z0-9_-]{16,}")
    /** A path part that is a personal key: long, with digits (a word such as « announce » is not). */
    private val KEY_SEGMENT = Regex("(?=.*\\d)[A-Za-z0-9_-]{24,}")

    /** scheme://[user@]host… : the host, for the addresses java.net.URI rejects (« _ », accents, spaces). */
    private val HOST = Regex("^[A-Za-z][A-Za-z0-9+.-]*://(?:[^@/?#]*@)?(\\[[^\\]]+]|[^:/?#\\s]+)")

    /**
     * Host of a tracker address (http, https, udp, wss…), lower case, or null. java.net.URI gives
     * no host for « tracker_1.site.org » or an IDN written as is: read by hand then.
     */
    fun hostOf(url: String): String? {
        val t = url.trim()
        val h = runCatching { URI(t).host }.getOrNull() ?: HOST.find(t)?.groupValues?.get(1)
        return h?.lowercase()?.trimEnd('.')?.removePrefix("www.")?.removeSurrounding("[", "]")?.takeIf { it.isNotEmpty() }
    }

    /** The host is a known private tracker, or a sub-domain of one. */
    fun isKnownPrivateHost(host: String): Boolean {
        var h = host.lowercase().trimEnd('.').removePrefix("www.")
        while (true) {
            if (h in domains) return true
            val dot = h.indexOf('.')
            if (dot < 0 || h.indexOf('.', dot + 1) < 0) return false
            h = h.substring(dot + 1)
        }
    }

    /** The address carries a personal key (passkey in the query or in the path). */
    fun hasPersonalKey(url: String): Boolean {
        val t = url.trim()
        val u = runCatching { URI(t) }.getOrNull()
        // an address java.net.URI rejects is cut by hand: path before « ? », query after
        val rest = t.substringAfter("://", t).substringBefore('#')
        val query = u?.rawQuery ?: rest.substringAfter('?', "")
        val path = u?.rawPath ?: rest.substringBefore('?').substringAfter('/', "")
        if (query.split('&').any { p ->
                val k = p.substringBefore('=').lowercase()
                k in KEY_PARAMS && KEY_VALUE.matches(p.substringAfter('=', ""))
            }) return true
        return path.split('/').any { KEY_SEGMENT.matches(it) }
    }

    /** This tracker belongs to a private site. */
    fun isPrivateTracker(url: String): Boolean {
        // without a host the address is not a tracker anyone can reach; its key still counts
        val host = hostOf(url) ?: return hasPersonalKey(url)
        return isKnownPrivateHost(host) || hasPersonalKey(url)
    }

    /** Trackers the app gives to the magnets it makes from a bare hash, so peers are found without DHT too. */
    val MADE_WITH = listOf(
        "udp://tracker.opentrackr.org:1337/announce",
        "udp://open.stealth.si:80/announce",
        "udp://tracker.torrent.eu.org:451/announce",
        "udp://exodus.desync.com:6969/announce",
        "udp://open.demonii.com:1337/announce",
    )

    /** This magnet was made by the app from a hash: its source did not give it. */
    fun madeHere(magnet: String): Boolean = (Links.parse(magnet) as? ParsedLink.Magnet)?.trackers?.toSet() == MADE_WITH.toSet()

    /** Links given by sites with an account (the latest [CLOSED_MAX]), word for word. */
    private val closed: MutableSet<String> = java.util.Collections.synchronizedSet(
        java.util.Collections.newSetFromMap(object : LinkedHashMap<String, Boolean>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) = size > CLOSED_MAX
        }),
    )
    private const val CLOSED_MAX = 20_000

    /**
     * A link given by a site with an account: the torrent added from that very link is private from the
     * start, before its file list says so; the same torrent taken from a public copy is not concerned. A
     * magnet is left as it is without any tracker (nothing but the DHT could find it) or on I2P.
     */
    fun keepClosed(link: String) {
        if (link.startsWith("magnet:", ignoreCase = true)) {
            val trackers = (Links.parse(link) as? ParsedLink.Magnet)?.trackers.orEmpty()
            if (trackers.isEmpty() || trackers.any { hostOf(it)?.endsWith(".i2p") == true }) return
        }
        closed += link.trim()
    }

    /** [link] was given by a site with an account ([keepClosed]). */
    fun isClosed(link: String): Boolean = link.trim() in closed

    /** A torrent with this flag and these trackers is private: it talks to its own trackers only. */
    fun isPrivate(privateFlag: Boolean, trackers: Iterable<String>): Boolean =
        privateFlag || trackers.any(::isPrivateTracker)
}
