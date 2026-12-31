package fr.lillite.partage

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import fr.lillite.partage.i18n.appText

/**
 * RS-99: the notification of an import of a torrent list: where it is (lines, bytes, time left,
 * a pause for the battery) while it runs with the app in the background, then how it ended.
 * Silent, posted again only when its text changes; refused notifications are simply not shown.
 */
internal object ImportNotification {
    private const val CHANNEL = "imports-listes"
    private const val ID = 6990

    @Volatile private var last: String? = null

    fun progress(context: Context, text: String) {
        if (text == last) return
        last = text
        post(context, text, ongoing = true)
    }

    fun done(context: Context, text: String) {
        last = null
        post(context, text, ongoing = false)
    }

    private fun post(context: Context, text: String, ongoing: Boolean) {
        runCatching {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, appText(R.string.zf_mvm_import_notif_canal), NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(context, ID, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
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
            nm.notify(ID, b.build())
        }
    }
}
