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
 * reads a few bytes, a refused range count nothing. Once the count is reached, only an address with a
 * download in progress may finish it, never past the file's size, never after the date.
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
            ?.takeIf { reachable || it.anyNetwork } ?: return unknown()
        val f = File(share.path).takeIf { it.isFile } ?: return HttpResponse.text(410, "Le fichier n'est plus sur l'appareil")
        val address = req.remote.hostAddress.orEmpty()
        refusal(share.token, address)?.let { return it }
        return HttpResponse.ranged("application/octet-stream", f, req.headers["range"], share.name)
            .onSent { n -> sent(share.token, address, n) }
    }

    /** Why [address] may not download now (date passed, count reached without a download in progress), null when it may. */
    @Synchronized private fun refusal(token: String, address: String): HttpResponse? {
        val now = clock()
        val current = _list.value.firstOrNull { it.token == token }?.takeIf { now < it.expiresAt } ?: return unknown()
        val inProgress = (current.partial[address] ?: 0) > 0
        return if (current.maxDownloads != 0 && current.used >= current.maxDownloads && !inProgress) HttpResponse.text(410, "Nombre de téléchargements atteint") else null
    }

    /** [n] bytes of the file really left for [address]: counted, a download per file's worth. */
    private fun sent(token: String, address: String, n: Long) {
        val now = clock()
        val counted = mutableListOf<ShareDownload>()
        val share = synchronized(this) {
            val current = _list.value.firstOrNull { it.token == token } ?: return
            // an empty file: each request served is a download
            if (current.size == 0L && n == 0L) counted += ShareDownload(now, address)
            var carry = (current.partial[address] ?: 0) + n
            var used = current.used
            while (current.size > 0 && carry >= current.size) {
                if (current.maxDownloads != 0 && used >= current.maxDownloads) {
                    // the download in progress past the count is done: nothing more for this address
                    carry = 0
                    break
                }
                counted += ShareDownload(now, address)
                used++
                carry -= current.size
            }
            used = current.used + counted.size
            val partial = (current.partial - address).let { p -> if (carry > 0) p + (address to carry) else p }
                // the addresses with the most bytes in progress are kept; a crowd of scanners cannot grow the file
                .entries.sortedByDescending { it.value }.take(MAX_PARTIAL).associate { it.key to it.value }
            val next = current.copy(used = used, partial = partial, downloads = (current.downloads + counted).takeLast(MAX_LOG))
            save(_list.value.map { if (it.token == token) next else it })
            next
        }
        counted.forEach { d -> runCatching { onDownload(share, d) } }
    }

    private fun unknown() = HttpResponse.text(404, "Lien inconnu ou expiré")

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
