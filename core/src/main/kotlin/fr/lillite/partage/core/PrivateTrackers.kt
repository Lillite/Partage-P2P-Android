package fr.lillite.partage.core

import java.net.URI

/**
 * Private trackers (Idriss, 9 Dec. 2026): a torrent is private when it carries the « private »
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

    /** Host of a tracker address (http, https, udp, wss…), lower case, or null. */
    fun hostOf(url: String): String? = runCatching { URI(url.trim()).host }.getOrNull()
        ?.lowercase()?.trimEnd('.')?.removePrefix("www.")?.removeSurrounding("[", "]")?.takeIf { it.isNotEmpty() }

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
        val u = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        val query = u.rawQuery.orEmpty()
        if (query.split('&').any { p ->
                val k = p.substringBefore('=').lowercase()
                k in KEY_PARAMS && KEY_VALUE.matches(p.substringAfter('=', ""))
            }) return true
        return u.rawPath.orEmpty().split('/').any { KEY_SEGMENT.matches(it) }
    }

    /** This tracker belongs to a private site. */
    fun isPrivateTracker(url: String): Boolean {
        val host = hostOf(url) ?: return false
        return isKnownPrivateHost(host) || hasPersonalKey(url)
    }

    /** A torrent with this flag and these trackers is private: it talks to its own trackers only. */
    fun isPrivate(privateFlag: Boolean, trackers: Iterable<String>): Boolean =
        privateFlag || trackers.any(::isPrivateTracker)
}
