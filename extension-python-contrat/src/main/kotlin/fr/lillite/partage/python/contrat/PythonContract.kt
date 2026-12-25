package fr.lillite.partage.python.contrat

import java.net.URLDecoder

/**
 * LD-39 (BU-158): the whole conversation between Partage P2P and its Python extension, a separate
 * app that runs qBittorrent search plugins (Python, with Chaquopy).
 *
 * The extension has no Internet permission: a plugin can reach a site only by asking the app
 * ([MSG_HTTP]), which makes the request with its own protections (VPN kill switch, I2P router,
 * HTTPS only on the Internet, no address of the local network) and gives the answer back.
 *
 * The app binds [ACTION] in [PACKAGE] (protected by [PERMISSION], a signature permission both
 * apps declare) and talks with android.os.Messenger messages:
 *
 * Every message carries [KEY_ID], the app's number for the request it belongs to, answers included.
 * A plugin's code comes in [KEY_CODE_PIPE], the read end of a pipe the app writes it to (UTF-8, at
 * most [MAX_CODE] bytes): code does not go through the binder, whose buffer is shared.
 *
 * 1. app → extension [MSG_HELLO]; answer [MSG_HELLO] with [KEY_PROTOCOL], [KEY_PYTHON] (version
 *    of Python) and [KEY_READY] (false when Python cannot start, [KEY_ERROR] says why).
 * 2. app → extension [MSG_CHECK] with [KEY_FILE] (plugin file name, « nom.py »), [KEY_CODE_PIPE]
 *    and [KEY_TIMEOUT_MS]: the plugin is loaded (its top level runs, with a deadline, as a search)
 *    and its class read; answer [MSG_CHECK] with [KEY_NAME], [KEY_SITE], [KEY_CATEGORIES] (empty:
 *    none, the plugin is then searched without a category), [KEY_DOWNLOADS] (has its own
 *    download_torrent) or [KEY_ERROR].
 * 3. app → extension [MSG_SEARCH] with [KEY_ID], [KEY_FILE], [KEY_CODE_PIPE], [KEY_QUERY] (the words,
 *    not encoded: the extension quotes them as qBittorrent does), [KEY_CATEGORY] (one of
 *    [CATEGORIES]) and [KEY_TIMEOUT_MS]. Then extension → app [MSG_HIT] ([KEY_ID], [KEY_LINE], one
 *    result in novaprinter's format, see [ResultLine]) as they come, and [MSG_DONE] ([KEY_ID],
 *    [KEY_ERROR] when the plugin failed or ran out of time, [KEY_LOG] the end of what it wrote
 *    to its error output, for the app's log).
 * 4. app → extension [MSG_DOWNLOAD] with [KEY_ID], [KEY_FILE], [KEY_CODE_PIPE], [KEY_URL]: the plugin's
 *    own download_torrent; answer [MSG_DOWNLOAD] with [KEY_PIPE] (a read end the .torrent is
 *    written to, at most [MAX_BODY] bytes), [KEY_LINK] (a magnet) or [KEY_ERROR].
 * 5. extension → app [MSG_HTTP] with [KEY_ID] (of the search or download), [KEY_REQUEST] (number
 *    of this request in it), [KEY_URL], [KEY_METHOD],
 *    [KEY_HEADERS] (names and values, one after the other) and [KEY_BODY_PIPE] (the read end of a
 *    pipe with the bytes sent, POST only, at most [MAX_POST]);
 *    answer [MSG_HTTP] with [KEY_REQUEST], [KEY_STATUS], [KEY_REASON], [KEY_HEADERS], [KEY_URL] (final address), [KEY_PIPE] (a
 *    read end the body is written to, so that a big page does not go through the binder) or
 *    [KEY_ERROR].
 * 6. app → extension [MSG_CANCEL] with [KEY_ID].
 * 7. app → extension [MSG_RESET]: a plugin was refused (its top level already ran in the shared
 *    Python): the process stops as soon as nothing runs, so that the next request gets a clean one.
 *    With [KEY_UNBINDS] true (#344), the app says it unbinds itself once its calls end: the process
 *    then ends with the service ([android.app.Service.onDestroy]), never while the app is bound.
 *
 * A search that goes past its time stops the extension's process: Python cannot stop a plugin
 * stuck in a loop, the process can. Every search still running then gets [MSG_DONE] with
 * [KEY_RESTART] true: the app drops its connection, the next search starts a new process. The
 * process waits [UNBIND_WAIT_MS] for the app to unbind before it stops itself (#344). Once a reset
 * or a stop is under way, a new request is answered at once with [KEY_RESTART] and [KEY_ERROR]: it
 * never runs in that Python.
 *
 * Why (#344): a process that dies while an app is bound to its service is a crash for Android: it
 * restarts the service only after a delay (spaced further between services, and longer under memory
 * pressure or after repeated crashes), and holds every new binding until then.
 */
