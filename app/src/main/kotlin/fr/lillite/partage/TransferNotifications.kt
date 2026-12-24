package fr.lillite.partage

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.TransferInfo
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.i18n.appText
import java.util.Calendar

/**
 * One notification per running download (CF-32), with its progress and « Pause » and « Ouvrir »
 * buttons; on Android 16 and later it is a live update in the status bar and on the lock
 * screen (CF-69). In discreet mode the lock screen shows no file name (CF-71). Rebuilt only
 * when its text or percentage changes. The service's own notification stays as it is.
 */
object TransferNotifications {
    private const val CHANNEL = "transfert-detail"
    private const val GROUP = "fr.lillite.partage.TRANSFERTS"
    private const val BASE = 8000
    const val ACTION_PAUSE = "fr.lillite.partage.PAUSE_TRANSFERT"
    const val EXTRA_NETWORK = "reseau"
    const val EXTRA_ID = "transfert"
    const val EXTRA_TAB = "onglet"

    private val shown = HashMap<String, String>()

    private fun id(t: TransferInfo) = BASE + ((t.network.name + t.id).hashCode() and 0x7FF)

    fun update(context: Context, list: List<TransferInfo>, settings: UserSettings) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val running = if (!settings.transferNotifications) emptyList()
        else list.filter { it.state in setOf(TransferState.DOWNLOADING, TransferState.STALLED, TransferState.METADATA, TransferState.CHECKING) }
        val keys = running.map { it.network.name + it.id }.toSet()
        // Finished, paused or removed: their notification goes.
        (shown.keys - keys).forEach { k -> list.firstOrNull { it.network.name + it.id == k }?.let { nm.cancel(id(it)) } ?: nm.cancel(BASE + (k.hashCode() and 0x7FF)); shown.remove(k) }
        if (running.isEmpty()) return
        nm.createNotificationChannel(NotificationChannel(CHANNEL, appText(R.string.nt_progression_canal), NotificationManager.IMPORTANCE_LOW))
        for (t in running) {
            val pct = (t.progress * 100).toInt()
            val text = when (t.state) {
                TransferState.METADATA -> appText(R.string.nt_recherche_infos)
                TransferState.CHECKING -> appText(R.string.nt_verification, pct.toString())
                else -> appText(R.string.nt_progression, pct.toString(), Format.size(t.doneBytes), Format.size(t.totalBytes), Format.rate(t.downRate)) +
                    (t.etaSeconds?.takeIf { it > 0 }?.let { appText(R.string.nt_reste, eta(it)) } ?: "")
            }
            val key = t.network.name + t.id
            if (shown[key] == "$text|${settings.privateLockScreen}|${settings.liveUpdates}") continue
            shown[key] = "$text|${settings.privateLockScreen}|${settings.liveUpdates}"
            nm.notify(id(t), build(context, t, text, pct, settings))
        }
    }

    private fun build(context: Context, t: TransferInfo, text: String, pct: Int, s: UserSettings): Notification {
        val tab = if (t.network == NetworkId.ED2K) Tabs.EMULE else Tabs.TORRENTS
        val open = PendingIntent.getActivity(context, id(t), Intent(context, MainActivity::class.java).putExtra(EXTRA_TAB, tab)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val pause = PendingIntent.getService(context, id(t), Intent(context, TransferService::class.java).setAction(ACTION_PAUSE)
            .putExtra(EXTRA_NETWORK, t.network.name).putExtra(EXTRA_ID, t.id), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val label = appText(R.string.nt_telechargement_de, t.network.label)
        val b = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(t.name)
            .setContentText(text)
            .setSubText(t.network.label)
            .setProgress(100, pct, t.state == TransferState.METADATA)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setGroup(GROUP)
            .setContentIntent(open)
            .addAction(0, appText(R.string.nt_pause), pause)
            .addAction(0, appText(R.string.nt_ouvrir), open)
        if (s.privateLockScreen) {
            b.setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            b.setPublicVersion(NotificationCompat.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(label).setContentText(appText(R.string.nt_pourcent, pct.toString())).setProgress(100, pct, false).build())
        }
        // Android 16+: a live update (promoted ongoing notification) with a short text in the status bar.
        if (s.liveUpdates && android.os.Build.VERSION.SDK_INT >= 36 && t.state == TransferState.DOWNLOADING) {
            b.setRequestPromotedOngoing(true)
            b.setShortCriticalText(appText(R.string.nt_pourcent, pct.toString()))
        }
        return b.build()
    }

    private fun eta(s: Long): String = when {
        s < 60 -> appText(R.string.nt_duree_s, s.toString())
        s < 3600 -> appText(R.string.nt_duree_min, (s / 60).toString())
        s < 86_400 -> appText(R.string.nt_duree_h_min, (s / 3600).toString(), ((s % 3600) / 60).toString())
        else -> appText(R.string.nt_duree_j, (s / 86_400).toString())
    }

    fun cancelAll(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        shown.keys.forEach { k -> nm.cancel(BASE + (k.hashCode() and 0x7FF)) }
        shown.clear()
    }
}

/**
 * Quiet hours (CF-70): between the chosen times, notifications make no sound and no
 * vibration (they still arrive, silently); when the quiet time ends, one summary says what
 * came in. Calls, alarms and other apps are not touched.
 */
object QuietHours {
    private const val PREFS = "heures-calmes"

    fun active(s: UserSettings, now: Calendar = Calendar.getInstance()): Boolean {
        if (!s.quietHours) return false
        val m = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        return if (s.quietFrom <= s.quietTo) m in s.quietFrom until s.quietTo else m >= s.quietFrom || m < s.quietTo
    }

    /** Applies quiet hours to a notification about to be shown, and counts it for the summary. */
    fun apply(context: Context, s: UserSettings, b: NotificationCompat.Builder, kind: String): NotificationCompat.Builder {
        if (!active(s)) return b
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.edit { putInt(kind, p.getInt(kind, 0) + 1) }
        return b.setSilent(true)
    }

    /**
     * Lot L3: the counters keep their French names (they are stored, and every part of the app
     * passes its own); the summary shows them in the app's language. A name not listed shows as is.
     */
    private val summaryTexts = mapOf(
        "message(s)" to R.string.nt_calme_messages,
        "ami(s) connecté(s)" to R.string.nt_calme_amis,
        "événement(s) eMule" to R.string.nt_calme_emule,
        "événement(s) BitTorrent" to R.string.nt_calme_bt,
        "alerte(s) du Flux" to R.string.nt_calme_flux_alertes,
        "règle(s) du Flux" to R.string.nt_calme_flux_regles,
        "alerte(s) de recherche" to R.string.nt_calme_recherches,
        "fichier" to R.string.nt_calme_fichiers,
        "souhait(s) trouvé(s)" to R.string.nt_calme_souhaits,
    )

    internal fun summaryLine(kind: String, n: Int): String = summaryTexts[kind]?.let { appText(it, n.toString()) } ?: "$n $kind"

    /** Once quiet hours are over: the summary of what arrived, then the counters start again. */
    fun summaryIfDue(context: Context, s: UserSettings) {
        if (active(s)) return
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val counts = p.all.mapNotNull { (k, v) -> (v as? Int)?.takeIf { it > 0 }?.let { k to it } }
        if (counts.isEmpty()) return
        p.edit { clear() }
        val text = counts.joinToString(", ") { (k, n) -> summaryLine(k, n) }
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel("resume", appText(R.string.nt_calme_canal), NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(context, 7900, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        nm.notify(7900, NotificationCompat.Builder(context, "resume").setSmallIcon(android.R.drawable.stat_notify_more)
            .setContentTitle(appText(R.string.nt_calme_titre)).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text)).setContentIntent(open).setAutoCancel(true).build())
    }
}
