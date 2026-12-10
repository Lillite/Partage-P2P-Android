package fr.lillite.partage

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import fr.lillite.partage.bittorrent.BtInsights
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.MetricHistory
import fr.lillite.partage.core.VolumeBook
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * What the BitTorrent tab needs to keep running while no screen is open (lot 1a): the
 * graphs' history (LA-8), the volumes per day and month (LA-10), the notifications of a
 * finished torrent, an error and a full storage (LA-4), and the units chosen (LA-21).
 * It only reads the engine.
 */
class BtMonitor(private val context: Context, private val engines: Engines, private val link: () -> Link) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val settings get() = engines.prefs.settings.value

    val history = MetricHistory(SERIES)
    val volumes = VolumeBook()

    private val historyFile = File(context.filesDir, "bt-graphes.json")
    private val volumesFile = File(context.filesDir, "bt-volumes.json")

    /** Torrents seen unfinished during this run: only those are announced as finished. */
    private val seenIncomplete = HashSet<String>()
    private val announced = HashSet<String>()
    private var lastDown = -1L
    private var lastUp = -1L

    fun start() {
        // Units of the whole app (LA-21).
        engines.prefs.settings.map { it.btTab.sizeUnits to it.btTab.bitRates }.distinctUntilChanged().onEach { (u, b) ->
            Format.sizeUnits = runCatching { Format.Units.valueOf(u) }.getOrDefault(Format.Units.CLASSIC)
            Format.bitRates = b
        }.launchIn(scope)
        scope.launch {
            // read before the first sample, on the same coroutine, so that nothing is added meanwhile
            withContext(Dispatchers.IO) {
                runCatching { if (settings.btTab.keepGraphs && historyFile.isFile) history.load(historyFile.readText()) }
                runCatching { if (volumesFile.isFile) volumes.load(volumesFile.readText()) }
            }
            var n = 0
            while (isActive) {
                delay(SAMPLE_MS)
                runCatching { sample(System.currentTimeMillis()) }.onFailure { if (n % 60 == 0) Journal.w(TAG, "Mesure des graphiques impossible", it) }
                if (++n % 6 == 0) save()
            }
        }
        engines.torrent.torrents.onEach { list -> runCatching { finished(list) } }.launchIn(scope)
        engines.torrent.insights.events.onEach { e -> runCatching { error(e) } }.launchIn(scope)
        engines.torrent.lowSpace.distinctUntilChanged().onEach { low -> if (low) runCatching { diskFull() } }.launchIn(scope)
    }

    private fun sample(now: Long) {
        val s = engines.torrent.stats.value
        val c = engines.torrent.insights.counters.value
        val running = engines.torrent.status.value.running
        // Volumes from the session totals: a restart of the session starts them again from 0.
        if (lastDown in 0..s.sessionDownload && lastUp in 0..s.sessionUpload) {
            volumes.add(now, s.sessionDownload - lastDown, s.sessionUpload - lastUp, link() == Link.MOBILE)
        }
        lastDown = s.sessionDownload; lastUp = s.sessionUpload
        if (!running) return
        history.add(now, listOf(
            s.downloadRate, s.uploadRate,
            (c["peer.num_peers_connected"] ?: s.peers.toLong()),
            (c["dht.dht_nodes"] ?: s.dhtNodes),
            (c["disk.queued_write_bytes"] ?: 0L),
        ))
    }

    fun save() {
        runCatching {
            // LA-8: the graphs survive a restart only if the user keeps them
            if (settings.btTab.keepGraphs) { val tmp = File(historyFile.path + ".tmp"); tmp.writeText(history.toJson()); tmp.renameTo(historyFile) }
            else historyFile.delete()
            val tmp2 = File(volumesFile.path + ".tmp"); tmp2.writeText(volumes.toJson()); tmp2.renameTo(volumesFile)
        }.onFailure { Journal.w(TAG, "Graphiques non enregistrés", it) }
    }

    // ---- Notifications (LA-4) ----

    private fun finished(list: List<fr.lillite.partage.bittorrent.BtTorrent>) {
        list.forEach { t ->
            if (t.progress < 1f) { seenIncomplete += t.id; announced -= t.id }
            else if (t.id in seenIncomplete && t.id !in announced && t.totalWanted > 0) {
                announced += t.id
                seenIncomplete -= t.id
                if (settings.btTab.notifyFinished) notify(
                    3000 + (t.id.hashCode() and 0x3FF), "Téléchargement terminé", "${t.name} · ${Format.size(t.totalWanted)}",
                    library = true,
                )
            }
        }
    }

    private fun error(e: BtInsights.Event) {
        if (!settings.btTab.notifyError) return
        when (e) {
            is BtInsights.Event.TorrentError -> {
                val name = engines.torrent.torrents.value.firstOrNull { it.id == e.torrentId }?.name ?: return
                notify(3500 + (e.torrentId.hashCode() and 0x3FF), "Torrent en erreur", "$name : ${e.message}" + if (e.file.isNotBlank()) " (${e.file.substringAfterLast('/')})" else "", library = false)
            }
        }
    }

    private fun diskFull() {
        if (!settings.btTab.notifyDiskFull) return
        notify(3999, "Stockage presque plein", "Les téléchargements BitTorrent sont suspendus (le partage continue) : libère de la place ou change de dossier.", library = false)
    }

    private fun notify(id: Int, title: String, text: String, library: Boolean) = runCatching {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return@runCatching
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Événements BitTorrent", NotificationManager.IMPORTANCE_DEFAULT))
        val open = Intent(context, MainActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(TransferNotifications.EXTRA_TAB, Tabs.TORRENTS)
        val pi = PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(if (library) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_sys_warning)
            .setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pi).setAutoCancel(true)
        if (library) {
            val files = Intent(context, MainActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(fr.lillite.partage.files.FilePipeline.EXTRA_LIBRARY, true)
            b.addAction(0, "Ouvrir", PendingIntent.getActivity(context, id + 1, files, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        }
        // CF-71: in discreet mode the lock screen does not show the torrent's name.
        if (settings.privateLockScreen) b.setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(NotificationCompat.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download_done).setContentTitle(title).build())
        QuietHours.apply(context, settings, b, "événement(s) BitTorrent")
        nm.notify(id, b.build())
    }

    companion object {
        private const val TAG = "BitTorrent"
        const val CHANNEL = "bittorrent"
        const val SAMPLE_MS = 10_000L
        const val DOWN = "reception"
        const val UP = "envoi"
        const val PEERS = "pairs"
        const val DHT = "dht"
        const val DISK = "disque"
        val SERIES = listOf(DOWN, UP, PEERS, DHT, DISK)
    }
}