object PythonContract {
    const val PACKAGE = "fr.lillite.partage.python"
    const val ACTION = "fr.lillite.partage.python.CHERCHER"

    /**
     * The same service in a process of its own, for the plugins the user allowed this phone and the
     * local network: they never share a Python with the others.
     */
    const val ACTION_LOCAL = "fr.lillite.partage.python.CHERCHER_LOCAL"
    const val PERMISSION = "fr.lillite.partage.permission.EXTENSION_PYTHON"

    /** Raised only when a message changes in a way an older side cannot read. */
    const val PROTOCOL = 1

    const val MSG_HELLO = 1
    const val MSG_CHECK = 2
    const val MSG_SEARCH = 3
    const val MSG_HIT = 4
    const val MSG_DONE = 5
    const val MSG_DOWNLOAD = 6
    const val MSG_HTTP = 7
    const val MSG_CANCEL = 8
    const val MSG_RESET = 9

    const val KEY_PROTOCOL = "protocole"
    const val KEY_PYTHON = "python"
    const val KEY_READY = "pret"
    const val KEY_ERROR = "erreur"
    const val KEY_ID = "id"
    const val KEY_FILE = "fichier"
    const val KEY_CODE = "code"
    const val KEY_NAME = "nom"
    const val KEY_SITE = "site"
    const val KEY_CATEGORIES = "categories"
    const val KEY_DOWNLOADS = "telechargements"
    const val KEY_QUERY = "recherche"
    const val KEY_CATEGORY = "categorie"
    const val KEY_TIMEOUT_MS = "delai"
    const val KEY_LINE = "ligne"
    const val KEY_URL = "adresse"
    const val KEY_METHOD = "methode"
    const val KEY_HEADERS = "entetes"
    const val KEY_BODY = "corps"
    const val KEY_STATUS = "code-http"
    const val KEY_REASON = "raison"
    const val KEY_PIPE = "tube"
    const val KEY_LINK = "lien"
    const val KEY_REQUEST = "requete"
    const val KEY_LOG = "journal"
    const val KEY_CODE_PIPE = "code-tube"
    const val KEY_BODY_PIPE = "corps-tube"
    const val KEY_RESTART = "redemarrage"

    /** In [MSG_RESET]: the app unbinds once its calls end, so the process ends with the service (#344). */
    const val KEY_UNBINDS = "detache"

    /** How long the extension waits for the app to unbind before it stops its own process (#344). */
    const val UNBIND_WAIT_MS = 10_000L

    /** Longest [KEY_LOG] sent back (the end of a Python traceback). */
    const val MAX_LOG = 4000

    /** Longest request body a plugin may send (a login or search form). */
    const val MAX_POST = 256 * 1024

    /** qBittorrent's categories (nova2.Category), in its order. */
    val CATEGORIES = listOf("all", "anime", "books", "games", "movies", "music", "pictures", "software", "tv")

    /** A plugin file name: a Python module name ending in « .py » (the class has the same name). */
    private val FILE = Regex("[A-Za-z_][A-Za-z0-9_]{0,63}\\.py")

    fun validFile(name: String): Boolean = FILE.matches(name) && name.removeSuffix(".py") !in RESERVED

    /** Module names the extension uses itself: a plugin may not take them. */
    val RESERVED = setOf("novaprinter", "helpers", "nova2", "socks", "partage_runner", "java", "site", "sys", "os")

    /** Longest plugin accepted (the biggest known ones are under 100 KB). */
    const val MAX_CODE = 512 * 1024

