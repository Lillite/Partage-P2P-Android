package fr.lillite.partage.player.tv

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import fr.lillite.partage.core.cast.CastNet
import fr.lillite.partage.core.cast.Ssdp
import fr.lillite.partage.core.cast.UpnpRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.util.concurrent.ConcurrentHashMap

/**
 * LG-12, LG-13: the TVs of the network the phone is on. Chromecasts answer mDNS
 * (_googlecast._tcp, their name in the « fn » record), DLNA TVs answer an SSDP search for
 * MediaRenderer. Nothing is asked on a VPN interface; the search stops with the list.
 */
object TvFinder {
    private const val CAST_SERVICE = "_googlecast._tcp."
    private const val SSDP_ROUND_MS = 4_000L
    private const val SSDP_PAUSE_MS = 6_000L

    /** The emulator's only network may be a mobile one: the emulator test lets it through, the app never. */
    @Volatile internal var anyNetworkForTests = false

    /**
     * The phone's Wi-Fi and Ethernet addresses (a mobile network never has a TV), VPN ones marked
     * (CastNet never uses them). Each carries its network: every socket to a TV is bound to it,
     * or Android would send it into the VPN whatever its source address (LG-14, LG-20).
     */
    fun interfaces(context: Context): List<CastNet.Iface> {
        val found = networkInterfaces(context)
        // airplane mode in the emulator tests: 127.0.0.2 stands for the local network (CastNet.loopbackTvForTests)
        val lan = found.any { !it.vpn && it.address is java.net.Inet4Address && !it.address.isLoopbackAddress }
        if (!CastNet.loopbackTvForTests || lan) return found
        return found + CastNet.Iface("lo", java.net.InetAddress.getByAddress(byteArrayOf(127, 0, 0, 2)), 8, vpn = false)
    }

    private fun networkInterfaces(context: Context): List<CastNet.Iface> {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return emptyList()

        @Suppress("DEPRECATION") // allNetworks: the only list of every network on Android 9 to 11
        val all = cm.allNetworks
        return all.flatMap { n ->
            val caps = cm.getNetworkCapabilities(n) ?: return@flatMap emptyList()
            val vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            val lan = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            if (!lan && !vpn && !anyNetworkForTests) return@flatMap emptyList()
            val lp = cm.getLinkProperties(n) ?: return@flatMap emptyList()
            // a VPN that forbids bypassing refuses any socket bound to another network (EPERM):
            // then sockets stay unbound, and reaches() says whether that VPN lets the LAN through
            val bound = vpn || runCatching { n.socketFactory.createSocket().close() }.isSuccess
            lp.linkAddresses.map {
                if (bound) {
                    CastNet.Iface(
                        lp.interfaceName.orEmpty(), it.address, it.prefixLength, vpn,
                        sockets = n.socketFactory,
                        bindUdp = { s -> n.bindSocket(s) },
                        open = { u -> n.openConnection(u) },
                    )
                } else {
                    CastNet.Iface(lp.interfaceName.orEmpty(), it.address, it.prefixLength, vpn, bound = false)
                }
            }
        }
    }

    /**
     * LG-14, LG-20: [i] can reach [a] without the VPN. True when its sockets are bound to the
     * network, or when no VPN routes [a] (a VPN that excludes the local network): the most precise
     * route of each VPN decides, an excluded one (Android 13 and later) letting it through.
     */
    fun reaches(context: Context, i: CastNet.Iface, a: java.net.InetAddress): Boolean {
        if (i.bound) return true
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false

        @Suppress("DEPRECATION") // allNetworks: the only list of every network on Android 9 to 11
        val all = cm.allNetworks
        return all.none { n ->
            cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true &&
                cm.getLinkProperties(n)?.routes.orEmpty().filter { it.matches(a) }.maxByOrNull { it.destination.prefixLength }
                    ?.let { r -> android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU || r.type == android.net.RouteInfo.RTN_UNICAST } == true
        }
    }

