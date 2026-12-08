package fr.lillite.partage

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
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

    private val _link = MutableStateFlow(Link.NONE)
    val link: StateFlow<Link> = _link.asStateFlow()

    override fun onCreate() {
        super.onCreate()
        crashes = CrashReports(this).also { it.install() }
        prefs = Prefs(this)
        engines = Engines(this, prefs)
        watchNetwork()
    }

    /** Adapts the engines to the active link: full speed on Wi-Fi, lighter on mobile data. */
    private fun watchNetwork() {
        val cm = getSystemService(ConnectivityManager::class.java)
        cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                val unmetered = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                val l = if (unmetered) Link.WIFI else Link.MOBILE
                if (_link.value != l) {
                    _link.value = l
                    engines.applyLink(l)
                }
            }

            override fun onLost(network: Network) {
                _link.value = Link.NONE
            }
        })
    }
}
