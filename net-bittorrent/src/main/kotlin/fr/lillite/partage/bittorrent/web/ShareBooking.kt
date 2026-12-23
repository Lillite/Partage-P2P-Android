package fr.lillite.partage.bittorrent.web

/** LE-35: what a request for a limited link may be sent. */
internal sealed interface Booking {
    class Refused(val answer: HttpResponse) : Booking

    class Granted(val bytes: Long) : Booking
}

internal fun shareUnknown() = HttpResponse.text(404, "Lien inconnu ou expiré")

internal fun shareFull() = HttpResponse.text(410, "Nombre de téléchargements atteint")

/**
 * LE-35: the bytes booked for answers still being sent, by link then address. A limited link is a
 * number of places: an address that has started a download holds one until that download is whole,
 * and is never sent more than it still lacks, whatever it asks and however many requests at once.
 * Kept in memory only, as the answers being sent. Callers hold the [WebShares] lock.
 */
internal class ShareFlight {
    private val flight = HashMap<String, HashMap<String, Long>>()

    /**
     * What [address] may still be sent of a limited link: the rest of its download in progress, a
     * whole file when a place is free, null when there is none.
     */
    fun room(share: WebShare, address: String): Long? {
        val booked = flight[share.token].orEmpty()
        val p = share.partial[address] ?: 0
        val b = booked[address] ?: 0
        if (p > 0 || b > 0) return share.size - p - b
        val holders = (share.partial.keys + booked.keys).size
        val free = share.used + holders < share.maxDownloads && holders < WebShares.MAX_PARTIAL
        return if (free) share.size else null
    }

    /** Books what an answer of [length] bytes may send to [address]. */
    fun book(share: WebShare, address: String, length: Long): Booking {
        val unlimited = share.maxDownloads == 0
        val room = if (unlimited || share.size == 0L) null else room(share, address)
        return when {
            unlimited -> Booking.Granted(length)

            // an empty file: each request served is a download, while some are left
            share.size == 0L -> if (share.used >= share.maxDownloads) Booking.Refused(shareFull()) else Booking.Granted(length)

            room == null -> Booking.Refused(shareFull())

            room <= 0 -> Booking.Refused(HttpResponse.text(429, "Le reste de ce téléchargement est déjà en cours d'envoi"))

            else -> minOf(length, room).let { bytes ->
                flight.getOrPut(share.token) { HashMap() }.merge(address, bytes, Long::plus)
                Booking.Granted(bytes)
            }
        }
    }

    /** The answer that booked [bytes] for [address] is done (sent whole or cut). */
    fun release(token: String, address: String, bytes: Long) {
        val m = flight[token] ?: return
        m.merge(address, -bytes, Long::plus)
        if ((m[address] ?: 0) <= 0) m -= address
        if (m.isEmpty()) flight -= token
    }
}

/**
 * LE-35: [share] after [n] more bytes of it really left for [address], and the downloads that made
 * whole: one each time that address has received as many bytes as the file holds.
 */
internal fun countSent(share: WebShare, address: String, n: Long, now: Long): Pair<WebShare, List<ShareDownload>> {
    val limited = share.maxDownloads != 0
    val counted = mutableListOf<ShareDownload>()
    val left = !limited || share.used < share.maxDownloads
    // an empty file: each request served is a download
    if (share.size == 0L && n == 0L && left) counted += ShareDownload(now, address)
    var carry = (share.partial[address] ?: 0) + n
    while (share.size > 0 && carry >= share.size) {
        // past the count (a booking makes that impossible, kept as a last fence): nothing more for this address
        if (limited && share.used + counted.size >= share.maxDownloads) {
            carry = 0
            break
        }
        counted += ShareDownload(now, address)
        carry -= share.size
    }
    val partial = (share.partial - address).let { p -> if (carry > 0) p + (address to carry) else p }
        // a limited link never holds more than MAX_PARTIAL places (see ShareFlight.room); for a link
        // without limit only the count is at stake: the addresses with the most bytes in progress are kept
        .entries.sortedByDescending { it.value }.take(WebShares.MAX_PARTIAL).associate { it.key to it.value }
    val next = share.copy(used = share.used + counted.size, partial = partial, downloads = (share.downloads + counted).takeLast(WebShares.MAX_LOG))
    return next to counted
}
