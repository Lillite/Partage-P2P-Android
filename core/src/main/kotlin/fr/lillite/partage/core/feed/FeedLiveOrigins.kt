package fr.lillite.partage.core.feed

import fr.lillite.partage.core.FeedOrigin

/**
 * FX-27: a live origin that an update brings is turned on by itself when the user already reads
 * the same network « En direct ». The eD2k servers origin (RS-75, PR 210) came after the others: a
 * user who had turned Kad on never saw the new switch, and the servers, which bring most of the
 * eMule files, stayed out of the Flux. A choice the user made stays: an origin known before is
 * never turned on again, and nothing is turned on for a user who reads no origin of that network.
 */
object FeedLiveOrigins {
    /** Origins every saved file knew before [FeedSettings.liveOriginsKnown] existed: all but the servers (fixed: a later origin is new to it). */
    val BEFORE_KNOWN: Set<String> = setOf("DHT", "KAD", "SITES", "ACCOUNTS", "PEERTUBE", "ARCHIVE")

    /**
     * Origins of one network: Kad and the eD2k servers, both eMule. The DHT and the sites are
     * different sources even when they all list torrents: none of them turns another on.
     */
    fun sameNetwork(a: FeedOrigin, b: FeedOrigin): Boolean = a == b || (emule(a) && emule(b))

    /** [o] is turned on « En direct » in [s]. */
    fun isOn(s: FeedSettings, o: FeedOrigin): Boolean = o.name in s.liveOrigins

    private fun emule(o: FeedOrigin) = o == FeedOrigin.KAD || o == FeedOrigin.ED2K

    /** [s] with every origin it did not know yet: turned on beside an origin of its network that is on, then known. */
    fun adopt(s: FeedSettings, now: Long): FeedSettings {
        val known = s.liveOriginsKnown ?: BEFORE_KNOWN
        val all = FeedOrigin.entries.map { it.name }.toSet()
        if (known.containsAll(all) && s.liveOriginsKnown != null) return s
        val on = FeedOrigin.entries.filter { it.name in s.liveOrigins }
        val added = FeedOrigin.entries.filter { o -> o.name !in known && o.name !in s.liveOrigins && on.any { sameNetwork(it, o) } }
            .map { it.name }
        return s.copy(
            liveOrigins = s.liveOrigins + added,
            liveSince = s.liveSince + added.associateWith { now },
            liveOriginsKnown = known + all,
        )
    }
}
