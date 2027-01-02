package fr.lillite.partage.remote

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import fr.lillite.partage.MainActivity
import fr.lillite.partage.PartageApp
import fr.lillite.partage.R
import fr.lillite.partage.SeedboxStore
import fr.lillite.partage.TransferNotifications
import fr.lillite.partage.core.BackgroundErrors
import fr.lillite.partage.core.Journal
import fr.lillite.partage.search.seedbox.SeedboxConfig
import fr.lillite.partage.search.seedbox.remote.RemoteClient
import fr.lillite.partage.search.seedbox.remote.RemoteFinish
import fr.lillite.partage.search.seedbox.remote.RemoteRefusals
import fr.lillite.partage.search.seedbox.remote.Remotes
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * LE-45: a notification when a torrent of a remote client finishes, for the clients where the
 * option is on (off by default). Each one is asked every 5 minutes, page closed or not; the first
 * look only learns what is there ([RemoteFinish]). An unreachable client is simply asked again later;
 * one that refuses the password is left alone until its entry changes or the user tries again ([RemoteRefusals]).
 */
object RemoteFinishWatch {
    private const val EVERY_MS = 5 * 60_000L
    private const val CHANNEL = "clients-distants"
    private const val NOTIFY_ID = 4700

    /** By client entry (address, password and pin included): a changed entry learns again. */
    private val seen = mutableMapOf<SeedboxConfig, Pair<RemoteClient, RemoteFinish>>()

    fun install(app: PartageApp) {
        val store = SeedboxStore.shared(app)
        app.io.launch {
            while (true) {
                delay(EVERY_MS)
                val on = store.list.value.filter { it.notifyFinished && it.kind in Remotes.DRIVEN }
                // a client whose option was turned off (or whose entry changed) forgets what it knew
                seen.keys.retainAll(on.toSet())
                on.forEach { c -> BackgroundErrors.guarded("Clients distants", "téléchargements finis") { look(app, c) } }
            }
        }
    }

    /** One look at [c]: one client per entry, kept, so its session is reused instead of a new sign-in every time. */
    private suspend fun look(app: PartageApp, c: SeedboxConfig) {
        if (RemoteRefusals.shared.of(c) != null) return
        val (client, finish) = seen[c] ?: ((Remotes.client(c) ?: return) to RemoteFinish()).also { seen[c] = it }
        val answer = runCatching { client.torrents() }
        if (RemoteRefusals.shared.note(c, answer.exceptionOrNull())) Journal.w("Clients distants", "Connexion refusée par un client : plus demandé avant une nouvelle connexion")
        val list = answer.getOrNull() ?: return
        finish.update(list).forEach { notify(app, c.name, it.hash, it.name) }
    }

    private fun notify(context: Context, client: String, hash: String, name: String) {
        runCatching {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.distants_notif_canal), NotificationManager.IMPORTANCE_DEFAULT))
            val b = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(context.getString(R.string.distants_notif_fini, client))
                .setContentText(name)
                .setContentIntent(open(context))
                .setAutoCancel(true)
            nm.notify("distant-$hash", NOTIFY_ID, b.build())
        }.onFailure { Journal.w("Clients distants", "Notification impossible : ${it.message}") }
    }

    /** Opens the BitTorrent tab, whose Outils hold « Clients distants ». */
    private fun open(context: Context): PendingIntent {
        val i = Intent(context, MainActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(TransferNotifications.EXTRA_TAB, fr.lillite.partage.Tabs.TORRENTS)
        return PendingIntent.getActivity(context, NOTIFY_ID, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}
