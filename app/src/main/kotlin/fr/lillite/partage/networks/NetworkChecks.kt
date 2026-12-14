package fr.lillite.partage.networks

import fr.lillite.partage.UserSettings
import fr.lillite.partage.bittorrent.PublicTrackers
import fr.lillite.partage.bittorrent.i2p.I2pDhtService
import fr.lillite.partage.core.ReportScrubber
import fr.lillite.partage.ed2k.Ed2kState
import fr.lillite.partage.ed2k.PortTestResult
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/** RX-15: the outcome of one « Vérifier », in words. */
enum class Verdict(val label: String) { OK("Réussi"), WARN("À surveiller"), FAIL("Échoué"), SKIPPED("Non testé") }

/** A button next to a result, when something can be done about it (RX-15). */
enum class Remedy(val label: String) {
    ALLOW_LOCAL_NETWORK("Autoriser le réseau local"),
    START_NETWORKS("Démarrer les réseaux"),
    APPLY_NOW("Appliquer maintenant"),
    RECHECK_KAD("Refaire le test Kad"),
    OPEN_EMULE("Réglages eMule"),
    OPEN_I2P("Réglages I2P"),
    OPEN_PROTECTION("Protection"),
}

data class CheckResult(val check: Check, val verdict: Verdict, val measured: String, val advice: String? = null, val remedy: Remedy? = null) {
    val text: String get() = verdict.label + " : " + measured + (advice?.let { ". $it" } ?: "")
}

/**
 * What a check read from the engines. Every field is optional: a probe fills only what its check
 * needs, and a field left null means « not measured » (never « failed »).
 */
data class Measure(
    val btPort: Int? = null,
    val btFirewalled: Boolean? = null,
    val dhtNodes: Long? = null,
    val deadRouters: List<String>? = null,
    val indexed: Int? = null,
    val trackers: PublicTrackers.Status? = null,
    val proxyReachable: Boolean? = null,
    val i2pDht: I2pDhtService.Status? = null,
    val ed2k: Ed2kState? = null,
    val ports: PortTestResult? = null,
    val kadChecked: Boolean? = null,
    val ipv6Firewall: String? = null,
    val publicIpv6: Boolean? = null,
    val sources: Pair<Int, Int>? = null,
    val webUi: List<String>? = null,
    val error: String? = null,
)

/** Reads what a check needs; the app's one calls the engines (EnginesProbe), the tests a fake. */
fun interface NetworkProbe {
    suspend fun measure(check: Check, s: UserSettings, c: NetContext): Measure
}

/** RX-14..17: runs the checks of the items that are on, one probe each, in parallel, 15 s at most each. */
class NetworkChecker(private val probe: NetworkProbe, private val now: () -> Long = System::currentTimeMillis) {
    @Volatile private var lastAll = 0L

    /** RX-17: « Tout vérifier » at most once every 30 s; ms left before the next one, 0 when allowed. */
    fun waitBeforeAll(): Long = (lastAll + ALL_GAP_MS - now()).coerceAtLeast(0)

    suspend fun all(s: UserSettings, c: NetContext): List<CheckResult>? {
        if (waitBeforeAll() > 0) return null
        lastAll = now()
        return run(NetworkCatalog.items, s, c)
    }

    suspend fun run(items: List<NetItem>, s: UserSettings, c: NetContext): List<CheckResult> {
        val states = NetworkStates.all(s, c)
        val todo = items.filter { it.check != null }.distinctBy { it.check }
        return coroutineScope {
            todo.map { item -> async { one(item, states.getValue(item.id), s, c) } }.awaitAll()
        }
    }

    private suspend fun one(item: NetItem, st: ItemState, s: UserSettings, c: NetContext): CheckResult {
        val check = item.check!!
        // RX-16: nothing is tested when off or without effect; the reason is given instead.
        skipped(check, st)?.let { return it }
        val m = withTimeoutOrNull(CHECK_TIMEOUT_MS) { runCatching { probe.measure(check, s, c) }.getOrElse { Measure(error = it.message ?: it.javaClass.simpleName) } }
        return when {
            m == null -> CheckResult(check, Verdict.FAIL, "pas de réponse en ${CHECK_TIMEOUT_MS / 1000} s", "Réessaie dans un moment")
            m.error != null -> CheckResult(check, Verdict.FAIL, m.error)
            else -> Verdicts.of(check, s, c, m)
        }
    }

