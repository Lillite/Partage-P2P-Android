package fr.lillite.partage

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import fr.lillite.partage.core.Journal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class Link { NONE, WIFI, MOBILE }

class PartageApp : Application() {
    lateinit var prefs: Prefs
        private set
    lateinit var engines: Engines
        private set
    lateinit var crashes: CrashReports
        private set

    /** Background work that must outlive a screen: engine calls that can wait on the session lock. */
    val io: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _link = MutableStateFlow(Link.NONE)
    val link: StateFlow<Link> = _link.asStateFlow()

    override fun onCreate() {
        super.onCreate()
        Journal.open(java.io.File(filesDir, "journal"), freeSpace = { filesDir.usableSpace })
        crashes = CrashReports(this).also { it.install() }
        prefs = Prefs(this)
        Journal.level = if (prefs.settings.value.detailedLog) Journal.Level.DEBUG else Journal.Level.INFO
        Journal.i("Appli", "Lancement · ${crashes.describeApp()}")
        CoroutineScope(SupervisorJob() + Dispatchers.Default).let { scope ->
            prefs.settings.map { it.detailedLog }.distinctUntilChanged().onEach {
                Journal.level = if (it) Journal.Level.DEBUG else Journal.Level.INFO
            }.launchIn(scope)
        }
        engines = Engines(this, prefs)
        engines.torrent.startPaused = crashes.abnormalExit
        engines.onStartFailure = { name, e -> crashes.record("demarrage-$name", e) }
        crashes.context = { fr.lillite.partage.diag.ReportContext.build(this) }
        fr.lillite.partage.diag.AppWatch.install(this)
        watchSettings()
        watchNetwork()
    }

    /** Every settings change goes to the log (JR-21): names, and values of numbers and switches only. */
    private fun watchSettings() {
        var before = prefs.settings.value
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            prefs.settings.collect { now ->
                if (now != before) {
                    val changes = runCatching { fr.lillite.partage.diag.ReportContext.diff(before, now) }.getOrDefault(emptyList())
                    if (changes.isNotEmpty()) Journal.i("Réglages", "Modifiés : " + changes.joinToString())
                    before = now
                }
            }
        }
    }

    /** Adapts the engines to the active link: full speed on Wi-Fi, lighter on mobile data. */
    @Volatile private var lastVpn: Boolean? = null

    private fun watchNetwork() {
        val cm = getSystemService(ConnectivityManager::class.java)
        cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                val unmetered = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                val l = if (unmetered) Link.WIFI else Link.MOBILE
                val roaming = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING)
                if (engines.roaming != roaming) {
                    Journal.i("Connexion", if (roaming) "Itinérance : limites eMule d'itinérance" else "Fin de l'itinérance")
                    engines.roaming = roaming
                }
                val vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                // JR-40: a VPN that drops while something downloads.
                if (lastVpn == true && !vpn && engines.transfers.value.any { it.state == fr.lillite.partage.core.TransferState.DOWNLOADING }) {
                    Journal.anomaly("VPN coupé", "vpn", "Le VPN s'est coupé pendant un téléchargement : le trafic passe maintenant sans lui")
                }
                lastVpn = vpn
                if (_link.value != l) {
                    Journal.i("Connexion", "Réseau par défaut : $l (VPN ${caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)})")
                    _link.value = l
                    engines.applyLink(l)
                }
            }

            override fun onLost(network: Network) {
                Journal.w("Connexion", "Plus de réseau")
                _link.value = Link.NONE
            }
        })
    }
}
