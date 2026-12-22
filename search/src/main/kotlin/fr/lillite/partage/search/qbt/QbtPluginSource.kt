package fr.lillite.partage.search.qbt

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.LiveSearch
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.ParsedLink
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.SearchSource
import fr.lillite.partage.python.contrat.ResultLine
import fr.lillite.partage.search.DownloadSource
import fr.lillite.partage.search.SearchDownloads
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow

/**
 * What runs a plugin (LD-39): in the app, the Python extension. Kept apart so that the search
 * engine stays free of Android and can be tested with a fake.
 */
interface QbtRunner {
    /**
     * Runs the plugin's search; [hit] gets each result line as the plugin prints it. Returns when
     * the plugin is done; throws an [java.io.IOException] whose message says why it failed.
     */
    suspend fun search(plugin: QbtPlugin, code: String, words: String, category: String, hit: (ResultLine) -> Unit)

    /** The plugin's own download_torrent for [url]: a .torrent or a magnet. */
    suspend fun download(plugin: QbtPlugin, code: String, url: String): SearchDownloads.Result
}

/**
 * One installed qBittorrent plugin as a search source (LD-39): the words go to the plugin, its
 * results come back as BitTorrent hits named after it. Its downloads go through it when it has its
 * own download_torrent, otherwise straight to the engine like any link.
 */
class QbtPluginSource(
    val plugin: QbtPlugin,
    private val code: String,
    private val runner: QbtRunner,
) : SearchSource, DownloadSource {
    override val name: String = plugin.name
    override val network = NetworkId.BITTORRENT

    /** A plugin starts Python and scrapes a site: never more often than a careful site. */
    override val liveEveryMillis: Long = LiveSearch.CAREFUL_MS

    override fun search(query: SearchQuery): Flow<SearchHit> = channelFlow {
        // A plugin only searches words: no « latest uploads », no ed2k or magnet link
        if (query.recent || SearchQuery.isLinkQuery(query.text)) return@channelFlow
        val category = QbtCategories.of(query.category, plugin.categories)
        runner.search(plugin, code, query.plainText, category) { line -> hitOf(line)?.let { trySend(it) } }
    }.buffer(Channel.UNLIMITED)

    /** A result line as a hit; null when its link is neither a magnet nor a web address. */
    fun hitOf(line: ResultLine): SearchHit? {
        val link = line.link
        val magnet = if (link.startsWith("magnet:", true)) Links.parse(link) as? ParsedLink.Magnet ?: return null else null
        if (magnet == null && !link.startsWith("http://", true) && !link.startsWith("https://", true)) return null
        if (magnet == null && plugin.downloads) SearchDownloads.remember(link, this)
        return SearchHit(
            title = line.name,
            size = line.size.coerceAtLeast(0),
            link = link,
            network = NetworkId.BITTORRENT,
            origin = name,
            id = magnet?.infoHash,
            sources = line.seeds + line.leech,
            completeSources = line.seeds,
            pageUrl = line.descLink?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) },
            published = line.pubDate?.let { it * 1000 },
        )
    }

    override suspend fun download(url: String): SearchDownloads.Result? =
        if (plugin.downloads && !url.startsWith("magnet:", true)) runner.download(plugin, code, url) else null
}
