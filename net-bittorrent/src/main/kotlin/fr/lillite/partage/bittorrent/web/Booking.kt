package fr.lillite.partage.bittorrent.web

/** LE-35: what a request for a link may be sent. */
internal sealed interface Booking {
    class Refused(val answer: HttpResponse) : Booking

    /** [bytes] may leave; [share] is the link with them already spent (written before they leave). */
    class Granted(val bytes: Long, val share: WebShare? = null) : Booking
}

internal fun shareUnknown() = HttpResponse.text(404, "Lien inconnu ou expiré")

internal fun shareFull() = HttpResponse.text(410, "Nombre de téléchargements atteint")

/**
 * LE-35: the bytes a limited link may ever send, to everyone together: its number of downloads
 * times the file's size, plus a margin for resumes that send some bytes again (a socket accepts
 * bytes the client may never receive). The margin is always less than one file: never a whole
 * extra copy.
 */
internal fun WebShare.budget(): Long =
    if (size == 0L) 0 else maxDownloads * size + minOf(size - 1, maxOf(WebShares.MARGIN_MIN, size / WebShares.MARGIN_PART))

/** For a link saved before the budget existed: what already left, at the least. */
internal fun WebShare.withSpentKnown(): WebShare =
    if (maxDownloads == 0 || spent > 0) this else copy(spent = minOf(budget(), used * size + partial.values.sum()))

/** The link still serves: before its date (checked by the caller), its number not reached, and bytes left to send. */
internal fun WebShare.hasRoom(): Boolean = when {
    maxDownloads == 0 -> true
    size == 0L -> used < maxDownloads
    else -> used < maxDownloads && spent < budget()
}

/**
 * LE-35: books what an answer of [length] bytes may send. A limited link spends its budget before
 * the bytes leave, so that neither simultaneous requests, nor a crash, nor a restart can give more;
 * whoever asks, a preview that reads a few bytes spends only those, and holds nothing.
 */
internal fun book(share: WebShare, length: Long): Booking = when {
    !share.hasRoom() -> Booking.Refused(shareFull())

    share.maxDownloads == 0 -> Booking.Granted(length)

    // an empty file: each request served is a download, counted before it is sent
    share.size == 0L -> Booking.Granted(0, share.copy(used = share.used + 1))

    else -> minOf(length, share.budget() - share.spent).let { Booking.Granted(it, share.copy(spent = share.spent + it)) }
}

/**
 * LE-35: [share] after an answer that booked [booked] bytes really sent [n] of them to [address]:
 * the rest given back to the budget, and the downloads made whole counted, one each time that
 * address has received as many bytes as the file holds.
 */
internal fun countSent(share: WebShare, address: String, n: Long, booked: Long, now: Long): Pair<WebShare, List<ShareDownload>> {
    val limited = share.maxDownloads != 0
    val counted = mutableListOf<ShareDownload>()
    // an empty file: each answer is a download (a limited link counted it when booked)
    if (share.size == 0L) counted += ShareDownload(now, address)
    var carry = (share.partial[address] ?: 0) + n
    while (share.size > 0 && carry >= share.size) {
        // the count never goes past the number asked, even with the margin's bytes
        if (limited && share.used + counted.size >= share.maxDownloads) {
            carry = 0
            break
        }
        counted += ShareDownload(now, address)
        carry -= share.size
    }
    // the addresses with the most bytes received are kept: only the count shown is at stake, the budget holds the limit
    val partial = (share.partial - address).let { p -> if (carry > 0) p + (address to carry) else p }
        .entries.sortedByDescending { it.value }.take(WebShares.MAX_PARTIAL).associate { it.key to it.value }
    val spent = if (limited) share.spent - (booked - n).coerceAtLeast(0) else share.spent
    val used = if (limited && share.size == 0L) share.used else share.used + counted.size
    val next = share.copy(used = used, partial = partial, spent = spent, downloads = (share.downloads + counted).takeLast(WebShares.MAX_LOG))
    return next to counted
}
