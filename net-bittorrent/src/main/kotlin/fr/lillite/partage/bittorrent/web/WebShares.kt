package fr.lillite.partage.bittorrent.web

import fr.lillite.partage.core.security.PrivateStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** LE-35: one download of a shared file (counted when it starts at the first byte). */
@Serializable
data class ShareDownload(val at: Long, val address: String)

/**
 * LE-35: a temporary web link to a finished file. [maxDownloads] 0 = no limit. [anyNetwork] lets
 * an address outside the allowed networks (LE-6) fetch this link, and only this link.
 */
@Serializable
data class WebShare(
    val token: String,
    val path: String,
    val name: String,
    val size: Long,
    val createdAt: Long,
    val expiresAt: Long,
    val maxDownloads: Int = 0,
    val anyNetwork: Boolean = false,
    /** The torrent the file belongs to, to show the link beside it (empty when made from elsewhere). */
    val torrentId: String = "",
    /** The last downloads counted ([WebShares.MAX_LOG] at most), for the log. */
    val downloads: List<ShareDownload> = emptyList(),
    /** Downloads counted: one each time an address has been sent as many bytes as the file holds. */
    val used: Int = 0,
    /** Bytes sent to each address that do not make a whole download yet (a download in progress). */
    val partial: Map<String, Long> = emptyMap(),
) {
    fun open(now: Long): Boolean = now < expiresAt && (maxDownloads == 0 || used < maxDownloads)
}

/**
 * LE-35: the temporary links, kept sealed on the disk (a link is a key to a file). A link is a
 * random 128-bit token in the address « /s/<token> »; it works without signing in, until its date,
 * for its number of downloads, or until revoked. What counts is what really leaves the phone: each
 * time an address has been sent as many bytes as the file holds, one download is counted, however
 * the bytes were asked (whole, by « Range », in pieces, cut and resumed). A HEAD, a link preview that
 * reads a few bytes, a refused range count nothing. A limited link is a number of places: an address
 * that has started a download holds one until that download is whole, and is never sent more than
 * what it still lacks (several requests at once share that rest, the bytes in flight are booked
 * before they leave). A new address gets a place only while one is free, so that neither parallel
 * requests nor a one-byte start can yield more whole copies than the count. A started download keeps
 * its place until the link's date. Never anything after the date.
 */
