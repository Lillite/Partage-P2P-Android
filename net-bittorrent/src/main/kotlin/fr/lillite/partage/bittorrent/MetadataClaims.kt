package fr.lillite.partage.bittorrent

/**
 * The torrents in a session only for their file list (index, Flux, add screen), by id. Several readings
 * of one torrent may run at once: it stays claimed until the last one ends, whatever their order.
 */
internal class MetadataClaims {
    /** One reading, in the session [place]: two readings share a torrent only within one session. */
    class Reading(val place: Any) {
        /** It took its torrent out of the session: whoever reads the same one now has another copy. */
        internal var over = false
    }

    private val readings = HashMap<String, Set<Reading>>()

    /** True without the lock while nothing is read, which is most of the time (asked for every torrent, every second). */
    @Volatile var isEmpty: Boolean = true
        private set

    @Synchronized operator fun contains(id: String): Boolean = id in readings

    @Synchronized fun claim(id: String, reading: Reading) {
        readings[id] = readings[id].orEmpty() + reading
        isEmpty = false
    }

    /** Whether another reading uses the same torrent of the same session as [reading]. */
    @Synchronized fun shared(reading: Reading): Boolean =
        readings.values.any { all -> reading in all && all.any { it !== reading && !it.over && it.place === reading.place } }

    /** [reading] removed its torrent, hidden still while it goes: it counts no more as a user of a next copy. */
    @Synchronized fun end(reading: Reading) {
        reading.over = true
    }

    @Synchronized fun release(reading: Reading) = keep { it - reading }

    /** The torrents [ids] become real downloads: no reading hides them any more. */
    @Synchronized fun drop(ids: Collection<String>) {
        readings -= ids.toSet()
        isEmpty = readings.isEmpty()
    }

    private fun keep(left: (Set<Reading>) -> Set<Reading>) {
        val next = readings.mapValues { left(it.value) }.filterValues { it.isNotEmpty() }
        readings.clear()
        readings += next
        isEmpty = readings.isEmpty()
    }
}
