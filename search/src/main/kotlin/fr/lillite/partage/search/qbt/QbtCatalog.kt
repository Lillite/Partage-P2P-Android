package fr.lillite.partage.search.qbt

import fr.lillite.partage.python.contrat.PythonContract
import fr.lillite.partage.search.Http
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.io.IOException

/**
 * The plugins one can install (LD-39): qBittorrent's official ones (its « search-plugins »
 * repository, the same list qBittorrent reads to look for updates) and the community's ones (the
 * « Unofficial search plugins » page of the same project's wiki, public and private sites), as the
 * user would find them from qBittorrent.
 */
object QbtCatalog {
    /** Where qBittorrent itself looks for its official plugins and their versions. */
    const val OFFICIAL_BASE = "https://raw.githubusercontent.com/qbittorrent/search-plugins/master/nova3/engines/"
    const val OFFICIAL_VERSIONS = OFFICIAL_BASE + "versions.txt"

    /** The wiki page of the community's plugins, in its source form (two tables: public, private). */
    const val UNOFFICIAL_WIKI = "https://raw.githubusercontent.com/wiki/qbittorrent/search-plugins/Unofficial-search-plugins.mediawiki"

    /** The page of that list for a person (shown with the list). */
    const val UNOFFICIAL_PAGE = "https://github.com/qbittorrent/search-plugins/wiki/Unofficial-search-plugins"

    /** One plugin of a list. [file] null: its link is not a « .py » the app can install by itself. */
    data class Entry(
        val name: String,
        val site: String?,
        val author: String?,
        val authorUrl: String?,
        val version: String?,
        val updated: String?,
        val download: String,
        val file: String?,
        val comments: String,
        val origin: QbtOrigin,
        /** In the « private sites » table: the site needs an account. */
        val privateSite: Boolean = false,
        /** Marked ❌ in the list: known to break or slow down the other plugins. */
        val broken: Boolean = false,
        /** Marked ❗ in the list: works with limits (read [comments]). */
        val warning: Boolean = false,
    )

    /** « eztv: 1.24 » lines: the official plugins and their versions. */
    fun parseOfficial(text: String): List<Entry> = text.lineSequence().mapNotNull { line ->
        val stem = line.substringBefore(':', "").trim()
        val version = line.substringAfter(':', "").trim()
        val file = "$stem.py"
        if (stem.isEmpty() || version.isEmpty() || !PythonContract.validFile(file)) return@mapNotNull null
        Entry(
            name = stem, site = null, author = "qBittorrent", authorUrl = "https://github.com/qbittorrent/search-plugins",
            version = version, updated = null, download = OFFICIAL_BASE + file, file = file, comments = "", origin = QbtOrigin.OFFICIAL,
        )
    }.toList()

    /** The two tables of the wiki page; a row it cannot read is left out, never guessed. */
    fun parseUnofficial(text: String): List<Entry> {
        val out = ArrayList<Entry>()
        var privateSite = false
        var inTable = false
        var cells = ArrayList<String>()
        fun flush() {
            if (cells.size >= MIN_CELLS) out += entriesOf(cells, privateSite)
            cells = ArrayList()
        }
        val lines = stripComments(text).lines()
        for (raw in lines) {
            val line = raw.trimEnd()
            when {
                line.startsWith("==") && !inTable -> privateSite = line.contains("Private", ignoreCase = true)

                line.startsWith("{|") -> {
                    inTable = true
                    cells = ArrayList()
                }

                line.startsWith("|}") -> {
                    flush()
                    inTable = false
                }

                !inTable -> Unit

                line.startsWith("|-") -> flush()

                line.startsWith("!") -> Unit

                line.startsWith("|") -> cells += line.removePrefix("|").trim()

                cells.isNotEmpty() -> cells[cells.size - 1] = cells.last() + " " + line.trim() // a cell on more than one line
            }
        }
        return out
    }

    private fun entriesOf(c: List<String>, privateSite: Boolean): List<Entry> {
        val site = links(c[0]).firstOrNull()
        val author = links(c[1]).firstOrNull()
        val name = site?.second?.takeIf { it.isNotBlank() } ?: plain(c[0]).ifBlank { return emptyList() }
        val comments = plain(c.getOrElse(5) { "" })
        val downloads = links(c[4]).filter { (_, label) -> label.contains("Download", true) || label.contains("📥") }
            .ifEmpty { links(c[4]).filter { (url, _) -> url.substringBefore('?').endsWith(".py") } }
        return downloads.map { (url, _) ->
            val file = url.toHttpUrlOrNull()?.pathSegments?.lastOrNull()?.takeIf { PythonContract.validFile(it) }
            Entry(
                name = name, site = site?.first, author = author?.second, authorUrl = author?.first,
                version = plain(c[2]).ifBlank { null }, updated = plain(c[3]).ifBlank { null },
                download = url, file = file, comments = comments, origin = QbtOrigin.UNOFFICIAL, privateSite = privateSite,
                broken = '❌' in c.getOrElse(5) { "" }, warning = '❗' in c.getOrElse(5) { "" },
            )
        }
    }

    /** « [url label] » links of a cell (favicons « [[…]] » and the globe left out of the label). */
    internal fun links(cell: String): List<Pair<String, String>> {
        val noImages = cell.replace(IMAGE, "")
        return LINK.findAll(noImages).map { m ->
            m.groupValues[1] to clean(m.groupValues[2])
        }.toList()
    }

    /** A cell as plain text: links by their label, line breaks as spaces, wiki marks removed. */
    internal fun plain(cell: String): String {
        val withLabels = LINK.replace(cell.replace(IMAGE, "")) { clean(it.groupValues[2]) }
        return clean(withLabels.replace(BR, " ").replace(TAG, ""))
    }

    private fun clean(s: String) = s.replace("&nbsp;", " ").replace("'''", "").replace("''", "").replace("**", "")
        .replace("🌐", "").replace("📥", "").replace("📖", "").replace(SPACES, " ").trim()

    private fun stripComments(text: String) = text.replace(COMMENT, "")

    /** The official list, then the community's (each may fail alone: the other is still shown). */
    suspend fun fetchOfficial(client: OkHttpClient = Http.client): List<Entry> = parseOfficial(Http.get(client, OFFICIAL_VERSIONS))

    suspend fun fetchUnofficial(client: OkHttpClient = Http.client): List<Entry> = parseUnofficial(Http.get(client, UNOFFICIAL_WIKI))

    /** A plugin's code from [url], at most [PythonContract.MAX_CODE] bytes. */
    suspend fun fetchCode(url: String, client: OkHttpClient = Http.client): ByteArray {
        // the bytes as published (their SHA-256 is shown to the user before installing)
        // java.nio: readable by this app only (never by the phone's other users or apps)
        val tmp = java.nio.file.Files.createTempFile("extension-qbt", ".py").toFile()
        try {
            Http.download(client, url, tmp, maxBytes = PythonContract.MAX_CODE.toLong())
            return tmp.readBytes().also { if (it.size > PythonContract.MAX_CODE) throw IOException("extension trop grosse") }
        } finally {
            tmp.delete()
        }
    }

    private const val MIN_CELLS = 5
    private val COMMENT = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
    private val IMAGE = Regex("""\[\[[^\]]*]]""")
    private val LINK = Regex("""\[(https?://\S+)\s+([^\]]*)]""")
    private val BR = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
    private val TAG = Regex("</?[a-zA-Z][^>]*>")
    private val SPACES = Regex("""\s+""")
}
