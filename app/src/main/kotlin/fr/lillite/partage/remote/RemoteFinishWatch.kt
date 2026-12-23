package fr.lillite.partage.remote

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import fr.lillite.partage.PartageApp
import fr.lillite.partage.R
import fr.lillite.partage.SeedboxStore
import fr.lillite.partage.core.Journal
import fr.lillite.partage.search.seedbox.remote.RemoteFinish
import fr.lillite.partage.search.seedbox.remote.Remotes
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * LE-45: a notification when a torrent of a remote client finishes, for the clients where the
 * option is on (off by default). Each one is asked every 5 minutes, page closed or not; the first
 * look only learns what is there ([RemoteFinish]). An unreachable client is simply asked again later.
 */
object RemoteFinishWatch {
    private const val EVERY_MS = 5 * 60_000L
    private const val CHANNEL = "clients-distants"
    private const val NOTIFY_ID = 4700
    private val seen = mutableMapOf<String, RemoteFinish>()

    fun install(app: PartageApp) {
        val store = SeedboxStore.shared(app)
        app.io.launch {
            while (true) {
                delay(EVERY_MS)
                val on = store.list.value.filter { it.notifyFinished && it.kind in Remotes.DRIVEN }
                // a client whose option was turned off forgets what it knew: turned on again, it learns again
                seen.keys.retainAll(on.map { it.id }.toSet())
                for (c in on) {
                    val list = runCatching { Remotes.client(c)?.torrents() }.getOrNull() ?: continue
                    val done = seen.getOrPut(c.id) { RemoteFinish() }.update(list)
                    done.forEach { notify(app, c.name, it.hash, it.name) }
                }
            }
        }
    }

    private fun notify(context: Context, client: String, hash: String, name: String) {
        runCatching {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.distants_notif_canal), NotificationManager.IMPORTANCE_DEFAULT))
            val b = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(context.getString(R.string.distants_notif_fini, client))
                .setContentText(name)
                .setAutoCancel(true)
            nm.notify("distant-$hash", NOTIFY_ID, b.build())
        }.onFailure { Journal.w("Clients distants", "Notification impossible : ${it.message}") }
    }
}
