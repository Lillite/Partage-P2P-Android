package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.index.ImportHistory
import fr.lillite.partage.core.index.ImportSpace
import fr.lillite.partage.core.index.IndexedTorrent

/**
 * RS-101, RS-102: one pass of a harvest (Internet Archive, the user's own instance) into the
 * index, page by page under the list [origin]. Before each call: the battery rule and the stop
 * ([pause]), the Wi-Fi ([metered]) and the room an import leaves ([space]); lost Wi-Fi or room ends
 * the pass at its page. A part ([Part]: a collection, an instance) that fails is told and the next
 * one goes on; the first failure is thrown at the end. A pass that brought something, or stopped
 * for space, is told in the history.
 */
internal class HarvestPass(private val index: DhtIndex, private val history: ImportHistory, private val origin: String, private val wifi: String) {
    /** One page: its torrents, and the exact .torrent of some ([links], by hash). */
    class Page(val torrents: List<IndexedTorrent>, val links: Map<String, String> = emptyMap())

    /** A part of the pass and its pages (the stop asked before each call). */
    class Part(val name: String, val pages: (stop: () -> Boolean) -> Sequence<Page>)

    private var stoppedForSpace = false
    private var meteredStop = false
    private var added = 0
    private var seen = 0

    fun run(parts: List<Part>, pause: ImportPause, onProgress: (Int) -> Unit, space: ImportSpace?, metered: () -> Boolean, at: Long = System.currentTimeMillis()): Int {
        val stop = {
            pause.waitWhileBlocked()
            meteredStop = metered()
            if (!meteredStop && space?.short() == true) stoppedForSpace = true
            meteredStop || stoppedForSpace
        }
        var failure: Throwable? = null
        try {
            for (p in parts) {
                if (stoppedForSpace || meteredStop) break
                val failed = part(p, stop, space, onProgress)
                if (failure == null) failure = failed
            }
        } finally {
            // a day with nothing new writes nothing
            if (added > 0 || stoppedForSpace) history.add(ImportHistory.Entry(at, origin, added, stoppedForSpace = stoppedForSpace))
        }
        check(!meteredStop) { wifi }
        failure?.let { throw it }
        return added
    }

    /** One part of the pass; its failure is returned (told), a stop by Android or the user thrown. */
    private fun part(p: Part, stop: () -> Boolean, space: ImportSpace?, onProgress: (Int) -> Unit): Throwable? {
        val stats = DhtIndex.ImportStats()
        return try {
            for (page in p.pages(stop)) {
                added += index.importAll(page.torrents.asSequence(), origin = origin, space = space, stats = stats)
                stats.writeFailure?.let { throw it }
                index.putLinks(page.links)
                seen += page.torrents.size
                runCatching { onProgress(seen) }
            }
            null
        } catch (e: java.util.concurrent.CancellationException) {
            // no room or no Wi-Fi: the end of this pass, its page kept; stopped by Android or the user: thrown
            if (!stoppedForSpace && !meteredStop) throw e
            null
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            Journal.w("Index", "$origin, ${p.name} : ${e.message}")
            e
        }
    }
}
