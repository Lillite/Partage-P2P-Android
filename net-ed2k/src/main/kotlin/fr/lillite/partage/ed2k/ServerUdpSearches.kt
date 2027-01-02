package fr.lillite.partage.ed2k

import fr.lillite.partage.core.i18n.Texts
import org.dkf.jed2k.protocol.SearchEntry
import org.dkf.jed2k.protocol.server.search.SearchRequest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The searches sent to the servers by UDP (taken out of [Ed2kServers], unchanged): the global
 * search, and the rounds of the harvest. [udp] gives the channel, null while it is closed.
 */
internal class ServerUdpSearches(
    private val list: ServerList,
    private val policy: () -> ServerPolicy,
    private val udp: () -> ServerUdp?,
    private val now: () -> Long,
) {
    private val searchListeners = CopyOnWriteArrayList<(String, List<SearchEntry>) -> Unit>()

    /** What [serverId] answered to a search, given to those waiting for it. */
    fun answered(serverId: String, entries: List<SearchEntry>) {
        udpSearchAnswerers[serverId] = now()
        searchListeners.forEach { it(serverId, entries) }
    }

    /**
     * Global search: the request goes to every server of the list; results arrive as they come.
     * RS-7 ([resend]): [Ed2kServers.RESEND_AFTER_MS] after the last send, the servers that did not answer get it
     * once more (a lost UDP packet), never more than 2 sends per server and search; [onLateServer]
     * is told of each server that answered only then.
     */
    fun globalSearch(
        request: SearchRequest,
        resend: Boolean = false,
        onLateServer: () -> Unit = {},
        onResults: (String, List<SearchEntry>) -> Unit,
    ): AutoCloseable {
        if (!policy().globalSearch) error(Texts.get("ed2k.ed2kServers.rechercheGlobaleDesactivee"))
        val u = udp() ?: error(Texts.get("ed2k.ed2kServers.canalUdpServeurs"))
        val answered = ConcurrentHashMap.newKeySet<String>()
        val resent = ConcurrentHashMap.newKeySet<String>()
        val listener: (String, List<SearchEntry>) -> Unit = { id, entries ->
            if (answered.add(id) && id in resent) onLateServer()
            onResults(id, entries)
        }
        searchListeners += listener
        val targets = list.candidates().filter { it.fails < Ed2kServers.BACKOFF_FAILS }
        val open = java.util.concurrent.atomic.AtomicBoolean(true)
        val since = now() - Ed2kServers.UDP_ANSWERER_KEEP
        // RS-7: a second send only to the servers seen answering UDP searches lately (silence from the
        // others may just mean « no file »: they are never asked twice)
        val answerer = { e: ServerEntry -> (udpSearchAnswerers[e.id] ?: 0L) >= since }
        Thread({
            Ed2kServers.globalSends(targets, { udp() != null && open.get() }, { e -> u.search(e, request) }, answered, resent, resend, Thread::sleep, answerer)
        }, "ed2k-global-search").apply {
            isDaemon = true
            start()
        }
        return AutoCloseable {
            open.set(false)
            searchListeners -= listener
        }
    }

    /**
     * RS-140: one round of the harvest: each server of [requests] (server id to request) gets its own
     * UDP search, once, [Ed2kServers.GLOBAL_SEND_GAP_MS] apart; [onResults] gets the answers of those servers only.
     */
    fun harvestRound(requests: Map<String, SearchRequest>, onResults: (String, List<SearchEntry>) -> Unit): AutoCloseable {
        if (!policy().globalSearch) error(Texts.get("ed2k.ed2kServers.rechercheGlobaleDesactivee"))
        val u = udp() ?: error(Texts.get("ed2k.ed2kServers.canalUdpServeurs"))
        val listener: (String, List<SearchEntry>) -> Unit = { id, entries -> if (id in requests) onResults(id, entries) }
        searchListeners += listener
        val targets = requests.keys.mapNotNull { list.get(it) }
        val open = java.util.concurrent.atomic.AtomicBoolean(true)
        Thread({
            for (e in targets) {
                if (udp() == null || !open.get()) break
                requests[e.id]?.let { u.search(e, it) }
                Thread.sleep(Ed2kServers.GLOBAL_SEND_GAP_MS)
            }
        }, "ed2k-harvest-round").apply {
            isDaemon = true
            start()
        }
        return AutoCloseable {
            open.set(false)
            searchListeners -= listener
        }
    }

    /** RS-140: a harvest round can go out now (global search allowed, UDP channel up). */
    val harvestRoundOpen: Boolean get() = policy().globalSearch && udp() != null

    /** RS-140: the servers a harvest round may ask, in the list's order (as a global search). */
    val harvestTargets: List<String> get() = list.candidates().filter { it.fails < Ed2kServers.BACKOFF_FAILS }.map { it.id }

    /** RS-7: when each server last answered a UDP search (any search, harvest included). */
    private val udpSearchAnswerers = ConcurrentHashMap<String, Long>()

    val globalSearchTargets: Int get() = list.candidates().count { it.fails < Ed2kServers.BACKOFF_FAILS }
}
