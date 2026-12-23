package fr.lillite.partage.core

/**
 * RS-15, RS-16, RS-36: one file seen on BitTorrent and on eMule.
 *
 * A proof is a hash the two reports share: a multi-hash magnet (xt=urn:btih and xt=urn:ed2k, or
 * xt=urn:aich), or the AICH root of an ed2k link. Results that share one are one result, the
 * sources of each network added up (two swarms, not two readings of one). Without a proof, an
 * exactly equal size and a close name only earn a hint (RS-16), never a merge: the name proves
 * nothing. A private result (a site with an account, a private tracker) is never fused nor hinted.
 */
object SearchProofs {
    /** The swarm a network belongs to: eD2k servers and Kad are one eMule swarm. */
    fun swarm(network: NetworkId): NetworkId = if (network == NetworkId.BITTORRENT) NetworkId.BITTORRENT else NetworkId.ED2K

    /**
     * The keys of the hashes [hit] proves, besides its own id (empty for a private one). A result
     * without an id is kept apart as before: its source did not vouch for the link's hash.
     */
    fun proofKeys(hit: SearchHit): List<String> {
        if (hit.id == null) return emptyList()
        val link = hit.link
        val keys = when {
            link.startsWith("magnet:", ignoreCase = true) -> magnetProofs(hit.id, link)
            link.startsWith("ed2k://", ignoreCase = true) -> ed2kProofs(hit.id, link)
            else -> emptyList()
        } ?: return emptyList()
        val aich = hit.meta?.aich?.takeIf { hit.network != NetworkId.BITTORRENT }?.let(::aichKey)
        // a link giving only its own hash proves nothing more than the hit's id
        return (keys + listOfNotNull(aich)).distinct().filter { it != hit.id.key }
    }

    /** A magnet naming a private tracker: like a site with an account, never fused nor hinted. */
    fun privateMagnet(hit: SearchHit): Boolean = hit.link.startsWith("magnet:", ignoreCase = true) &&
        Links.parseMagnet(hit.link)?.let { PrivateTrackers.isPrivate(false, it.trackers) } == true

    /** A magnet's hashes; null when it names a private tracker or contradicts the result's id. */
    private fun magnetProofs(id: ContentId, link: String): List<String>? {
        val m = Links.parseMagnet(link) ?: return null
        // a link that contradicts the result's own id proves nothing
        val ok = !PrivateTrackers.isPrivate(false, m.trackers) && agrees(id, m.infoHash) && agrees(id, m.ed2k)
        return if (ok) listOfNotNull(m.infoHash?.key, m.ed2k?.key, m.aich?.let(::aichKey)) else null
    }

    /** An ed2k link's hash and AICH root; null when it contradicts the result's id. */
    private fun ed2kProofs(id: ContentId, link: String): List<String>? {
        val f = Links.parse(link) as? ParsedLink.Ed2kFile ?: return null
        return if (agrees(id, f.hash)) listOfNotNull(f.hash.key, f.aichRoot?.let(::aichKey)) else null
    }

    /** The link's hash of [link]'s kind is the result's own id, when the id is of that kind. */
    private fun agrees(id: ContentId?, link: ContentId?): Boolean =
        link == null || id == null || id::class != link::class || id == link

    private fun aichKey(root: String) = "aich:" + root.uppercase()

    /**
     * Sources of [list] by swarm: the best report of each network (catalogues describe one
     * swarm), then the swarms added up (RS-15). Empty when only one swarm is there.
     */
    fun bySwarm(list: List<SearchHit>, of: (SearchHit) -> Int): Map<NetworkId, Int> {
        val per = list.groupBy { swarm(it.network) }.mapValues { (_, l) -> l.maxOf(of) }
        return if (per.size > 1) per else emptyMap()
    }

    /** RS-36: [hit] as seen on one swarm only (its links, its sources), to download through that network. */
    fun onSwarm(hit: MergedHit, net: NetworkId): MergedHit {
        val mine = hit.links.filter { swarm(it.network) == net }
        if (mine.isEmpty()) return hit
        return hit.copy(
            links = mine,
            networks = mine.mapTo(linkedSetOf()) { it.network },
            sources = hit.sourcesBySwarm[net] ?: mine.maxOf { it.sources },
            completeSources = mine.maxOf { it.completeSources },
            sourcesBySwarm = emptyMap(),
        )
    }
}

/** RS-16: a result seen on one network only that may also be on the other (same size, close name), without proof. */
object CrossHints {
    /** RS-16: smaller files are too often equal in size by chance. */
    const val HINT_MIN_SIZE = 5L * 1024 * 1024

    /** RS-16: share of the words two names must have in common (Jaccard). */
    const val HINT_MIN_SIMILARITY = 0.5

    /** The words of a name that tell files apart (lower case, letters and digits, 2 characters or more). */
    fun words(name: String): Set<String> = name.substringBeforeLast('.').lowercase()
        .split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 2 }.toSet()

    /** RS-16: Jaccard similarity of two word sets, from 0 to 1. */
    fun similarity(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val common = a.count { it in b }
        return common.toDouble() / (a.size + b.size - common)
    }

    /**
     * RS-16: for each result seen on one swarm only, the other swarm's result of the same exact
     * size and a close name, if one is listed. [private]: keys never hinted; [words]: cached words.
     */
    fun hints(hits: List<MergedHit>, private: Set<String>, words: (MergedHit) -> Set<String>): Map<String, MaybeAlso> {
        // the swarm of each result seen on one swarm only, computed once
        val swarmOf = HashMap<String, NetworkId>()
        for (h in hits) {
            if (h.size < HINT_MIN_SIZE || h.key in private) continue
            val swarms = h.networks.mapTo(HashSet()) { SearchProofs.swarm(it) }
            if (swarms.size == 1) swarmOf[h.key] = swarms.first()
        }
        val bySize = hits.filter { it.key in swarmOf }.groupBy { it.size }
        val out = HashMap<String, MaybeAlso>()
        for ((_, same) in bySize) {
            if (same.size < 2) continue
            for (h in same) {
                val mine = swarmOf.getValue(h.key)
                val other = same.asSequence().filter { swarmOf.getValue(it.key) != mine }
                    .map { it to similarity(words(h), words(it)) }
                    .filter { it.second >= HINT_MIN_SIMILARITY }
                    .maxByOrNull { it.second }?.first ?: continue
                out[h.key] = MaybeAlso(other.key, swarmOf.getValue(other.key))
            }
        }
        return out
    }
}

/** RS-16: the result of the other network that may be the same file (same size, close name). */
data class MaybeAlso(val key: String, val network: NetworkId)
