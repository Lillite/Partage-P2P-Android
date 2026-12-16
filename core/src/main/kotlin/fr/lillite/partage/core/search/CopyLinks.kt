package fr.lillite.partage.core.search

import fr.lillite.partage.core.ContentId
import fr.lillite.partage.core.Links
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.PrivateTrackers
import fr.lillite.partage.core.SearchHit
import java.net.URLEncoder

/**
 * RS-88: a result seen on several sites (same info-hash or same eD2k hash) is downloaded with
 * what every copy brings, not with the best link alone: the trackers (tr), peers (x.pe) and web
 * seeds (ws) of the other magnets, the sources of the other ed2k links.
 *
 * Private torrents: nothing is mixed as soon as one copy is not known to be public ([isPublic]:
 * a public site, the DHT index, the directory) or carries a private tracker; the best link is
 * then used as it is.
 */
object CopyLinks {
    /** Most trackers, peers and web seeds added from the other copies (each kind). */
    const val MAX_ADDED = 100

    fun merge(best: SearchHit, copies: List<SearchHit>, isPublic: (SearchHit) -> Boolean): String = when (val id = best.id) {
        is ContentId.BtInfoHash -> mergeMagnets(best, copies.filter { it.id == id && it.network == NetworkId.BITTORRENT }, isPublic)
        is ContentId.Ed2kHash -> mergeEd2k(best, copies.filter { it.id == id && it.network == NetworkId.ED2K })
        else -> best.link
    }

    private fun mergeMagnets(best: SearchHit, same: List<SearchHit>, isPublic: (SearchHit) -> Boolean): String {
        val link = best.link
        if (!link.startsWith("magnet:?", ignoreCase = true)) return link
        if ((same + best).any { !isPublic(it) || privateMagnet(it.link) }) return link
        val have = params(link).toSet()
        val added = LinkedHashMap<String, MutableList<String>>()
        for (c in same) {
            if (c.link != link && c.link.startsWith("magnet:?", ignoreCase = true)) addParams(c.link, have, added)
        }
        if (added.values.all { it.isEmpty() }) return link
        return link + added.entries.joinToString("") { (k, vs) -> vs.joinToString("") { "&$k=" + URLEncoder.encode(it, "UTF-8") } }
    }

    /** The trackers, peers and web seeds of [copy] that [have] lacks, into [added] (at most [MAX_ADDED] of each). */
    private fun addParams(copy: String, have: Set<Pair<String, String>>, added: MutableMap<String, MutableList<String>>) {
        for ((k, v) in params(copy)) {
            val kind = kindOf(k) ?: continue
            val list = added.getOrPut(kind) { ArrayList() }
            if (list.size < MAX_ADDED && (kind to v) !in have && v !in list) list += v
        }
    }

    private fun kindOf(key: String): String? = when {
        key.startsWith("tr") -> "tr"
        key == "x.pe" || key == "ws" -> key
        else -> null
    }

    /** A copy whose magnet names a private tracker (the copy is never mixed with the others). */
    private fun privateMagnet(link: String): Boolean =
        link.startsWith("magnet:?", ignoreCase = true) && PrivateTrackers.isPrivate(false, params(link).filter { it.first.startsWith("tr") }.map { it.second })

    /** Magnet parameters, decoded, keys lower case (« tr.1 » read as a tracker too). */
    private fun params(link: String): List<Pair<String, String>> = link.substringAfter('?').split('&').mapNotNull {
        val k = it.substringBefore('=', "").lowercase()
        if (k.isEmpty()) null else k to (runCatching { java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8") }.getOrNull() ?: return@mapNotNull null)
    }

    /** ed2k://|file|…|/ : the sources (|sources,ip:port,…|) of every copy are added to the best link. */
    private fun mergeEd2k(best: SearchHit, same: List<SearchHit>): String {
        val link = best.link
        if (!link.startsWith("ed2k://", ignoreCase = true) || Links.parse(link) == null) return link
        val have = sourcesOf(link).toSet()
        val more = same.asSequence().filter { it.link != link }.flatMap { sourcesOf(it.link) }.filter { it !in have }.distinct().take(MAX_ADDED).toList()
        if (more.isEmpty()) return link
        return link.trimEnd('/').removeSuffix("|") + "|/|sources," + more.joinToString(",") + "|/"
    }

    private val SOURCE = Regex("""^(\d{1,3}(\.\d{1,3}){3}):(\d{1,5})$""")

    private fun sourcesOf(link: String): List<String> = Regex("""\|sources,([^|]*)\|""").findAll(link)
        .flatMap { it.groupValues[1].split(',') }.map { it.trim() }.filter { SOURCE.matches(it) }.toList()
}