class WebShares(
    private val file: File,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Each counted download, for the app's log. */
    private val onDownload: (WebShare, ShareDownload) -> Unit = { _, _ -> },
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val random = SecureRandom()
    private val _list = MutableStateFlow(load())

    /** Bytes booked for answers still being sent (memory only: lost with the app, as those answers). */
    private val flight = ShareFlight()

    /** The links still open, newest first. */
    val list: StateFlow<List<WebShare>> = _list

    /** A link that an address outside the allowed networks may fetch is open: the server must accept it. */
    fun openToAll(): Boolean = live().any { it.anyNetwork }

    @Synchronized fun create(target: File, name: String, durationMs: Long, maxDownloads: Int, anyNetwork: Boolean, torrentId: String = ""): WebShare {
        require(target.isFile) { "Fichier introuvable" }
        require(durationMs in MIN_DURATION_MS..MAX_DURATION_MS) { "Durée de 1 minute à 1 an" }
        require(maxDownloads in 0..MAX_DOWNLOADS) { "Nombre de téléchargements de 0 (sans limite) à $MAX_DOWNLOADS" }
        val bytes = ByteArray(TOKEN_BYTES).also(random::nextBytes)
        val now = clock()
        val share = WebShare(
            token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes),
            path = target.absolutePath, name = name.ifBlank { target.name }, size = target.length(),
            createdAt = now, expiresAt = now + durationMs, maxDownloads = maxDownloads, anyNetwork = anyNetwork, torrentId = torrentId,
        )
        save(listOf(share) + live())
        return share
    }

    @Synchronized fun revoke(token: String): Boolean {
        val before = _list.value
        save(before.filter { it.token != token })
        return before.any { it.token == token }
    }

    /** The answer to « GET /s/<token> »; [reachable]: the caller is inside the allowed networks (LE-6). */
    fun serve(req: HttpRequest, reachable: Boolean): HttpResponse {
        val asked = req.path.removePrefix(PREFIX).toByteArray()
        // an unknown, revoked or expired link: the same answer, so that nothing is learnt by trying
        val share = synchronized(this) { live().firstOrNull { MessageDigest.isEqual(it.token.toByteArray(), asked) } }
            ?.takeIf { reachable || it.anyNetwork }
        val f = share?.let { File(it.path) }
        val address = req.remote.hostAddress.orEmpty()
        val answer = when {
            share == null || f == null -> return shareUnknown()

            !f.isFile -> return HttpResponse.text(410, "Le fichier n'est plus sur l'appareil")

            // the count goes by the size the link was made for: a file that changed is another file
            f.length() != share.size -> return HttpResponse.text(410, "Le fichier a changé depuis la création du lien")

            else -> HttpResponse.ranged("application/octet-stream", f, req.headers["range"], share.name)
        }
        // a HEAD and a refused range send no byte of the file: nothing to book or count
        val dry = req.method == "HEAD" || answer.file == null
        return when (val b = book(share.token, address, answer.fileLength(), dry)) {
            is Booking.Refused -> b.answer
            is Booking.Granted -> if (dry) answer else answer.limited(b.bytes).onSent { n -> sent(share.token, address, n, b.bytes) }
        }
    }

    /** Books what may be sent to [address] now; [dry]: only whether it may (nothing will be sent). */
    @Synchronized private fun book(token: String, address: String, length: Long, dry: Boolean): Booking {
        val current = _list.value.firstOrNull { it.token == token }?.takeIf { clock() < it.expiresAt } ?: return Booking.Refused(shareUnknown())
        if (!dry) return flight.book(current, address, length)
        val closed = current.maxDownloads != 0 && current.size > 0 && flight.room(current, address) == null
        return if (closed) Booking.Refused(shareFull()) else Booking.Granted(0)
    }

    /** [n] of the [booked] bytes really left for [address]: counted, a download per file's worth. */
    private fun sent(token: String, address: String, n: Long, booked: Long) {
        val (share, counted) = synchronized(this) {
            flight.release(token, address, booked)
            val current = _list.value.firstOrNull { it.token == token } ?: return
            val (next, counted) = countSent(current, address, n, clock())
            val list = _list.value.map { if (it.token == token) next else it }
            // written when a download is counted or a place taken or freed, not at each piece sent
            if (next.used != current.used || next.partial.keys != current.partial.keys) save(list) else _list.value = list
            next to counted
        }
        counted.forEach { d -> runCatching { onDownload(share, d) } }
    }

    // a link used up stays listed (and resumable) until its date
    private fun live(): List<WebShare> = _list.value.filter { clock() < it.expiresAt }

    private fun load(): List<WebShare> = runCatching {
        PrivateStore.readText(file)?.let { json.decodeFromString(ListSerializer(WebShare.serializer()), it) }
    }.getOrNull().orEmpty()

    private fun save(list: List<WebShare>) {
        val kept = list.filter { clock() < it.expiresAt }
        _list.value = kept
        file.parentFile?.mkdirs()
        PrivateStore.writeText(file, json.encodeToString(ListSerializer(WebShare.serializer()), kept))
    }

    companion object {
        const val PREFIX = "/s/"
        const val TOKEN_BYTES = 16
        const val MIN_DURATION_MS = 60_000L
        const val MAX_DURATION_MS = 366L * 24 * 3_600_000
        const val MAX_DOWNLOADS = 1_000
        const val MAX_LOG = 50
        const val MAX_PARTIAL = 64
    }
}
