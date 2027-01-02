package fr.lillite.partage

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import fr.lillite.partage.bittorrent.BtInsights
import fr.lillite.partage.core.BackgroundErrors
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.MetricHistory
import fr.lillite.partage.core.VolumeBook
import fr.lillite.partage.core.files.DamagedFiles
import fr.lillite.partage.core.files.writeTextAtomically
import fr.lillite.partage.i18n.appText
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
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + BackgroundErrors.handler("BitTorrent"))
    private val settings get() = engines.prefs.settings.value

    val history = MetricHistory(SERIES)
    val volumes = VolumeBook()

    private val historyFile = File(context.filesDir, "bt-graphes.json")
    private val volumesFile = File(context.filesDir, "bt-volumes.json")

    /** Torrents whose completion date appears during this run: only those are announced as finished. */
    private val finishWatch = fr.lillite.partage.bittorrent.FinishWatch()
    private var lastDown = -1L
    private var lastUp = -1L
    private var besideSeen = fr.lillite.partage.core.stats.TrafficHistory.Total()

    fun start() {
        // Units of the whole app (LA-21).
        engines.prefs.settings.map { it.btTab.sizeUnits to it.btTab.bitRates }.distinctUntilChanged().onEach { (u, b) ->
            Format.sizeUnits = runCatching { Format.Units.valueOf(u) }.getOrDefault(Format.Units.CLASSIC)
            Format.bitRates = b
        }.launchIn(scope)
        scope.launch {
            // read before the first sample, on the same coroutine, so that nothing is added meanwhile
            withContext(Dispatchers.IO) {
                runCatching { if (settings.btTab.keepGraphs && historyFile.isFile && !history.load(historyFile.readText())) DamagedFiles.copy(historyFile) }
                runCatching { if (volumesFile.isFile && !volumes.load(volumesFile.readText())) DamagedFiles.copy(volumesFile) }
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
        engines.torrent.lowSpace.onEach { low -> if (low) runCatching { diskFull() } }.launchIn(scope)
        engines.torrent.noRoom.onEach { e -> runCatching { noRoom(e) } }.launchIn(scope)
        engines.torrent.moveRefused.onEach { e -> runCatching { moveRefused(e) } }.launchIn(scope)
        engines.torrent.tooLarge.onEach { e -> runCatching { tooLarge(e) } }.launchIn(scope)
    }

    private fun sample(now: Long) {
        val s = engines.torrent.stats.value
        val c = engines.torrent.insights.counters.value
        val running = engines.torrent.status.value.running
        val beside = engines.wifiAndMobile.carried
        // Volumes from the session totals: a restart of the session starts them again from 0.
        if (lastDown in 0..s.sessionDownload && lastUp in 0..s.sessionUpload) {
            volumes.addBoth(now, s.sessionDownload - lastDown, s.sessionUpload - lastUp, link() == Link.MOBILE, beside.down - besideSeen.down, beside.up - besideSeen.up)
        } else {
            volumes.add(now, beside.down - besideSeen.down, beside.up - besideSeen.up, true) // counted across restarts
        }
        besideSeen = beside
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
            if (settings.btTab.keepGraphs) historyFile.writeTextAtomically(history.toJson(), sync = false) else historyFile.delete()
            volumesFile.writeTextAtomically(volumes.toJson())
        }.onFailure { Journal.w(TAG, "Graphiques non enregistrés", it) }
    }

    // ---- Notifications (LA-4) ----

    private fun finished(list: List<fr.lillite.partage.bittorrent.BtTorrent>) {
        finishWatch.newlyFinished(list).forEach { t ->
            if (settings.btTab.notifyFinished) notify(
                ID_FINISHED + 2 * (t.id.hashCode() and 0x1FF), appText(R.string.nt_telechargement_termine), "${t.name} · ${Format.size(t.totalWanted)}",
                library = true,
            )
        }
    }

    private fun error(e: BtInsights.Event) {
        if (!settings.btTab.notifyError) return
        when (e) {
            is BtInsights.Event.TorrentError -> {
                val name = engines.torrent.torrents.value.firstOrNull { it.id == e.torrentId }?.name ?: return
                val text = appText(R.string.em_libelle_valeur, name, e.message) + if (e.file.isNotBlank()) " (${e.file.substringAfterLast('/')})" else ""
                notify(ID_ERROR + 2 * (e.torrentId.hashCode() and 0x1FF), appText(R.string.nt_torrent_erreur), text, library = false)
            }
        }
    }

    private fun diskFull() {
        if (!settings.btTab.notifyDiskFull) return
        notify(ID_DISK_FULL, appText(R.string.nt_stockage_plein), appText(R.string.nt_stockage_plein_texte), library = false)
    }

    private fun noRoom(e: fr.lillite.partage.bittorrent.NoRoom) {
        if (!settings.btTab.notifyDiskFull) return
        val text = appText(R.string.panne_pas_de_place_texte, e.name, Format.size(e.bytes), Format.size(e.freeBytes))
        notify(ID_NO_ROOM, appText(R.string.panne_pas_de_place), text, library = false)
    }

    private fun moveRefused(e: fr.lillite.partage.bittorrent.MoveRefused) {
        val folder = fr.lillite.partage.ui.displayPath(e.folder)
        val text = e.tooLarge?.let { appText(R.string.carte_fichier_trop_grand_texte, it.file, Format.size(it.bytes), Format.size(it.limit)) }
            ?: if (e.missing > 0) appText(R.string.deplacement_sans_place_texte, e.name, folder, Format.size(e.missing)) else appText(R.string.deplacement_refuse_texte, e.name, folder)
        notify(ID_MOVE_REFUSED, appText(R.string.deplacement_refuse), text, library = false)
    }

    private fun tooLarge(e: fr.lillite.partage.bittorrent.TooLarge) {
        if (!settings.btTab.notifyDiskFull) return
        val text = appText(R.string.carte_fichier_trop_grand_texte, e.file, Format.size(e.bytes), Format.size(e.limit))
        notify(ID_TOO_LARGE, appText(R.string.carte_fichier_trop_grand), text, library = false)
    }

    private fun notify(id: Int, title: String, text: String, library: Boolean) = runCatching {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return@runCatching
        nm.createNotificationChannel(NotificationChannel(CHANNEL, appText(R.string.nt_bt_canal), NotificationManager.IMPORTANCE_DEFAULT))
        val open = Intent(context, MainActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .setAction("fr.lillite.partage.bt.NOTIF.$id") // own PendingIntent, never merged with another part's
            .putExtra(TransferNotifications.EXTRA_TAB, Tabs.TORRENTS)
        val pi = PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(if (library) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_sys_warning)
            .setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pi).setAutoCancel(true)
        if (library) {
            val files = Intent(context, MainActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .setAction("fr.lillite.partage.bt.OUVRIR.$id")
                .putExtra(fr.lillite.partage.files.FilePipeline.EXTRA_LIBRARY, true)
            b.addAction(0, appText(R.string.nt_ouvrir), PendingIntent.getActivity(context, id + 1, files, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        }
        // CF-71: in discreet mode the lock screen does not show the torrent's name.
        if (settings.privateLockScreen) b.setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(NotificationCompat.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download_done).setContentTitle(title).build())
        QuietHours.apply(context, settings, b, "événement(s) BitTorrent")
        // own tag: these ids never replace a notification of another part of the app
        nm.notify(CHANNEL, id, b.build())
    }

    companion object {
        private const val TAG = "BitTorrent"
        const val CHANNEL = "bittorrent"
        const val SAMPLE_MS = 10_000L

        // separate ranges; each id also uses id + 1 for its « Ouvrir » action
        const val ID_FINISHED = 3000
        const val ID_ERROR = 4100
        const val ID_DISK_FULL = 5200
        const val ID_NO_ROOM = 5201
        const val ID_TOO_LARGE = 5202
        const val ID_MOVE_REFUSED = 5203
        const val DOWN = "reception"
        const val UP = "envoi"
        const val PEERS = "pairs"
        const val DHT = "dht"
        const val DISK = "disque"
        val SERIES = listOf(DOWN, UP, PEERS, DHT, DISK)
    }
}
