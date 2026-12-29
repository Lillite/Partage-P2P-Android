package fr.lillite.partage.networks

import fr.lillite.partage.R
import fr.lillite.partage.UserSettings
import fr.lillite.partage.bittorrent.PublicTrackers
import fr.lillite.partage.bittorrent.i2p.I2pDhtService
import fr.lillite.partage.core.BackgroundErrors
import fr.lillite.partage.core.ReportScrubber
import fr.lillite.partage.ed2k.Ed2kState
import fr.lillite.partage.ed2k.PortTestResult
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/** RX-15: the outcome of one « Vérifier », in words. */
enum class Verdict(@androidx.annotation.StringRes private val labelRes: Int) {
    OK(R.string.rx_networkchecks_reussi), WARN(R.string.rx_networkchecks_surveiller), FAIL(R.string.rx_networkchecks_echoue), SKIPPED(R.string.rx_networkchecks_non_teste);

    /** Lot L3: read in the app's language when shown. */
    val label: String get() = appText(labelRes)
}

/** A button next to a result, when something can be done about it (RX-15). */
enum class Remedy(@androidx.annotation.StringRes private val labelRes: Int) {
    ALLOW_LOCAL_NETWORK(R.string.rx_networkchecks_autoriser_reseau_local),
    START_NETWORKS(R.string.rx_networkchecks_demarrer_reseaux),
    APPLY_NOW(R.string.rx_networkchecks_appliquer_maintenant),
    RECHECK_KAD(R.string.rx_networkchecks_refaire_test_kad),
    OPEN_EMULE(R.string.rx_networkchecks_reglages_emule),
    OPEN_I2P(R.string.rx_networkchecks_reglages),
    OPEN_PROTECTION(R.string.rx_networkchecks_protection),
    OPEN_WEB_UI(R.string.rx_networkchecks_reglages_interface_web),
    ;

    /** Lot L3: read in the app's language when shown. */
    val label: String get() = appText(labelRes)
}

