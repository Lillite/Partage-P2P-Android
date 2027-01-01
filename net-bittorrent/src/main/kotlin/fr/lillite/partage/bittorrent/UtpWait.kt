package fr.lillite.partage.bittorrent

/**
 * OPT-21: how long a peer has to answer over µTP before TCP is tried.
 *
 * Many peers only take TCP: each costs this wait before it sends anything. The set value
 * ([BtSettings.UTP_CONNECT_MS]) suits any line; on one whose round trips are known, from the DHT
 * nodes asked every two seconds, a peer that has not answered after several of them will not.
 * A value chosen by the user is never changed.
 */
internal object UtpWait {
    const val SHORTEST_MS = 600
    private const val MIN_ANSWERS = 3
    private const val STEP_MS = 100

    fun slowTrip(trips: List<Int>): Int = trips.sorted()[trips.size * 3 / 4]

    /** The wait for a line with these round [trips] (ms), or null for the [set] one; [now]: the one in force, kept when it is close. */
    fun of(trips: List<Int>, set: Int, now: Int?): Int? {
        if (set != BtSettings.UTP_CONNECT_MS) return null
        // nobody answers any more (DHT turned off, another network): nothing is known of the line
        if (trips.isEmpty()) return null
        if (trips.size < MIN_ANSWERS) return now
        // three nodes in four answer within this: peers are as far away as they are
        val slow = slowTrip(trips)
        val wait = ((300 + slow * 3) / STEP_MS * STEP_MS).coerceIn(SHORTEST_MS, set)
        return if (now != null && kotlin.math.abs(now - wait) <= STEP_MS) now else wait
    }
}
