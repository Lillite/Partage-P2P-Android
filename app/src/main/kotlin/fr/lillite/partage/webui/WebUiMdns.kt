package fr.lillite.partage.webui

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import fr.lillite.partage.core.Journal
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * LE-12: the web interface announced on the local network by mDNS/DNS-SD (« Partage P2P »,
 * _http._tcp or _https._tcp, attributes path, version and api), so that a computer or an app finds
 * it without typing an address. Android may rename it (« Partage P2P (2) ») when the name is taken:
 * [name] is the name it really got.
 */
class WebUiMdns(context: Context, private val version: String) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private var listener: NsdManager.RegistrationListener? = null
    private var announced: Pair<Int, Boolean>? = null
    private val _name = MutableStateFlow<String?>(null)

    /** The name the network knows the phone by, null while not announced. */
    val name: StateFlow<String?> = _name

    /** Why the last announce did not happen (Android's code, or the error), null when it did or is under way. */
    @Volatile var problem: String? = null
        private set

    /**
     * The announce is asked of Android and neither accepted nor refused yet: Android keeps it until a
     * network that carries multicast comes up (a phone with no Wi-Fi, an emulator with no network).
     */
    val waiting: Boolean get() = listener != null && _name.value == null && problem == null

    @Synchronized fun announce(port: Int, https: Boolean) {
        if (announced == port to https && listener != null) return
        stop()
        val info = NsdServiceInfo().apply {
            serviceName = SERVICE_NAME
            serviceType = if (https) "_https._tcp" else "_http._tcp"
            this.port = port
            setAttribute("path", "/")
            setAttribute("version", version)
            setAttribute("api", "qbittorrent-2.16.2")
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) {
                problem = null
                _name.value = i.serviceName
            }

            override fun onRegistrationFailed(i: NsdServiceInfo, error: Int) {
                _name.value = null
                problem = "refusée par Android (code $error)"
                Journal.w(TAG, "Annonce mDNS refusée par Android (code $error)")
            }

            override fun onServiceUnregistered(i: NsdServiceInfo) {
                _name.value = null
            }

            override fun onUnregistrationFailed(i: NsdServiceInfo, error: Int) = Unit
        }
        if (nsd == null) {
            problem = "aucun service NSD sur cet appareil"
            return
        }
        problem = null
        runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l) }
            .onSuccess {
                listener = l
                announced = port to https
            }
            .onFailure {
                problem = it.message ?: it.javaClass.simpleName
                Journal.w(TAG, "Annonce mDNS impossible", it)
            }
    }

    @Synchronized fun stop() {
        listener?.let { l -> runCatching { nsd?.unregisterService(l) } }
        listener = null
        announced = null
        _name.value = null
    }

    companion object {
        const val SERVICE_NAME = "Partage P2P"
        private const val TAG = "Interface web"
    }
}
