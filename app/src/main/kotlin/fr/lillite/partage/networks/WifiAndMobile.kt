package fr.lillite.partage.networks

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import android.telephony.TelephonyManager
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import fr.lillite.partage.MainActivity
import fr.lillite.partage.R
import fr.lillite.partage.UserSettings
import fr.lillite.partage.bittorrent.TorrentEngine
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.net.LimitNotices
import fr.lillite.partage.core.net.MobileBudget
import fr.lillite.partage.core.net.MobileNetwork
import fr.lillite.partage.core.net.PathGain
import fr.lillite.partage.core.net.SecondPath
import fr.lillite.partage.core.net.SecondPathEngine
import fr.lillite.partage.core.net.SecondPathFacts
import fr.lillite.partage.core.net.SecondPathHold
import fr.lillite.partage.core.net.SecondPathPilot
import fr.lillite.partage.core.net.SecondPathState
import fr.lillite.partage.core.stats.TrafficHistory
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * VT-T15: BitTorrent on the Wi-Fi and on the mobile data at the same time. The rules are in core
 * ([SecondPathPilot]); here are the phone's answers, the request for its mobile network, the
 * saved counts and the notification. Nothing runs while the setting is off.
 */
class WifiAndMobile(
    private val context: Context,
    private val settings: StateFlow<UserSettings>,
    private val torrent: TorrentEngine,
    /** Why every network is stopped, null when they are not. */
    private val stopped: () -> String?,
    /** False once Android says the phone warms up. */
    private val cool: () -> Boolean,
    /** LD-16: BitTorrent's own monthly quota on mobile data is reached. */
    private val quotaFull: () -> Boolean,
    /** Any VPN of the phone; given by the tests, which have none. */
    private val vpn: (ConnectivityManager) -> Boolean = ::anyVpn,
) {
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val prefs = context.getSharedPreferences("second-reseau", Context.MODE_PRIVATE)

    private val engine = object : SecondPathEngine {
        override val counts: SecondPathEngine.Counts
            get() = torrent.secondPathCounts.let { SecondPathEngine.Counts(it.received, it.sent, it.peers, it.refused, it.totalReceived, it.totalPeers) }

        override fun use(path: SecondPath?) {
            if (path == null) {
                if (torrent.secondPath != null) leave()
                return
            }
            val next = path.copy(near = homeIpv6())
            if (next == torrent.secondPath) return
            if (next.network != torrent.secondPath?.network) Journal.i(TAG, "BitTorrent passe aussi par les données mobiles")
            torrent.useSecondPath(next)
        }
    }

    private fun leave() {
        Journal.i(TAG, "BitTorrent ne passe plus que par le réseau habituel")
        torrent.dropSecondPath()
    }

    private val pilot by lazy {
        SecondPathPilot(
            facts = ::facts,
            limits = { settings.value.let { it.mobileBesideDayGo * MO_PER_GO to it.mobileBesideMonthGo * MO_PER_GO } },
            engine = engine,
            mobile = CellularNetwork(cm) { step() },
            budget = MobileBudget(MobileBudget.State.of(prefs.getString(USED, "").orEmpty())),
            notices = LimitNotices(prefs.getStringSet(TOLD, emptySet()).orEmpty().toSet()),
            save = { used, told ->
                prefs.edit {
                    putString(USED, used.toString())
                    putStringSet(TOLD, told)
                }
            },
            tell = ::notifyLimit,
            clock = SystemClock::elapsedRealtime,
            trouble = { Journal.w(TAG, "Arrêté : ${it.message}") },
        )
    }

    val state: StateFlow<SecondPathState> get() = pilot.state

    fun start(scope: CoroutineScope) {
        scope.launch(Dispatchers.IO) {
            settings.map { it.wifiAndMobile }.distinctUntilChanged().collectLatest { on ->
                pilot.switched()
                while (on) {
                    delay(EVERY_MS)
                    step()
                }
            }
        }
    }

    /** At once when a VPN comes up or the network changes; every two seconds otherwise. */
    fun step() {
        // a VPN: left before anything that could wait (another step, the engine starting again)
        if (torrent.secondPath != null && runCatching { vpn(cm) }.getOrDefault(true)) leave()
        pilot.step()
    }

    /** These two wait for the engine: never on the main thread. */
    fun measure(): Boolean = pilot.measure()

    fun stopMeasure() = pilot.stopMeasure()

    /** What the mobile network carried since the app started; the engine's own totals count it as Wi-Fi. Never goes back. */
    val carried: TrafficHistory.Total get() = pilot.carried.let { (down, up) -> TrafficHistory.Total(down, up) }

    private fun facts(): SecondPathFacts {
        val s = settings.value
        if (!s.wifiAndMobile) return SecondPathFacts(on = false)
        val usual = cm.getNetworkCapabilities(cm.activeNetwork)
        val battery = context.getSystemService(BatteryManager::class.java)
        return SecondPathFacts(
            on = true,
            vpn = vpn(cm),
            killSwitch = stopped() != null,
            wifiOnly = s.wifiOnly,
            ownRoute = torrent.hasOwnRoute,
            onWifi = usual != null && usual.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
                (usual.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || usual.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)),
            roaming = context.getSystemService(TelephonyManager::class.java)?.isNetworkRoaming == true,
            quotaFull = quotaFull(),
            hot = !cool() || tooWarmBattery(),
            batteryPercent = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
            charging = battery.isCharging,
            dataSaver = cm.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED,
            work = torrent.secondPathHasWork(),
        )
    }

    /** Android 9 says nothing of the phone's heat: the battery's stands for it. */
    private fun tooWarmBattery(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return false
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return false
        return battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) >= WARM_BATTERY
    }

    /** The phone's own IPv6 addresses on the usual network, for the engine to know the home's prefix. */
    private fun homeIpv6(): List<String> = cm.getLinkProperties(cm.activeNetwork)?.linkAddresses.orEmpty().map { it.address }.globalIpv6()

    private fun notifyLimit(hold: SecondPathHold) {
        Journal.i(TAG, "Limite ${if (hold == SecondPathHold.DAY_LIMIT) "du jour" else "du mois"} atteinte : suite en Wi-Fi seul")
        runCatching {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, appText(R.string.mm_titre), NotificationManager.IMPORTANCE_DEFAULT))
            val open = PendingIntent.getActivity(
                context, NOTIFY_ID, Intent(context, MainActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val text = appText(if (hold == SecondPathHold.DAY_LIMIT) R.string.mm_notif_jour else R.string.mm_notif_mois)
            nm.notify(
                NOTIFY_ID,
                NotificationCompat.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download_done).setContentTitle(appText(R.string.mm_notif_titre))
                    .setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text)).setContentIntent(open).setAutoCancel(true).build(),
            )
        }.onFailure { Journal.w(TAG, "Notification de la limite : ${it.message}") }
    }

    /** E5: the lines of the diagnostic (French, like the rest of the report); none while off and never used. */
    fun report(): List<String> {
        val s = settings.value
        val now = state.value
        if (!s.wifiAndMobile && now.used.monthBytes == 0L) return emptyList()
        return listOf(
            "Wi-Fi et données mobiles ensemble : ${now.hold ?: "en service"} ; Wi-Fi ${Format.rate(now.wifiRate)}, mobile ${Format.rate(now.mobileRate)} ; " +
                "${now.peers} connexions mobiles (part visée ${now.share} %), ${now.refused} refusées par Android",
            "Données mobiles à côté du Wi-Fi : ${Format.size(now.used.dayBytes)} aujourd'hui (limite ${s.mobileBesideDayGo} Go), " +
                "${Format.size(now.used.monthBytes)} ce mois (limite ${s.mobileBesideMonthGo} Go)",
        ) + when (val g = now.gain) {
            is PathGain.State.Done -> listOf("Gain mesuré : ${Format.rate(g.wifiRate)} en Wi-Fi seul, ${Format.rate(g.bothRate)} avec les deux (${g.gain ?: "?"} %)")
            is PathGain.State.Stopped -> listOf("Mesure du gain arrêtée : ${g.why ?: if (g.fewMobile) "trop peu de sources par le mobile" else "pas assez de débit"}")
            else -> emptyList()
        }
    }

    private companion object {
        const val TAG = "Wi-Fi et mobile"
        const val EVERY_MS = 2_000L
        const val MO_PER_GO = 1_000
        const val USED = "utilise"
        const val TOLD = "dit"
        const val CHANNEL = "wifi-et-mobile"
        const val NOTIFY_ID = 7952

        /** Tenths of a degree: 43 °C. */
        const val WARM_BATTERY = 430
    }
}

