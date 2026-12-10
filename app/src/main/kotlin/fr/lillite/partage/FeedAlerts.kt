package fr.lillite.partage

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.feed.FeedAlert
import fr.lillite.partage.core.feed.FeedItem

/**
 * The notifications of the Flux alerts (FX-3): « ça vient de sortir ». A notification only:
 * nothing is downloaded, whatever the site (private trackers included).
 */
object FeedAlerts {
    private const val CHANNEL = "flux-alertes"
    private const val NOTIFY_ID = 4600

    fun notify(context: Context, hits: Map<FeedAlert, List<FeedItem>>) {
        if (hits.isEmpty()) return
        runCatching {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Alertes du Flux", NotificationManager.IMPORTANCE_DEFAULT))
            val settings = (context.applicationContext as? PartageApp)?.prefs?.settings?.value
            hits.forEach { (alert, items) ->
                val open = Intent(context, MainActivity::class.java)
                    .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(TransferNotifications.EXTRA_TAB, Tabs.FEED)
                    .putExtra(EXTRA_ALERT, alert.id)
                // one notification per alert, by tag: two alerts never overwrite each other
                val pi = PendingIntent.getActivity(context, ("flux-alerte-" + alert.id).hashCode(), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                val b = NotificationCompat.Builder(context, CHANNEL)
                    .setSmallIcon(android.R.drawable.ic_menu_info_details)
                    .setContentTitle("« ${alert.name} » est sorti" + if (items.size > 1) " (${items.size})" else "")
                    .setContentText(items.first().title)
                    .setStyle(NotificationCompat.InboxStyle().also { st -> items.take(5).forEach { st.addLine(it.title) } })
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                if (settings != null) QuietHours.apply(context, settings, b, "alerte(s) du Flux")
                nm.notify("flux-alerte-" + alert.id, NOTIFY_ID, b.build())
            }
        }.onFailure { Journal.w("Flux", "Notification impossible : ${it.message}") }
    }

    private const val RULES_CHANNEL = "flux-regles"
    private const val RULES_ID = 4601

    /**
     * What a rule of the Flux did (FX-22): « téléchargement lancé », « à voir », or why it could
     * not ([problem]). One notification per rule, the last items listed.
     */
    fun notifyRule(context: Context, t: fr.lillite.partage.core.feed.RuleTake, problem: String?) {
        runCatching {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(RULES_CHANNEL, "Règles du Flux", NotificationManager.IMPORTANCE_DEFAULT))
            val settings = (context.applicationContext as? PartageApp)?.prefs?.settings?.value
            val open = Intent(context, MainActivity::class.java)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(TransferNotifications.EXTRA_TAB, Tabs.FEED)
            val pi = PendingIntent.getActivity(context, ("flux-regle-" + t.rule.id).hashCode(), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val what = when {
                problem != null -> "à voir : $problem"
                t.action == fr.lillite.partage.core.feed.RuleAction.DOWNLOAD -> if (t.upgrade) "meilleure version téléchargée" else "téléchargement lancé"
                t.action == fr.lillite.partage.core.feed.RuleAction.DOWNLOAD_PAUSED -> "ajouté en pause"
                t.action == fr.lillite.partage.core.feed.RuleAction.FAVORITE -> "ajouté aux favoris"
                else -> t.reasons.lastOrNull()?.takeIf { it.startsWith("flux privé") }?.let { "à télécharger toi-même (flux privé)" } ?: "vient d'arriver"
            }
            val b = NotificationCompat.Builder(context, RULES_CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_info_details)
                .setContentTitle("Règle « ${t.rule.name} » : $what")
                .setContentText(t.item.title)
                .setContentIntent(pi)
                .setAutoCancel(true)
            if (settings != null) QuietHours.apply(context, settings, b, "règle(s) du Flux")
            nm.notify("flux-regle-" + t.rule.id, RULES_ID, b.build())
        }.onFailure { Journal.w("Flux", "Notification impossible : ${it.message}") }
    }

    const val EXTRA_ALERT = "flux_alerte"
}
