package fr.lillite.partage.bittorrent.web

import fr.lillite.partage.core.security.PrivateStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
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
    val downloads: List<ShareDownload> = emptyList(),
) {
    val used: Int get() = downloads.size

    fun open(now: Long): Boolean = now < expiresAt && (maxDownloads == 0 || used < maxDownloads)
}

/**
 * LE-35: the temporary links, kept sealed on the disk (a link is a key to a file). A link is a
 * random 128-bit token in the address « /s/<token> »; it works without signing in, until its date,
 * for its number of downloads, or until revoked. A download manager resumes with « Range »: an
 * address counts once when it starts (from the first byte, or from any byte when it never started),
 * then may resume its download, even after the count is reached, never after the date.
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
        val token = req.path.removePrefix(PREFIX)
        // an unknown, revoked or expired link: the same answer, so that nothing is learnt by trying
        val share = synchronized(this) { live().firstOrNull { it.token == token } }?.takeIf { reachable || it.anyNetwork } ?: return unknown()
        val f = File(share.path).takeIf { it.isFile } ?: return HttpResponse.text(410, "Le fichier n'est plus sur l'appareil")
        val range = req.headers["range"]
        return when (val o = count(token, req.remote.hostAddress.orEmpty(), range?.let { startOf(it) }?.let { it > 0 } == true)) {
            is Outcome.Refused -> o.answer

            is Outcome.Counted -> {
                runCatching { onDownload(share, o.download) }
                HttpResponse.ranged("application/octet-stream", f, range, share.name)
            }

            Outcome.Resumed -> HttpResponse.ranged("application/octet-stream", f, range, share.name)
        }
    }

    private sealed interface Outcome {
        data class Refused(val answer: HttpResponse) : Outcome

        data class Counted(val download: ShareDownload) : Outcome

        data object Resumed : Outcome
    }

    @Synchronized private fun count(token: String, address: String, resuming: Boolean): Outcome {
        val now = clock()
        val current = _list.value.firstOrNull { it.token == token }?.takeIf { now < it.expiresAt } ?: return Outcome.Refused(unknown())
        return when {
            // the rest of a download already counted
            resuming && current.downloads.any { it.address == address } -> Outcome.Resumed

            current.maxDownloads != 0 && current.used >= current.maxDownloads -> Outcome.Refused(HttpResponse.text(410, "Nombre de téléchargements atteint"))

            // a « Range » from an address that never started counts too: no download without a count
            else -> {
                val d = ShareDownload(now, address)
                save(_list.value.map { if (it.token == token) it.copy(downloads = (it.downloads + d).takeLast(MAX_LOG)) else it })
                Outcome.Counted(d)
            }
        }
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

        /** The first byte a « Range » asks, null when it is not a single plain range. */
        fun startOf(range: String): Long? = range.trim().takeIf { it.startsWith("bytes=") && ',' !in it }
            ?.removePrefix("bytes=")?.substringBefore('-')?.trim()?.let { if (it.isEmpty()) null else it.toLongOrNull() }
    }
}
