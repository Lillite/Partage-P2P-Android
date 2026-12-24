package fr.lillite.partage.player

import fr.lillite.partage.core.media.OpenSubtitles
import fr.lillite.partage.search.Http
import fr.lillite.partage.search.media.MediaKeys
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * LG-16: the user's own OpenSubtitles key and account, sealed with the media database keys
 * (never in the settings, never in a log), and the API reached through the app's HTTP client:
 * its VPN cut-off applies (LG-20), so nothing leaves while the VPN is down.
 */
internal object OnlineSubtitles {
    const val KEY = "opensubtitles.key"
    const val USER = "opensubtitles.user"
    const val PASSWORD = "opensubtitles.password"
    private const val TOKEN = "opensubtitles.token"
    private const val BASE = "opensubtitles.base"

    /** The account's downloads a day (said at sign-in). */
    const val QUOTA = "opensubtitles.quota"

    /** The downloads left today, as last said by OpenSubtitles (a check or a download). */
    const val REMAINING = "opensubtitles.remaining"
    private const val MAX_BYTES = 4L * 1024 * 1024

    /** The API's address; the emulator test points it at its fake server. */
    @Volatile internal var base = OpenSubtitles.BASE

    /** Requests through the shared client: VPN cut-off, HTTPS only to the Internet, bounded answers. */
    val http = OpenSubtitles.Http { method, url, headers, body ->
        val b = Request.Builder().url(url)
        headers.forEach { (k, v) -> b.header(k, v) }
        if (body != null) b.method(method, body.toRequestBody("application/json".toMediaType())) else b.method(method, null)
        Http.client.newCall(b.build()).execute().use { r ->
            val src = r.body.source()
            src.request(MAX_BYTES + 1)
            if (src.buffer.size > MAX_BYTES) throw java.io.IOException("réponse trop grande")
            r.code to src.buffer.readByteArray()
        }
    }

    /** Why nothing may be asked now (the VPN is down and the user asked for the cut-off), or null. */
    fun waiting(): String? = Http.KillSwitch.blocked?.invoke()

    fun configured(keys: MediaKeys): Boolean = keys[KEY] != null

    /** A client with the key, signed in with the account when there is one (the token kept between uses). */
    fun client(keys: MediaKeys): OpenSubtitles {
        val os = OpenSubtitles(requireNotNull(keys[KEY]) { "clé OpenSubtitles absente" }, http, base)
        val token = keys[TOKEN]
        val base = keys[BASE]
        if (token != null && base != null) os.use(OpenSubtitles.Account(token, base, keys[QUOTA]?.toIntOrNull()))
        else signIn(keys, os)
        return os
    }

    /** Signs in with the account kept (if any); keeps the token and the day's downloads. */
    fun signIn(keys: MediaKeys, os: OpenSubtitles = OpenSubtitles(requireNotNull(keys[KEY]), http, base)): OpenSubtitles.Account? {
        val user = keys[USER] ?: return null
        val pass = keys[PASSWORD] ?: return null
        val a = os.login(user, pass)
        keys.set(TOKEN, a.token)
        keys.set(BASE, a.baseUrl)
        keys.set(QUOTA, a.allowedDownloads?.toString())
        return a
    }

    /**
     * LG-19: a file of a private torrent (its own stream, or a file inside its folder). Its name
     * is then searched only with the yes given in the search window.
     */
    fun isPrivate(context: android.content.Context, item: PlayItem): Boolean {
        val bt = (context.applicationContext as fr.lillite.partage.PartageApp).engines.torrent.torrents.value
        val path = item.path?.let { java.io.File(it).absoluteFile }
        return bt.any { t ->
            t.isPrivate && (t.id == item.torrentId || (path != null && path.startsWith(java.io.File(t.savePath, t.name).absoluteFile)))
        }
    }

    /** « Oublier » : the key, the account and its token. */
    fun forget(keys: MediaKeys) {
        listOf(KEY, USER, PASSWORD, TOKEN, BASE, QUOTA, REMAINING).forEach { keys.set(it, null) }
    }

    /** A token refused (expired, account changed): forgotten, so that the next use signs in again. */
    fun dropToken(keys: MediaKeys) {
        keys.set(TOKEN, null)
        keys.set(BASE, null)
    }
}
