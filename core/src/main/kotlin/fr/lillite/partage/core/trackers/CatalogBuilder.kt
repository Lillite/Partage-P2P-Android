package fr.lillite.partage.core.trackers

import java.net.InetAddress

/** The outcome of one test of a tracker (see [TrackerProbe]). */
data class ProbeResult(
    val verdict: Verdict,
    val latencyMs: Int = 0,
    val ipv4: Boolean? = null,
    val ipv6: Boolean? = null,
    val ips: List<String> = emptyList(),
    val detail: String? = null,
) {
    enum class Verdict { OK, NO_ANSWER, FAKE_PEERS, REGISTERED_ONLY, PARKED, LOCAL_ADDRESS, BEP34_DENY, NOT_TESTED }
}

/**
 * Merges the lists, the blacklists, the previous catalogue and our test results into one
 * catalogue: one entry per tracker, every reason kept.
 */
object CatalogBuilder {
    private const val HISTORY = 30

    fun build(
        previous: TrackerCatalog?,
        lists: Map<String, List<String>>,
        blacklists: Map<String, List<TrackerLists.Listed>>,
        probes: Map<String, ProbeResult>,
        sources: List<SourceStatus>,
        now: Long,
        origin: String = "robot",
        harvested: Collection<String> = emptyList(),
    ): TrackerCatalog {
        val byKey = LinkedHashMap<String, TrackerEntry>()
        previous?.entries?.forEach { e -> TrackerUrl.parse(e.url)?.let { byKey[it.key] = e.copy(sources = emptyList()) } }

        fun add(raw: String, sourceId: String?, isHarvest: Boolean = false) {
            val t = TrackerUrl.parse(raw) ?: return
            val old = byKey[t.key]
            byKey[t.key] = if (old == null) {
                TrackerEntry(t.url, t.family, listOfNotNull(sourceId), harvested = isHarvest, firstSeen = now)
            } else {
                old.copy(
                    sources = if (sourceId == null || sourceId in old.sources) old.sources else old.sources + sourceId,
                    harvested = old.harvested || isHarvest,
                    firstSeen = if (old.firstSeen == 0L) now else old.firstSeen,
                )
            }
        }
        lists.forEach { (id, addresses) -> addresses.forEach { add(it, id) } }
        harvested.forEach { add(it, null, isHarvest = true) }
        // Blacklisted addresses are kept too, so that a harvested copy is recognised and refused.
        val verdicts = HashMap<String, TrackerLists.Listed>()
        val aliases = HashMap<String, String>()
        blacklists.forEach { (id, listed) ->
            listed.forEach { l ->
                val t = TrackerUrl.parse(l.address) ?: return@forEach
                if (t.key !in byKey) byKey[t.key] = TrackerEntry(t.url, t.family, firstSeen = now)
                val target = l.aliasOf?.let { TrackerUrl.parse(it)?.key }
                if (l.verdict == TrackerLists.Verdict.ALIAS) {
                    if (target != null && target != t.key) aliases[t.key] = target
                    return@forEach
                }
                val prev = verdicts[t.key]
                if (prev == null || rank(l.verdict) > rank(prev.verdict)) verdicts[t.key] = l.copy(reason = "${l.reason} (${TrackerSources.byId(id)?.name ?: id})")
            }
        }

        for ((key, e) in byKey.entries.toList()) {
            var x = e
            probes[key]?.let { p -> x = applyProbe(x, p, now) }
            verdicts[key]?.let { l ->
                x = when (l.verdict) {
                    TrackerLists.Verdict.HARMFUL -> x.copy(state = TrackerState.HARMFUL, reason = l.reason)
                    TrackerLists.Verdict.OPT_OUT -> x.copy(state = TrackerState.OPT_OUT, reason = l.reason)
                    TrackerLists.Verdict.REGISTERED_ONLY -> if (x.state == TrackerState.FAKE_PEERS) x else x.copy(state = TrackerState.REGISTERED_ONLY, reason = l.reason)
                    // Broken or unexplained: our own test decides; the reason is only shown.
                    else -> if (x.state == TrackerState.ALIVE) x else x.copy(reason = x.reason ?: l.reason)
                }
            }
            byKey[key] = x
        }
        // Spellings of one server: blacklist aliases, then one name per (address, port, scheme).
        aliases.forEach { (alias, target) ->
            val a = byKey[alias] ?: return@forEach
            val t = byKey[target] ?: return@forEach
            if (a.state.blocksUse() || t.state.blocksUse()) return@forEach
            byKey[alias] = a.copy(state = TrackerState.ALIAS, aliasOf = t.url, reason = "Autre nom de ${t.url}")
        }
        dedupeByAddress(byKey)
        val entries = byKey.values.sortedWith(compareByDescending<TrackerEntry> { it.usable }.thenByDescending { it.score }.thenBy { it.url })
        return TrackerCatalog(generatedAt = now, origin = origin, sources = sources, entries = entries)
    }

    /** States that keep a tracker out whatever its other spellings do. */
    private fun TrackerState.blocksUse() = this == TrackerState.HARMFUL || this == TrackerState.OPT_OUT || this == TrackerState.FAKE_PEERS

    private fun rank(v: TrackerLists.Verdict) = when (v) {
        TrackerLists.Verdict.HARMFUL -> 5
        TrackerLists.Verdict.OPT_OUT -> 4
        TrackerLists.Verdict.REGISTERED_ONLY -> 3
        TrackerLists.Verdict.BROKEN -> 2
        TrackerLists.Verdict.OTHER -> 1
        TrackerLists.Verdict.ALIAS -> 0
    }

