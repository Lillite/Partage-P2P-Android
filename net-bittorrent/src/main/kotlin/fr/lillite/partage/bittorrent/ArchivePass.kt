package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.index.ArchiveHarvest
import fr.lillite.partage.core.index.ArchiveState
import fr.lillite.partage.core.index.ImportHistory
import fr.lillite.partage.core.index.ImportSpace

/**
 * RS-101: one pass of the Internet Archive harvest into the index: each page under the list
 * « Internet Archive », with the item's exact .torrent. Before each call: the battery rule and
 * the stop ([pause]), the Wi-Fi ([metered]) and the room an import leaves ([space]); lost Wi-Fi or
 * room ends the pass at its page. A collection that fails is told and the next one goes on; the
 * first failure is thrown at the end. A pass that brought something, or stopped for space, is told
 * in the history.
 */
internal class ArchivePass(private val index: DhtIndex, private val state: ArchiveState, private val history: ImportHistory) {
    private var stoppedForSpace = false
    private var meteredStop = false
    private var added = 0
    private var seen = 0

    @Suppress("LongParameterList")
    fun run(
        collections: List<String>,
        read: (String) -> String,
        pause: ImportPause,
        onProgress: (Int) -> Unit,
        space: ImportSpace?,
        metered: () -> Boolean,
        clock: () -> Long = System::currentTimeMillis,
        sleep: (Long) -> Unit = Thread::sleep,
    ): Int {
        val ia = ArchiveHarvest(read, state, clock, sleep)
        val at = clock()
        val stop = {
            pause.waitWhileBlocked()
            meteredStop = metered()
            if (!meteredStop && space?.short() == true) stoppedForSpace = true
            meteredStop || stoppedForSpace
        }
        var failure: Throwable? = null
        try {
            for (c in collections.filter { ArchiveHarvest.validCollection(it) }.distinct()) {
                if (stoppedForSpace || meteredStop) break
                val failed = collection(ia, c, stop, space, onProgress)
                if (failure == null) failure = failed
            }
        } finally {
            // a day with nothing new writes nothing
            if (added > 0 || stoppedForSpace) history.add(ImportHistory.Entry(at, ArchiveHarvest.ORIGIN, added, stoppedForSpace = stoppedForSpace))
        }
        check(!meteredStop) { WIFI }
        failure?.let { throw it }
        return added
    }

    /** One collection of the pass; its failure is returned (told), a stop by Android or the user thrown. */
    private fun collection(ia: ArchiveHarvest, c: String, stop: () -> Boolean, space: ImportSpace?, onProgress: (Int) -> Unit): Throwable? {
        val stats = DhtIndex.ImportStats()
        return try {
            for (page in ia.pages(c, stop)) {
                added += index.importAll(page.torrents.asSequence(), origin = ArchiveHarvest.ORIGIN, space = space, stats = stats)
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
            Journal.w("Index", "Internet Archive, collection $c : ${e.message}")
            e
        }
    }

    companion object {
        const val WIFI = "En données mobiles : la moisson d'Internet Archive attend le Wi-Fi"
    }
}
