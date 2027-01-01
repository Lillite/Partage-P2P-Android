package fr.lillite.partage.networks

import android.content.Context
import android.content.Intent
import android.net.NetworkCapabilities
import android.provider.Settings
import androidx.core.net.toUri
import fr.lillite.partage.core.Elapsed
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.net.InternetCheck
import fr.lillite.partage.core.net.NoInternet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** PN-23: « Connecté, mais sans Internet », from what Android says of the network in use. */
class InternetWatch(private val scope: CoroutineScope, private val receiving: () -> Boolean) {
    private val check = InternetCheck()
    private val _state = MutableStateFlow<NoInternet?>(null)
    val state: StateFlow<NoInternet?> = _state.asStateFlow()
    private var looking: Job? = null

    fun changed(caps: NetworkCapabilities) {
        check.changed(
            validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            portal = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
            vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN), now = Elapsed.source(),
        )
        look()
    }

    fun lost() {
        check.lost()
        look()
    }

    /** Reads the state, and again a little later while Android has not found Internet. */
    @Synchronized private fun look() {
        looking?.cancel()
        read()
        looking = scope.launch {
            delay(InternetCheck.PATIENCE_MS + 100)
            while (check.state(Elapsed.source(), receiving = false) != null) {
                read()
                delay(LOOK_MS)
            }
            read()
        }
    }

    private fun read() {
        val now = check.state(Elapsed.source(), runCatching(receiving).getOrDefault(false))
        if (_state.value == now) return
        _state.value = now
        Journal.i("Connexion", when (now) {
            NoInternet.LOGIN -> "Connecté, mais ce Wi-Fi attend une connexion sur sa page"
            NoInternet.SILENT -> "Connecté, mais sans Internet"
            null -> "Internet est là"
        })
    }

    companion object {
        private const val LOOK_MS = 10_000L

        /** A plain page (no https): a Wi-Fi with a login page answers with that page instead. */
        private const val PLAIN_PAGE = "http://captive.apple.com/hotspot-detect.html"

        /** Opens the Wi-Fi's login page in the browser: Android's own window for it is closed to apps. */
        fun openLogin(context: Context) {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, PLAIN_PAGE.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                .onFailure { openWifi(context) }
        }

        fun openWifi(context: Context) {
            runCatching { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }
}
