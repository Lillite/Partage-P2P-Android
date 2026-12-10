package fr.lillite.partage.core.trackers

/** The networks the device can reach right now. */
data class NetworkContext(
    val ipv4: Boolean = true,
    val ipv6: Boolean = false,
    /** I2P is on (built-in router or an external SAM bridge). */
    val i2p: Boolean = false,
    /** WebTorrent is on for the torrent. */
    val webTorrent: Boolean = true,
    /** A Yggdrasil address (200::/7) exists on an interface. */
    val yggdrasil: Boolean = false,
)

/** Which families the user allows (« Trackers publics » settings). */
data class FamilyChoice(
    val udp: Boolean = true,
    val http: Boolean = true,
    val https: Boolean = true,
    val webTorrent: Boolean = true,
    val i2p: Boolean = true,
    val ipv6: Boolean = true,
    val yggdrasil: Boolean = true,
)

/**
 * Picks, in order, the trackers to add to a public torrent: every usable tracker that the device
 * can reach, best first, one address per server.
 */
object TrackerSelection {
    fun select(
        catalog: TrackerCatalog,
        net: NetworkContext,
        choice: FamilyChoice = FamilyChoice(),
        health: TrackerHealth? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): List<String> {
        val candidates = catalog.entries.filter { it.usable && reachable(it, net, choice) && health?.isPaused(it.url, nowMs) != true }
        // A server reached over UDP is not asked again over HTTP(S): same peers, 4 times the data.
        // Its HTTP(S) address stays the fallback when the UDP one fails here.
        val udpHosts = candidates.filter { it.family == TrackerFamily.UDP }.mapNotNull { TrackerUrl.parse(it.url)?.host }.toSet()
        return candidates
            .filterNot { e ->
                (e.family == TrackerFamily.HTTP || e.family == TrackerFamily.HTTPS) &&
                    TrackerUrl.parse(e.url)?.host in udpHosts
            }
            .sortedByDescending { it.score + (health?.bonus(it.url) ?: 0.0) }
            .map { it.url }
    }

    fun reachable(e: TrackerEntry, net: NetworkContext, choice: FamilyChoice): Boolean {
        val t = TrackerUrl.parse(e.url) ?: return false
        val familyOk = when (e.family) {
            TrackerFamily.UDP -> choice.udp
            TrackerFamily.HTTP -> choice.http
            TrackerFamily.HTTPS -> choice.https
            TrackerFamily.WSS, TrackerFamily.WS -> choice.webTorrent && net.webTorrent
            TrackerFamily.I2P_HTTP, TrackerFamily.I2P_UDP -> choice.i2p && net.i2p
            TrackerFamily.YGGDRASIL -> choice.yggdrasil && net.yggdrasil
        }
        if (!familyOk) return false
        if (e.family.isI2p || e.family == TrackerFamily.YGGDRASIL) return true
        // Address family: an IPv6-only tracker needs IPv6 here, an IPv4-only one needs IPv4.
        if (t.ipv6Literal) return net.ipv6 && choice.ipv6
        if (t.ipv4Literal) return net.ipv4
        val v6Only = e.ipv6 == true && e.ipv4 == false
        val v4Only = e.ipv4 == true && e.ipv6 == false
        if (v6Only) return net.ipv6 && choice.ipv6
        if (v4Only) return net.ipv4
        return net.ipv4 || (net.ipv6 && choice.ipv6)
    }
}

/**
 * Health of each tracker as seen from this device, from the replies to real announces. A tracker
 * that fails 10 times in a row rests 6 hours, then 24 hours; the first reply ends the rest.
 */
class TrackerHealth {
    private class Stat(var ok: Int = 0, var fail: Int = 0, var streak: Int = 0, var pausedUntil: Long = 0, var pauses: Int = 0, var latencyMs: Int = 0)

    private val stats = HashMap<String, Stat>()

    @Synchronized
    fun success(url: String, latencyMs: Int = 0) {
        val s = stats.getOrPut(url) { Stat() }
        s.ok++; s.streak = 0; s.pausedUntil = 0; s.pauses = 0
        if (latencyMs > 0) s.latencyMs = latencyMs
    }