/** The verdict of one item ([item], its id): items that share a [check] share its measure, never their verdict. */
data class CheckResult(val check: Check, val verdict: Verdict, val measured: String, val advice: String? = null, val remedy: Remedy? = null, val item: String = "") {
    val text: String get() = verdict.label + appText(R.string.rx_deux_points) + measured + (advice?.let { ". $it" } ?: "")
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
    /** RS-38: bootstrap nodes skipped at this start (still in the list). */
    val skippedRouters: List<String>? = null,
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

/**
 * RX-14..17: runs the checks of the items that are on, in parallel, [timeoutMs] at most each.
 * Items sharing a check share one measure, but each is skipped or not by its own state and gets
 * its own result ([CheckResult.item]).
 */
class NetworkChecker(
    private val probe: NetworkProbe,
    private val now: () -> Long = System::currentTimeMillis,
    private val timeoutMs: Long = CHECK_TIMEOUT_MS,
) {
    @Volatile private var lastAll = 0L

    /**
     * Where the measures run: apart from the caller, so a blocking call (DNS, socket, binder) that
     * ignores cancellation cannot hold the result past [timeoutMs]; it ends on its own, unread.
     */
    private val detached = CoroutineScope(SupervisorJob() + Dispatchers.IO + BackgroundErrors.handler("Réseaux"))

    /** RX-17: « Tout vérifier » and a whole family at most once every 30 s; ms left, 0 when allowed. */
    fun waitBeforeAll(): Long = (lastAll + ALL_GAP_MS - now()).coerceAtLeast(0)

    suspend fun all(s: UserSettings, c: NetContext): List<CheckResult>? = group(NetworkCatalog.items, s, c)

    /** A family's « Vérifier »: shares the 30 s gap with « Tout vérifier ». */
    suspend fun group(items: List<NetItem>, s: UserSettings, c: NetContext): List<CheckResult>? {
        if (waitBeforeAll() > 0) return null
        lastAll = now()
        return run(items, s, c, external = false)
    }

    /**
     * [external]: also the checks that ask a service outside (the eMule port test); only the
     * item's own button runs them (RX-17), never « Tout vérifier » nor a family.
     */
    suspend fun run(items: List<NetItem>, s: UserSettings, c: NetContext, external: Boolean = true): List<CheckResult> {
        val states = NetworkStates.all(s, c)
        val todo = items.filter { it.check != null }
        val skips = todo.associate { it.id to skipped(it, states.getValue(it.id), external) }
        val toMeasure = todo.filter { skips[it.id] == null }.mapNotNull { it.check }.distinct()
        val measured = coroutineScope { toMeasure.map { ch -> async { ch to one(ch, s, c) } }.awaitAll().toMap() }
        return todo.map { item -> (skips[item.id] ?: measured.getValue(item.check!!)).copy(item = item.id) }
    }

    private suspend fun one(check: Check, s: UserSettings, c: NetContext): CheckResult {
        val job = detached.async { runCatching { probe.measure(check, s, c) }.getOrElse { Measure(error = it.message ?: it.javaClass.simpleName) } }
        // cancelled too when the caller is (page model cleared), not only on time out
        val m = try { withTimeoutOrNull(timeoutMs) { job.await() } } finally { if (!job.isCompleted) job.cancel() }
        return when {
            m == null -> CheckResult(check, Verdict.FAIL, appText(R.string.rx_networkchecks_reponse, timeoutMs / 1000), appText(R.string.rx_networkchecks_reessaie_moment))
            m.error != null -> CheckResult(check, Verdict.FAIL, m.error)
            else -> Verdicts.of(check, s, c, m)
        }
    }

    /** RX-16: nothing is tested when off or without effect; the reason is given instead. */
    private fun skipped(item: NetItem, st: ItemState, external: Boolean): CheckResult? {
        val check = item.check!!
        return when {
            st.kind == StateKind.OFF -> CheckResult(check, Verdict.SKIPPED, appText(R.string.rx_networkchecks_coupe_rien_verifier))
            st.kind == StateKind.NO_EFFECT -> CheckResult(check, Verdict.SKIPPED, appText(R.string.rx_networkchecks_sans_effet) + st.reason, remedy = remedyFor(st.reason))
            !external && check in EXTERNAL -> CheckResult(check, Verdict.SKIPPED, appText(R.string.rx_networkchecks_test_interroge_service))
            else -> null
        }
    }

    /** NetworkStates' reasons that say « réseau local »: Android's refusal and « Wi-Fi only » (as before lot L3). */
    private val localNetworkReasons = listOf(R.string.rx_networkstates_android_refuse_acces, R.string.rx_networkstates_seulement_donnees_mobiles)

    private fun remedyFor(reason: String?): Remedy? = when {
        // the reasons are NetworkStates' own sentences, in the app's language (they used to be matched by words)
        reason in localNetworkReasons.map { appText(it) } -> Remedy.ALLOW_LOCAL_NETWORK

        reason == appText(R.string.rx_networkstates_reseaux_sont_arretes) -> Remedy.START_NETWORKS

        // an engine's own words, in French (Engines.kt: « … sont arrêtés jusqu'à son retour » when the VPN is down)
        reason?.contains("arrêtés") == true -> Remedy.START_NETWORKS

        else -> null
    }

    companion object {
        const val CHECK_TIMEOUT_MS = 15_000L
        const val ALL_GAP_MS = 30_000L

        /** Checks that reach a service outside the app (RX-17): the eMule port test, as in the eMule tab. */
        val EXTERNAL = setOf(Check.ED2K_PORTS)

        /** RX-18: every result in plain text, without any address, account or private name. */
        fun report(results: List<CheckResult>, s: UserSettings, c: NetContext): String {
            val states = NetworkStates.all(s, c)
            val byItem = results.associateBy { it.item }
            val text = buildString {
                appendLine(appText(R.string.rx_networkchecks_partage_tous_reseaux))
                val link = when {
                    c.offline -> appText(R.string.rx_networkchecks_aucune)
                    c.mobile -> appText(R.string.rx_networkchecks_donnees_mobiles)
                    else -> appText(R.string.rx_networkchecks_reseau_illimite)
                }
                appendLine(appText(R.string.rx_networkchecks_connexion) + link + if (c.vpn) appText(R.string.rx_networkchecks_vpn) else "")
                Family.entries.forEach { f ->
                    val items = NetworkCatalog.of(f)
                    if (items.isEmpty()) return@forEach
                    appendLine()
                    appendLine("== ${f.shownTitle}")
                    items.forEach { item ->
                        append("- " + item.shownTitle + appText(R.string.rx_deux_points) + "${item.shownValueText(s)} · ${states[item.id]?.text}")
                        byItem[item.id]?.let { append(appText(R.string.rx_networkchecks_verification, it.text)) }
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
            it.statusV4.toLong(), it.statusV6.toLong(), it.error.toLong(), if (it.offline) 1 else 0,
        )
    } ?: LongArray(0)

    /** Null while the router is not up yet (an empty or short array). */
    fun decode(v: LongArray?): fr.lillite.partage.i2p.I2pStatus? = if (v == null || v.size < SIZE) null else fr.lillite.partage.i2p.I2pStatus(
        networkOk = v[0] == 1L, uptimeSeconds = v[1], inKBps = v[2], outKBps = v[3], inboundTunnels = v[4].toInt(), outboundTunnels = v[5].toInt(),
        transitTunnels = v[6].toInt(), tunnelSuccessPercent = v[7].toInt(), knownRouters = v[8].toInt(), samReady = v[9] == 1L, received = v[10], sent = v[11],
        // CX-56: absent from a router of an older build (13th and 14th values): unknown
        statusV4 = v.getOrNull(12)?.toInt() ?: fr.lillite.partage.i2p.I2pStatus.UNKNOWN,
        statusV6 = v.getOrNull(13)?.toInt() ?: fr.lillite.partage.i2p.I2pStatus.UNKNOWN,
        // i2pd's RouterError and the network said to the router (15th and 16th values)
        error = v.getOrNull(14)?.toInt() ?: fr.lillite.partage.i2p.I2pStatus.ERROR_NONE,
        offline = v.getOrNull(15) == 1L,
    )
}
