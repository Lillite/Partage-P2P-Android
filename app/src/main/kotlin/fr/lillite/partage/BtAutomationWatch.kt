package fr.lillite.partage

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.BatteryManager
import androidx.core.app.NotificationCompat
import fr.lillite.partage.bittorrent.IpFilterParser
import fr.lillite.partage.bittorrent.MobileQuota
import fr.lillite.partage.bittorrent.NetworkLimits
import fr.lillite.partage.bittorrent.QuotaCount
import fr.lillite.partage.bittorrent.Superseded
import fr.lillite.partage.core.BackgroundErrors
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.decodeStored
import fr.lillite.partage.core.files.writeTextAtomically
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.io.File
import java.net.NetworkInterface
import java.time.LocalDate

/**
 * Lot 3b, the phone side of the BitTorrent automation: network, roaming, charger, call, monthly
 * mobile quota (LD-14 to LD-18), interfaces for the VPN cut (LD-30), country ranges from the GeoIP
 * base (LD-28), and the warnings « replaced by a newer version » (LD-7). Looked at every 5 s:
 * Android gives no callback for every one of these, and a look costs nothing.
 */
class BtAutomationWatch(private val context: Context, private val engines: Engines) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + BackgroundErrors.handler("BitTorrent"))
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val quotaFile = File(context.filesDir, "quota-bittorrent.json")

    private val _quota = MutableStateFlow(load())

    /** LD-16: bytes used on mobile data this period. */
    val quota: StateFlow<QuotaCount> = _quota

    /** LD-16, VT-T15: nothing more goes through the mobile data this month. */
    private val quotaFull get() = engines.btSettings().automation.quota.level(_quota.value.used) == MobileQuota.Level.REACHED

    fun start() {
        engines.mobileQuotaFull = { quotaFull }
        val t = engines.torrent
        t.knownCountries = { engines.ed2k.geoIp.codes() }
        t.countryRanges = { codes -> engines.ed2k.geoIp.ranges(codes).mapNotNull { IpFilterParser.parseLine(it) } }
        t.onSuperseded = { id, why -> notify(ID_SUPERSEDED + (id.hashCode() and 0xFFF), appText(R.string.uy_btautomationwatch_nouvelle_version_torrent), appText(R.string.em_libelle_valeur, nameOf(id), why)) }
        scope.launch { loop() }
    }

    private fun nameOf(id: String) = engines.torrent.torrents.value.firstOrNull { it.id == id }?.name ?: id

    private suspend fun loop() {
        var lastBytes = -1L
        var lastBeside = 0L
        var n = 0
        while (true) {
            runCatching {
                val app = context.applicationContext as PartageApp
                val link = app.link.value
                val mobile = link == Link.MOBILE
                val bytes = engines.torrent.stats.value.let { it.sessionDownload + it.sessionUpload }
                if (mobile && lastBytes in 0..bytes) count(bytes - lastBytes)
                lastBytes = bytes
                // VT-T15: the mobile data beside the Wi-Fi counts too; as the usual network, it is in [bytes] already
                val beside = engines.wifiAndMobile.carried.let { it.down + it.up }
                if (!mobile) count(beside - lastBeside, beside = true)
                lastBeside = beside
                // LD-16: a new period starts the count again even when nothing flows (paused at the quota)
                count(0)
                val a = engines.btSettings().automation
                val now = NetworkLimits.Now(
                    wifi = link == Link.WIFI, mobile = mobile, roaming = engines.roaming,
                    charging = charging(), inCall = inCall(a.network), quotaPaused = mobile && quotaFull,
                )
                engines.torrent.setPhoneState(now)
                engines.torrent.setInterfaces(interfaces())
                if (n % 120 == 60) checkFeeds()
            }.onFailure { if (n % 60 == 0) Journal.w(TAG, "Automatisation : ${it.message}") }
            n++
            delay(5_000)
        }
    }

    /** LD-16: adds bytes used on mobile data; warns once at the chosen share, and when reached. */
    private fun count(bytes: Long, beside: Boolean = false) {
        val q = engines.btSettings().automation.quota
        if (q.bytes <= 0 || bytes < 0) return
        val before = _quota.value
        var c = before.add(q, LocalDate.now(), bytes)
        if (c == before) return
        val level = q.level(c.used)
        if (level != MobileQuota.Level.OK && !c.warned) {
            c = c.copy(warned = true)
            val text = if (level == MobileQuota.Level.REACHED) {
                appText(R.string.uy_btautomationwatch_quota_atteint_bittorrent, q.periodStart(LocalDate.now()).plusMonths(1))
            } else {
                appText(R.string.uy_btautomationwatch_quota_mois_approche)
            }
            notify(ID_QUOTA, appText(R.string.uy_btautomationwatch_donnees_mobiles_quota, c.used * 100 / q.bytes), text)
        }
        if (level == MobileQuota.Level.REACHED && before.used < q.bytes) {
            val text = if (beside) R.string.mm_notif_quota else R.string.uy_btautomationwatch_bittorrent_pause_donnees
            notify(ID_QUOTA, appText(R.string.uy_btautomationwatch_quota_donnees_mobiles), appText(text, q.periodStart(LocalDate.now()).plusMonths(1)))
        }
        _quota.value = c
        runCatching { quotaFile.writeTextAtomically(json.encodeToString(QuotaCount.serializer(), c)) }
    }

    /** LD-16: the count starts again now (button of the page). */
    fun resetQuota() {
        _quota.value = QuotaCount(engines.btSettings().automation.quota.periodStart(LocalDate.now()).toString(), 0, false)
        runCatching { quotaFile.delete() }
    }

    private fun load(): QuotaCount =
        runCatching { quotaFile.takeIf { it.isFile }?.let { json.decodeStored(QuotaCount.serializer(), it.readText(), it) } }.getOrNull() ?: QuotaCount()

    private fun charging(): Boolean {
        val i = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        return (i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
    }

    /**
     * LD-18: a call (no permission needed: the audio mode), or, when chosen, sound played by
     * another app (a video, music).
     */
    private fun inCall(n: NetworkLimits): Boolean {
        val am = context.getSystemService(AudioManager::class.java) ?: return false
        val call = am.mode == AudioManager.MODE_IN_CALL || am.mode == AudioManager.MODE_IN_COMMUNICATION
        return call || (n.duringMedia && am.isMusicActive)
    }

    /** LD-30: names and addresses of the interfaces that are up. */
    private fun interfaces(): Set<String> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp }.flatMap { i ->
            listOf(i.name) + i.inetAddresses.toList().mapNotNull { it.hostAddress?.substringBefore('%') }
        }.toSet()
    }.getOrDefault(emptySet())

    /** LD-7: an item of the feeds that is a newer version of a torrent being shared or downloaded. */
    private fun checkFeeds() {
        if (!engines.btSettings().automation.supersededWarnings) return
        val items = engines.rss.items.values.flatten().map { it.title }.distinct()
        if (items.isEmpty()) return
        val torrents = engines.torrent.torrents.value
        val newer = Superseded.newerOf(torrents.map { it.name }, items)
        for (t in torrents) newer[t.name]?.let { engines.torrent.markSupersededOnce(t.id, "Le flux propose « $it »") }
    }

    private fun notify(id: Int, title: String, text: String) = runCatching {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return@runCatching
        nm.createNotificationChannel(NotificationChannel(CHANNEL, appText(R.string.uy_btautomationwatch_automatisation_bittorrent), NotificationManager.IMPORTANCE_DEFAULT))
        val open = Intent(context, MainActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .setAction("fr.lillite.partage.bt.AUTO.$id").putExtra(TransferNotifications.EXTRA_TAB, Tabs.TORRENTS)
        val pi = PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(TAG_NOTIF, id, NotificationCompat.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pi).setAutoCancel(true).build())
    }

    companion object {
        private const val TAG = "BitTorrent"
        private const val TAG_NOTIF = "bittorrent"
        private const val CHANNEL = "bt-automatisation"
        private const val ID_QUOTA = 7301
        private const val ID_SUPERSEDED = 7400
    }
}