    /** The TVs found so far, updated as they answer, while collected. */
    fun find(context: Context): Flow<List<TvDevice>> = callbackFlow {
        val found = ConcurrentHashMap<String, TvDevice>()
        fun publish() {
            trySend(found.values.sortedBy { it.name.lowercase() })
        }
        val wifi = context.applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)
        val lock = wifi?.createMulticastLock("partage-tele")?.apply {
            setReferenceCounted(false)
            acquire()
        }
        val nsd = context.getSystemService(NsdManager::class.java)
        val resolver = CastResolver(nsd) { d ->
            found[d.id] = d
            publish()
        }
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onServiceFound(info: NsdServiceInfo) = resolver.add(info)
            override fun onServiceLost(info: NsdServiceInfo) {
                found.values.removeAll { it.kind == TvDevice.Kind.CHROMECAST && it.service == info.serviceName }
                publish()
            }
        }
        runCatching { nsd?.discoverServices(CAST_SERVICE, NsdManager.PROTOCOL_DNS_SD, listener) }
        publish()
        launch(Dispatchers.IO) {
            while (isActive) {
                val group = java.net.InetAddress.getByName(Ssdp.GROUP)
                val locals = interfaces(context).filter { !it.vpn && it.address is Inet4Address && !it.address.isLoopbackAddress && reaches(context, it, group) }
                for (i in locals) {
                    runCatching { Ssdp.discover(i.address, SSDP_ROUND_MS.toInt(), bind = i.bindUdp) }.getOrDefault(emptyList()).forEach { a ->
                        if (found.containsKey(a.usn)) return@forEach
                        describe(a, i)?.let {
                            found[it.id] = it
                            publish()
                        }
                    }
                }
                delay(SSDP_PAUSE_MS)
            }
        }
        awaitClose {
            runCatching { nsd?.stopServiceDiscovery(listener) }
            runCatching { lock?.release() }
        }
    }.flowOn(Dispatchers.Main)

    private fun describe(a: Ssdp.Answer, i: CastNet.Iface): TvDevice? = runCatching {
        val xml = TvHttp.get(a.location, i.open)
        val r = UpnpRenderer.fromDescription(a.location, xml, UpnpRenderer.Http.over(open = i.open)) ?: return null
        TvDevice(a.usn.ifEmpty { a.location }, r.name.ifBlank { a.from.hostAddress.orEmpty() }, TvDevice.Kind.DLNA, a.from, java.net.URI(a.location).port, a.location)
    }.getOrNull()

    /** The renderer of a DLNA TV, its description read again (it may have changed address). */
    suspend fun renderer(d: TvDevice, i: CastNet.Iface): UpnpRenderer = withContext(Dispatchers.IO) {
        val loc = requireNotNull(d.location) { "télé DLNA sans description" }
        requireNotNull(UpnpRenderer.fromDescription(loc, TvHttp.get(loc, i.open), UpnpRenderer.Http.over(open = i.open))) { "cette télé ne lit plus de fichiers" }
    }
}

/** mDNS answers resolved one at a time (Android before 14 refuses two resolutions at once). */
private class CastResolver(private val nsd: NsdManager?, private val onTv: (TvDevice) -> Unit) {
    private val queue = ArrayDeque<NsdServiceInfo>()
    private var busy = false

    @Synchronized fun add(info: NsdServiceInfo) {
        queue.addLast(info)
        next()
    }

    @Synchronized private fun next() {
        val manager = nsd
        if (busy || manager == null) return
        val info = queue.removeFirstOrNull() ?: return
        busy = true
        @Suppress("DEPRECATION") // resolveService works on every Android from 9; its replacement needs Android 14
        runCatching {
            manager.resolveService(
                info,
                object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = done()
                    override fun onServiceResolved(s: NsdServiceInfo) {
                        tv(s)?.let(onTv)
                        done()
                    }
                },
            )
        }.onFailure { done() }
    }

    @Synchronized private fun done() {
        busy = false
        next()
    }

    @Suppress("DEPRECATION") // host: the only address field before Android 14
    private fun tv(s: NsdServiceInfo): TvDevice? {
        val host = s.host ?: return null
        if (!CastNet.isTv(host)) return null
        fun txt(k: String) = s.attributes[k]?.let { String(it, Charsets.UTF_8) }
        val id = txt("id") ?: s.serviceName
        return TvDevice(id, txt("fn") ?: s.serviceName, TvDevice.Kind.CHROMECAST, host, s.port, model = txt("md"), service = s.serviceName)
    }
}
