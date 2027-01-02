package fr.lillite.partage.search.seedbox

import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.search.Http
import fr.lillite.partage.search.I2pSites
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import kotlin.coroutines.resumeWithException
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

/**
 * Sending a torrent straight to the user's own seedbox (a remote torrent client), so that it
 * downloads there instead of on the phone. Pure Kotlin: no Android, for the future desktop version.
 *
 * Each client is reached through its official Web API (see the specification, « Envoi direct
 * vers une seedbox »). A .torrent is sent as it is (a private tracker's passkey stays intact);
 * a magnet is sent as a link.
 */
enum class SeedboxKind(val label: String, val example: String) {
    QBITTORRENT("qBittorrent", "https://ma-seedbox.example:8080"),
    TRANSMISSION("Transmission", "https://ma-seedbox.example:9091"),
    DELUGE("Deluge", "https://ma-seedbox.example:8112"),
    RTORRENT("rTorrent / ruTorrent", "https://ma-seedbox.example/RPC2"),
    FLOOD("Flood", "https://ma-seedbox.example:3000"),
    ARIA2("aria2", "http://192.168.1.10:6800/jsonrpc"),
    SYNOLOGY("Synology Download Station", "https://mon-nas.example:5001"),
    ;

    /** Clients that only ask for a secret (password or token), never a user name. */
    val secretOnly: Boolean get() = this == DELUGE || this == ARIA2

    /** Clients that keep a category, label or tag for a torrent. */
    val supportsLabel: Boolean get() = this != ARIA2 && this != SYNOLOGY
}

/** One seedbox the user saved. [secret] is the password, or a qBittorrent API key (qbt_…). */
data class SeedboxConfig(
    val id: String,
    val name: String,
    val kind: SeedboxKind,
    val url: String,
    val username: String = "",
    val secret: String = "",
    /** Defaults used for each send, changeable in « Options d'envoi ». */
    val defaults: SendOptions = SendOptions(),
    /** LE-44: the SHA-256 of the certificate the user trusted for this client (empty = the trust store only). */
    val certPin: String = "",
    /** LE-45: notify when a torrent of this client finishes (off by default, spaced polling). */
    val notifyFinished: Boolean = false,
)

/** Where and how the seedbox adds the torrent. Empty values = the seedbox's own defaults. */
data class SendOptions(
    val folder: String = "",
    /** qBittorrent category, Transmission label, Deluge label (Label plugin), ruTorrent label (custom1), Flood tag. */
    val label: String = "",
    val paused: Boolean = false,
    val sequential: Boolean = false,
)

/** What the seedbox said about itself, shown by « Tester la connexion » and used for the folder list. */
data class SeedboxInfo(
    val version: String,
    val defaultFolder: String,
    val folders: List<String> = emptyList(),
    val labels: List<String> = emptyList(),
)

sealed interface SendResult {
    data object Added : SendResult
    /** Added, but the label could not be set (Deluge without its Label plugin). */
    data object AddedWithoutLabel : SendResult
    /** Already on the seedbox: nothing changed there, shown as a success. */
    data object Duplicate : SendResult
}

/** A refusal the user can act on (wrong password, address, banned address…), in plain French. */
open class SeedboxException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** The password, the key or this phone's address refused: asking again by itself would only get the address blocked. */
class SeedboxRefused(message: String) : SeedboxException(message)

interface SeedboxClient {
    suspend fun test(): SeedboxInfo
    suspend fun sendTorrent(bytes: ByteArray, fileName: String, options: SendOptions): SendResult
    suspend fun sendMagnet(magnet: String, options: SendOptions): SendResult
}

object Seedboxes {
    fun client(config: SeedboxConfig, http0: OkHttpClient = defaultHttp): SeedboxClient {
        val base = baseUrl(config.url)
        // LE-44: a certificate trusted on the page « Clients distants » is trusted for sending too
        val http = if (config.certPin.isNotEmpty()) fr.lillite.partage.search.seedbox.remote.RemoteTls.pinned(http0, config.certPin) else http0
        return when (config.kind) {
            SeedboxKind.QBITTORRENT -> QbittorrentClient(config, base, http)
            SeedboxKind.TRANSMISSION -> TransmissionClient(config, base, http)
            SeedboxKind.DELUGE -> DelugeClient(config, base, http)
            SeedboxKind.RTORRENT -> RtorrentClient(config, base, http)
            SeedboxKind.FLOOD -> FloodClient(config, base, http)
            SeedboxKind.ARIA2 -> Aria2Client(config, base, http)
            SeedboxKind.SYNOLOGY -> SynologyClient(config, base, http)
        }
    }

    /**
     * The app's client (HTTPS anywhere, plain HTTP only on the local network, encrypted DNS fallback),
     * without the cookies of the sites opened in the app and without following redirections:
     * the credentials only go to the address the user typed.
     */
    val defaultHttp: OkHttpClient by lazy {
        Http.client.newBuilder().cookieJar(CookieJar.NO_COOKIES).followRedirects(false).followSslRedirects(false).build()
    }

    /** "ma-seedbox.example:8080/" → https://ma-seedbox.example:8080/ ; refuses what is not an address. */
    fun baseUrl(url: String): HttpUrl {
        // Without a scheme: plain http on the local network (a NAS, a PC), https anywhere else.
        val t = url.trim().let {
            if ("://" in it) it
            else if (fr.lillite.partage.core.LocalHosts.isLocalHost(it.substringBefore('/').substringBeforeLast(':').trim('[', ']'))) "http://$it"
            else "https://$it"
        }
        val u = t.toHttpUrlOrNull() ?: throw SeedboxException(Texts.get("search.seedbox.badUrl", url))
        if (!fr.lillite.partage.core.LocalHosts.allowedUrl(u.toString())) {
            throw SeedboxException(Texts.get("search.seedbox.plainHttp"))
        }
        return u
    }

    internal fun resolve(base: HttpUrl, path: String): HttpUrl {
        val b = base.newBuilder().query(null).fragment(null)
        val segs = base.pathSegments.filter { it.isNotEmpty() }.toMutableList()
        b.encodedPath("/")
        (segs + path.trim('/').split('/')).filter { it.isNotEmpty() }.forEach { b.addPathSegment(it) }
        return b.build()
    }

    internal suspend fun call(http: OkHttpClient, request: Request): Pair<Response, String> {
        val c = I2pSites.newCall(http, request)
        // « Annuler » stops the request on the network at once.
        val r = try {
            suspendCancellableCoroutine<Response> { cont ->
                cont.invokeOnCancellation { c.cancel() }
                c.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
                    override fun onResponse(call: Call, response: Response) = cont.resume(response) { _, resp, _ -> resp.close() }
                })
            }
        } catch (e: IOException) {
            // the cause is kept: a refused certificate (LE-44) is read from it
            throw SeedboxException(Texts.get("search.seedbox.unreachable", request.url.host, e.message ?: e.javaClass.simpleName), e)
        }
        return withContext(Dispatchers.IO) { r.use { resp ->
            if (resp.isRedirect) {
                throw SeedboxException(Texts.get("search.seedbox.redirect", resp.header("Location").orEmpty().take(80)))
            }
            val body = resp.body.source().let { src ->
                src.request(Http.MAX_BODY + 1)
                if (src.buffer.size > Http.MAX_BODY) throw SeedboxException(Texts.get("search.seedbox.tooBig"))
                src.buffer.readUtf8()
            }
            resp to body
        } }
    }

    const val TORRENT_MIME = "application/x-bittorrent"
}