/** Any VPN of the phone, also one that is not (yet) the usual network or that leaves this app out. */
@Suppress("DEPRECATION") // allNetworks: a callback would come after the first connections
private fun anyVpn(cm: ConnectivityManager): Boolean =
    cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }

/** Without the zone Android may add (« %rmnet0 »), which the engine does not read. */
private fun List<InetAddress>.globalIpv6(): List<String> =
    filter { it is Inet6Address && !it.isLinkLocalAddress && !it.isLoopbackAddress }.map { it.hostAddress.orEmpty().substringBefore('%') }

/** Android's mobile network, asked for beside the Wi-Fi; never one abroad (P5), never a VPN (P2). */
private class CellularNetwork(private val cm: ConnectivityManager, private val changed: () -> Unit) : MobileNetwork {
    private var callback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    override var path: SecondPath? = null
        private set

    @Synchronized override fun request() {
        if (callback != null) return
        val asked = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING)
            .build()
        val c = Watch()
        cm.requestNetwork(asked, c)
        callback = c
        Journal.i("Wi-Fi et mobile", "Réseau mobile demandé à Android")
    }

    @Synchronized override fun release() {
        val c = callback ?: return
        callback = null
        path = null
        runCatching { cm.unregisterNetworkCallback(c) }
        Journal.i("Wi-Fi et mobile", "Réseau mobile rendu")
    }

    private inner class Watch : ConnectivityManager.NetworkCallback() {
        // always follows onAvailable, with the addresses the engine must know
        override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) {
            val a = lp.linkAddresses.map { it.address }
            // 464XLAT: an operator in IPv6 only still carries IPv4, on an interface Android stacks on this one
            val v4 = a.any { it is Inet4Address } || lp.routes.any { it.isDefaultRoute && it.destination.address is Inet4Address } || lp.hasNat64()
            val v6 = a.globalIpv6()
            keep(SecondPath(network.networkHandle.toString(), v4, v6.isNotEmpty(), own = a.filterIsInstance<Inet4Address>().map { it.hostAddress.orEmpty() } + v6))
        }

        override fun onLost(network: Network) {
            if (path?.network == network.networkHandle.toString()) keep(null)
        }

        private fun keep(next: SecondPath?) {
            synchronized(this@CellularNetwork) { if (callback === this) path = next else return }
            changed()
        }
    }

    /** Before Android 11 only the interface that carries it tells: « v4- » before the name of this one. */
    private fun LinkProperties.hasNat64(): Boolean = (Build.VERSION.SDK_INT >= 30 && nat64Prefix != null) ||
        runCatching { NetworkInterface.getByName("v4-$interfaceName")?.isUp == true }.getOrDefault(false)
}