    fun applyProbe(e: TrackerEntry, p: ProbeResult, now: Long): TrackerEntry {
        if (p.verdict == ProbeResult.Verdict.NOT_TESTED) return e
        val ok = p.verdict == ProbeResult.Verdict.OK
        val history = (e.history + if (ok) "o" else "x").takeLast(HISTORY)
        val state = when (p.verdict) {
            ProbeResult.Verdict.OK -> TrackerState.ALIVE
            ProbeResult.Verdict.NO_ANSWER -> TrackerState.DEAD
            ProbeResult.Verdict.FAKE_PEERS -> TrackerState.FAKE_PEERS
            ProbeResult.Verdict.REGISTERED_ONLY -> TrackerState.REGISTERED_ONLY
            ProbeResult.Verdict.PARKED -> TrackerState.PARKED
            ProbeResult.Verdict.LOCAL_ADDRESS -> TrackerState.LOCAL_ADDRESS
            ProbeResult.Verdict.BEP34_DENY -> TrackerState.BEP34_DENY
            ProbeResult.Verdict.NOT_TESTED -> e.state
        }
        val reason = when (p.verdict) {
            ProbeResult.Verdict.OK -> null
            ProbeResult.Verdict.NO_ANSWER -> "Ne répond pas" + (p.detail?.let { " ($it)" } ?: "")
            ProbeResult.Verdict.FAKE_PEERS -> "Invente des pairs pour un torrent qui n'existe pas" + (p.detail?.let { " ($it)" } ?: "")
            ProbeResult.Verdict.REGISTERED_ONLY -> "N'accepte que les torrents enregistrés sur son site" + (p.detail?.let { " ($it)" } ?: "")
            ProbeResult.Verdict.PARKED -> "Répond par une page web ou redirige ailleurs" + (p.detail?.let { " ($it)" } ?: "")
            ProbeResult.Verdict.LOCAL_ADDRESS -> "Son nom pointe vers une adresse locale ou réservée"
            ProbeResult.Verdict.BEP34_DENY -> "Son exploitant refuse BitTorrent sur ce nom (BEP 34)"
            ProbeResult.Verdict.NOT_TESTED -> e.reason
        }
        return e.copy(
            lastTested = now, lastAlive = if (ok) now else e.lastAlive, history = history,
            latencyMs = if (ok) p.latencyMs else e.latencyMs, state = state, reason = reason,
            ipv4 = p.ipv4 ?: e.ipv4, ipv6 = p.ipv6 ?: e.ipv6, ips = p.ips.ifEmpty { e.ips },
        )
    }

    /**
     * Two names that lead to the same server (same address, port and scheme) count once: the one
     * listed by more lists, then the older, is kept. Never for addresses of Cloudflare, which
     * fronts thousands of unrelated sites.
     */
    private fun dedupeByAddress(byKey: MutableMap<String, TrackerEntry>) {
        val groups = HashMap<String, MutableList<String>>()
        byKey.forEach { (key, e) ->
            if (!e.usable || e.family.isI2p) return@forEach
            val t = TrackerUrl.parse(e.url) ?: return@forEach
            e.ips.filterNot(::isCloudflare).forEach { ip -> groups.getOrPut("${t.scheme}|$ip|${t.port}|${t.path.takeIf { t.scheme != "udp" } ?: ""}") { ArrayList() } += key }
        }
        val dropped = HashSet<String>()
        groups.values.filter { it.size > 1 }.forEach { keys ->
            val alive = keys.filter { it !in dropped }
            if (alive.size < 2) return@forEach
            val keep = alive.maxWith(compareBy<String> { byKey[it]!!.sources.size }.thenByDescending { byKey[it]!!.firstSeen }.thenBy { byKey[it]!!.url })
            alive.filter { it != keep }.forEach { k ->
                val e = byKey[k]!!
                byKey[k] = e.copy(state = TrackerState.ALIAS, aliasOf = byKey[keep]!!.url, reason = "Même serveur que ${byKey[keep]!!.url}")
                dropped += k
            }
        }
    }

    // Cloudflare's published ranges (https://www.cloudflare.com/ips/).
    private val CLOUDFLARE = listOf(
        "173.245.48.0/20", "103.21.244.0/22", "103.22.200.0/22", "103.31.4.0/22", "141.101.64.0/18", "108.162.192.0/18",
        "190.93.240.0/20", "188.114.96.0/20", "197.234.240.0/22", "198.41.128.0/17", "162.158.0.0/15", "104.16.0.0/13",
        "104.24.0.0/14", "172.64.0.0/13", "131.0.72.0/22",
        "2400:cb00::/32", "2606:4700::/32", "2803:f800::/32", "2405:b500::/32", "2405:8100::/32", "2a06:98c0::/29", "2c0f:f248::/32",
    ).map { cidr ->
        val (net, bits) = cidr.split('/')
        InetAddress.getByName(net).address to bits.toInt()
    }

    fun isCloudflare(ip: String): Boolean {
        val a = runCatching { InetAddress.getByName(ip.trim('[', ']')).address }.getOrNull() ?: return false
        return CLOUDFLARE.any { (net, bits) -> net.size == a.size && sameNet(net, a, bits) }
    }

    private fun sameNet(net: ByteArray, a: ByteArray, bits: Int): Boolean {
        val full = bits / 8
        for (i in 0 until full) if (net[i] != a[i]) return false
        val rest = bits % 8
        if (rest == 0) return true
        val mask = (0xFF shl (8 - rest)) and 0xFF
        return (net[full].toInt() and mask) == (a[full].toInt() and mask)
    }
}