    @Synchronized
    fun failure(url: String, nowMs: Long = System.currentTimeMillis()) {
        val s = stats.getOrPut(url) { Stat() }
        s.fail++; s.streak++
        if (s.streak >= FAILS_BEFORE_PAUSE && s.pausedUntil <= nowMs) {
            s.pauses++
            s.pausedUntil = nowMs + if (s.pauses == 1) 6 * HOUR else 24 * HOUR
            s.streak = 0
        }
    }

    @Synchronized
    fun isPaused(url: String, nowMs: Long = System.currentTimeMillis()): Boolean = (stats[url]?.pausedUntil ?: 0) > nowMs

    /** Up to +20 for a tracker that answers here, down to -20 for one that mostly fails. */
    @Synchronized
    fun bonus(url: String): Double {
        val s = stats[url] ?: return 0.0
        val n = s.ok + s.fail
        if (n == 0) return 0.0
        return (s.ok.toDouble() / n - 0.5) * 40
    }

    @Synchronized
    fun snapshot(): Map<String, Triple<Int, Int, Boolean>> {
        val now = System.currentTimeMillis()
        return stats.mapValues { (_, s) -> Triple(s.ok, s.fail, s.pausedUntil > now) }
    }

    companion object {
        const val FAILS_BEFORE_PAUSE = 10
        private const val HOUR = 3_600_000L
    }
}

/**
 * Rest per torrent: a tracker that, after 3 successful announces, still knows nobody for this
 * torrent (no seed, no leecher, no peer) is taken off this torrent only, and put back 24 hours
 * later or as soon as the torrent lacks peers. A tracker that knows the torrent never rests, and
 * a torrent we created or seed alone never puts any tracker to rest: we register it everywhere.
 * Nothing useful is ever lost.
 */
class TrackerRest(private val emptyAnnouncesBeforeRest: Int = 3, private val restMs: Long = 24 * 3_600_000L) {
    private class State(var empty: Int = 0, var restingUntil: Long = 0, var known: Boolean = false)

    private val states = HashMap<String, HashMap<String, State>>()

    /**
     * Records the reply of [tracker] for [torrent]. Returns true when the tracker should now be
     * taken off this torrent.
     */
    @Synchronized
    fun reply(torrent: String, tracker: String, seeds: Int, leechers: Int, peers: Int, mayRest: Boolean, nowMs: Long = System.currentTimeMillis()): Boolean {
        val s = states.getOrPut(torrent) { HashMap() }.getOrPut(tracker) { State() }
        if (seeds > 0 || leechers > 0 || peers > 0) { s.known = true; s.empty = 0; return false }
        if (s.known || !mayRest) return false
        s.empty++
        if (s.empty >= emptyAnnouncesBeforeRest) {
            s.restingUntil = nowMs + restMs
            s.empty = 0
            return true
        }
        return false
    }

    @Synchronized
    fun isResting(torrent: String, tracker: String, nowMs: Long = System.currentTimeMillis()): Boolean =
        (states[torrent]?.get(tracker)?.restingUntil ?: 0) > nowMs

    /** Trackers of [torrent] whose rest is over (to put back). */
    @Synchronized
    fun dueBack(torrent: String, nowMs: Long = System.currentTimeMillis()): List<String> =
        states[torrent]?.filter { (_, s) -> s.restingUntil in 1..nowMs }?.keys?.toList().orEmpty()
            .also { back -> back.forEach { states[torrent]?.get(it)?.restingUntil = 0 } }

    /** The torrent lacks peers: every resting tracker comes back now. Returns them. */
    @Synchronized
    fun wakeAll(torrent: String): List<String> {
        val m = states[torrent] ?: return emptyList()
        val back = m.filter { (_, s) -> s.restingUntil > 0 }.keys.toList()
        back.forEach { m[it]?.restingUntil = 0; m[it]?.empty = 0 }
        return back
    }

    @Synchronized
    fun restingCount(torrent: String, nowMs: Long = System.currentTimeMillis()): Int =
        states[torrent]?.values?.count { it.restingUntil > nowMs } ?: 0

    @Synchronized
    fun forget(torrent: String) { states.remove(torrent) }

    /** The tracker left this torrent for good (taken off by the user). */
    @Synchronized
    fun forgetTracker(torrent: String, tracker: String) { states[torrent]?.remove(tracker) }
}