    /** Longest page or file a plugin may read through the app. */
    const val MAX_BODY = 8 * 1024 * 1024

    /** Requests one search of one plugin may make (pages of results, details pages); counted by the app. */
    const val MAX_REQUESTS = 120

    /** Requests of one search waiting at the same time (a plugin's own threads), counted by the app. */
    const val MAX_PARALLEL_REQUESTS = 8

    /** Results one search of one plugin may give; the app stops it past that. */
    const val MAX_HITS = 5000

    /** Longest result line kept (a name, three links and numbers). */
    const val MAX_LINE = 8 * 1024
}

/**
 * One result as qBittorrent's novaprinter.prettyPrinter writes it:
 * `link|name|size|seeds|leech|engine_url|desc_link|pub_date`, the name URL-quoted, the size in
 * bytes (-1: unknown), pub_date in seconds since 1970 (-1: unknown). Older plugins stop after
 * engine_url or desc_link.
 */
data class ResultLine(
    val link: String,
    val name: String,
    val size: Long,
    val seeds: Int,
    val leech: Int,
    val engineUrl: String,
    val descLink: String?,
    /** Seconds since 1970, or null. */
    val pubDate: Long?,
) {
    companion object {
        fun parse(line: String): ResultLine? {
            val f = line.trimEnd('\r', '\n').split('|')
            if (f.size < MIN_FIELDS) return null
            val link = f[0].trim()
            if (link.isEmpty()) return null
            val name = runCatching { URLDecoder.decode(f[1], "UTF-8") }.getOrDefault(f[1]).trim()
            if (name.isEmpty()) return null
            return ResultLine(
                link = link,
                name = name,
                size = f[2].trim().toLongOrNull()?.takeIf { it >= 0 } ?: -1L,
                seeds = f[3].trim().toIntOrNull()?.coerceAtLeast(0) ?: 0,
                leech = f[4].trim().toIntOrNull()?.coerceAtLeast(0) ?: 0,
                engineUrl = f[5].trim(),
                descLink = f.getOrNull(6)?.trim()?.takeIf { it.isNotEmpty() },
                pubDate = f.getOrNull(7)?.trim()?.toLongOrNull()?.takeIf { it > 0 },
            )
        }

        private const val MIN_FIELDS = 6
    }
}

/** What a plugin says of itself in its first lines (« # VERSION: 1.2 », « # AUTHORS: … »). */
data class PluginHeader(val version: String?, val authors: String?) {
    companion object {
        fun of(code: String): PluginHeader {
            val head = code.lineSequence().take(HEAD_LINES).toList()
            fun field(re: Regex) = head.firstNotNullOfOrNull { re.find(it)?.groupValues?.get(1)?.trim() }?.takeIf { it.isNotEmpty() }
            return PluginHeader(field(VERSION), field(AUTHORS))
        }

        private const val HEAD_LINES = 40
        private val VERSION = Regex("""^\s*#\s*VERSION\s*:\s*(\S+)""", RegexOption.IGNORE_CASE)
        private val AUTHORS = Regex("""^\s*#\s*AUTHORS?\s*:\s*(.+)$""", RegexOption.IGNORE_CASE)
    }
}

/** Compares two plugin versions (« 1.10 » after « 1.9 »); text parts as text. */
object PluginVersions {
    fun newer(candidate: String?, current: String?): Boolean = when {
        candidate.isNullOrBlank() -> false
        current.isNullOrBlank() -> true
        else -> compare(parts(candidate), parts(current)) > 0
    }

    private fun compare(a: List<String>, b: List<String>): Int =
        (0 until maxOf(a.size, b.size)).asSequence().map { part(a.getOrNull(it), b.getOrNull(it)) }.firstOrNull { it != 0 } ?: 0

    private fun part(x: String?, y: String?): Int = when {
        x == null -> if (y == null) 0 else -1
        y == null -> 1
        else -> x.toIntOrNull()?.let { xi -> y.toIntOrNull()?.let { xi.compareTo(it) } } ?: x.compareTo(y)
    }

    private fun parts(v: String) = v.trim().removePrefix("v").split('.', '-', '_').filter { it.isNotEmpty() }
}
