package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Journal
import java.net.InetAddress

/**
 * DG-11: libtorrent says « DHT error [hostname_lookup] Host not found » for a bootstrap node
 * without naming it. Once per start of BitTorrent, off the main thread, every bootstrap host is
 * resolved and those that no longer exist are named in the log; if none resolves, an anomaly says
 * the DHT cannot start from them (the DHT state saved from the last run still helps). Hosts are
 * public routers, never a user's data.
 */
object DhtRoutersCheck {
    data class Result(val alive: List<String>, val dead: List<String>)

    /**
     * Only on a direct connection: behind a proxy, I2P or the anonymous mode, a DNS request beside
     * them would tell the phone's resolver that BitTorrent runs (same rule as BtSettings.sideProxy).
     */
    fun allowed(s: BtSettings): Boolean = s.dht && s.proxyType == ProxyType.NONE && !s.i2pBuiltIn && !s.anonymousMode

    fun check(nodes: List<String>, resolve: (String) -> List<InetAddress> = { h -> InetAddress.getAllByName(h).toList() }): Result {
        val hosts = nodes.mapNotNull(::host).distinct()
        val (alive, dead) = hosts.partition { h -> runCatching { resolve(h).isNotEmpty() }.getOrDefault(false) }
        return Result(alive, dead)
    }

    /** « host:port », « [v6]:port » → host; null for a bare IP (nothing to resolve) or garbage. */
    internal fun host(node: String): String? {
        val n = node.trim()
        if (n.isEmpty() || n.startsWith("[")) return null
        val h = n.substringBeforeLast(':', n).trim()
        if (h.isEmpty() || ':' in h || h.all { it.isDigit() || it == '.' }) return null
        return h.lowercase()
    }

    /** Checks and logs; returns the result for tests and diagnostics. */
    fun run(nodes: List<String>, resolve: (String) -> List<InetAddress> = { h -> InetAddress.getAllByName(h).toList() }): Result {
        val r = check(nodes, resolve)
        if (r.dead.isNotEmpty()) Journal.w(TAG, "Nœuds d'amorçage introuvables (DNS) : ${r.dead.joinToString(", ")} · ${r.alive.size} autre(s) répondent")
        else if (r.alive.isNotEmpty()) Journal.d(TAG, "Nœuds d'amorçage : les ${r.alive.size} noms se résolvent")
        if (r.alive.isEmpty() && r.dead.isNotEmpty()) Journal.anomaly("DHT sans amorçage", "bittorrent",
            "Aucun nœud d'amorçage DHT ne se résout (${r.dead.size} essayés) : réseau filtré ou DNS en panne ; la DHT repart seulement de son état enregistré")
        return r
    }

    private const val TAG = "BitTorrent DHT"
}
