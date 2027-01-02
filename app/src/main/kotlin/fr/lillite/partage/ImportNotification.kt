package fr.lillite.partage

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import fr.lillite.partage.i18n.appText

/**
 * RS-99: the notification of an import of a torrent list. While it runs, it is [ImportService]'s
 * own: the import goes on with the app in the background, and the notification goes with the
 * service (a killed app leaves no « import en cours »). Its end is a plain notification, kept.
 * Silent, posted again only when its text changes; refused notifications are simply not shown.
 */
internal object ImportNotification {
    private const val CHANNEL = "imports-listes"
    const val RUNNING_ID = 6990
    private const val DONE_ID = 6991

    private var last: String? = null

    /** Raised at each start, so a progress of an import already done is never shown again. */
    private var generation = 0
    private var finished = true

    @Synchronized fun started(): Int {
        finished = false
        last = null
        return ++generation
    }

    @Synchronized fun progress(context: Context, text: String, of: Int) {
        if (finished || of != generation || text == last) return
        last = text
        runCatching { context.getSystemService(NotificationManager::class.java).notify(RUNNING_ID, build(context, text, ongoing = true)) }
    }

    @Synchronized fun done(context: Context, text: String) {
        finished = true
        last = null
        runCatching {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.cancel(RUNNING_ID)
            nm.notify(DONE_ID, build(context, text, ongoing = false))
        }
    }

    fun build(context: Context, text: String, ongoing: Boolean): Notification {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, appText(R.string.zf_mvm_import_notif_canal), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(context, RUNNING_ID, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val b = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(if (ongoing) android.R.drawable.stat_sys_download else android.R.drawable.stat_sys_download_done)
            .setContentTitle(appText(R.string.zf_mvm_import_notif_titre))
            .setContentText(text.substringBefore('\n'))
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(ongoing)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(open)
        if (ongoing) b.setProgress(0, 0, true)
        return b.build()
    }
}

/**
 * RS-99: keeps the app in the foreground while a list is imported, and the processor awake (a
 * partial wake lock, at most [MAX_HOLD_MS]): screen off, the import goes on. It starts nothing
 * else (the networks stay as the user left them) and stops with the import.
 */
class ImportService : Service() {
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // a service started by startForegroundService must go to the foreground, even to stop at
        // once: else Android ends the app (ForegroundServiceDidNotStartInTimeException)
        val text = intent?.getStringExtra(EXTRA_TEXT) ?: appText(R.string.zf_mvm_import_cours)
        ServiceCompat.startForeground(
            this, ImportNotification.RUNNING_ID, ImportNotification.build(this, text, ongoing = true),
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
        )
        // the stop asked during the starts applies once the last of them has run; stopSelf(startId)
        // does nothing when a newer start is on its way (that one goes to the foreground in turn)
        val stopNow = synchronized(lock) {
            pending = maxOf(0, pending - 1)
            (pending == 0 && stopAsked).also { if (it) stopAsked = false }
        }
        if (intent?.action == ACTION_STOP || stopNow) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (wake == null) {
            wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "partage:import").apply {
                setReferenceCounted(false)
                acquire(MAX_HOLD_MS)
            }
        }
        // a killed app does not bring the import back: nothing to restart
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        runCatching { wake?.takeIf { it.isHeld }?.release() }
        wake = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        private const val ACTION_STOP = "fr.lillite.partage.import.STOP"
        private const val EXTRA_TEXT = "text"

        /** The longest an import keeps the processor awake (a list of 100 million rows takes some hours). */
        const val MAX_HOLD_MS = 12L * 60 * 60 * 1000

        private val lock = Any()

        /** Starts asked of Android whose onStartCommand has not run yet (under [lock]). */
        private var pending = 0

        /** A stop asked while a start was still on its way: the service stops once in the foreground (under [lock]). */
        private var stopAsked = false

        fun start(context: Context, text: String) {
            synchronized(lock) {
                stopAsked = false
                pending++
            }
            runCatching { ContextCompat.startForegroundService(context, Intent(context, ImportService::class.java).putExtra(EXTRA_TEXT, text)) }
                .onFailure { synchronized(lock) { pending = maxOf(0, pending - 1) } }
        }

        /**
         * Stops the service. A short import can end before Android has run the start: stopping
         * the service then would destroy it before it went to the foreground, and Android would
         * end the whole app. The stop waits for the start in that case.
         */
        fun stop(context: Context) {
            val now = synchronized(lock) {
                if (pending > 0) stopAsked = true
                pending == 0
            }
            if (now) runCatching { context.stopService(Intent(context, ImportService::class.java)) }
        }
    }
}