    private fun skipped(check: Check, st: ItemState): CheckResult? = when (st.kind) {
        StateKind.OFF -> CheckResult(check, Verdict.SKIPPED, "coupé, rien à vérifier")

        StateKind.NO_EFFECT -> {
            val remedy = when {
                st.reason?.contains("réseau local") == true -> Remedy.ALLOW_LOCAL_NETWORK
                st.reason?.contains("arrêtés") == true -> Remedy.START_NETWORKS
                else -> null
            }
            CheckResult(check, Verdict.SKIPPED, "sans effet : " + st.reason, remedy = remedy)
        }

        else -> null
    }

    companion object {
        const val CHECK_TIMEOUT_MS = 15_000L
        const val ALL_GAP_MS = 30_000L

        /** RX-18: every result in plain text, without any address, account or private name. */
        fun report(results: List<CheckResult>, s: UserSettings, c: NetContext): String {
            val states = NetworkStates.all(s, c)
            val byCheck = results.associateBy { it.check }
            val text = buildString {
                appendLine("Partage P2P · tous les réseaux")
                appendLine("Connexion : " + when { c.offline -> "aucune"; c.mobile -> "données mobiles"; else -> "Wi-Fi ou réseau illimité" } + if (c.vpn) " · VPN" else "")
                Family.entries.forEach { f ->
                    val items = NetworkCatalog.of(f)
                    if (items.isEmpty()) return@forEach
                    appendLine()
                    appendLine("== ${f.title}")
                    items.forEach { item ->
                        append("- ${item.title} : ${item.valueText(s)} · ${states[item.id]?.text}")
                        item.check?.let { ch -> byCheck[ch]?.let { append(" · vérification : ${it.text}") } }
                        appendLine()
                    }
                }
            }
            return ReportScrubber().scrub(text)
        }
    }
}

/** Small pure rules the probe uses, apart so they are tested on the JVM. */
object ProbeRules {
    /** The BitTorrent engine says it in its status lines (TorrentEngine.publishStatus); null: not said. */
    fun btFirewalled(details: List<String>): Boolean? = when {
        details.any { it.startsWith("Port entrant fermé") } -> true
        details.any { it.startsWith("Port entrant ouvert") } -> false
        else -> null
    }

    /** A global unicast IPv6 address (2000::/3): not loopback, link-local or unique local (fc00::/7). */
    fun isPublicIpv6(a: ByteArray): Boolean = a.size == 16 && (a[0].toInt() and 0xE0) == 0x20
}

/** The built-in router's state as numbers, to cross the binder between its process and the app's. */
object I2pStatusCodec {
    private const val SIZE = 12

    fun encode(st: fr.lillite.partage.i2p.I2pStatus?): LongArray = st?.let {
        longArrayOf(
            if (it.networkOk) 1 else 0, it.uptimeSeconds, it.inKBps, it.outKBps, it.inboundTunnels.toLong(), it.outboundTunnels.toLong(),
            it.transitTunnels.toLong(), it.tunnelSuccessPercent.toLong(), it.knownRouters.toLong(), if (it.samReady) 1 else 0, it.received, it.sent,
        )
    } ?: LongArray(0)

    /** Null while the router is not up yet (an empty or short array). */
    fun decode(v: LongArray?): fr.lillite.partage.i2p.I2pStatus? = if (v == null || v.size < SIZE) null else fr.lillite.partage.i2p.I2pStatus(
        networkOk = v[0] == 1L, uptimeSeconds = v[1], inKBps = v[2], outKBps = v[3], inboundTunnels = v[4].toInt(), outboundTunnels = v[5].toInt(),
        transitTunnels = v[6].toInt(), tunnelSuccessPercent = v[7].toInt(), knownRouters = v[8].toInt(), samReady = v[9] == 1L, received = v[10], sent = v[11],
    )
}
