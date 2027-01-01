package fr.lillite.partage

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import fr.lillite.partage.core.Due
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.i18n.appText

/**
 * Home screen widgets (CF-72), in Material You colours, next to the speed widget: the running
 * downloads with their progress, the unread messages, and a search bar. Refreshed by the
 * transfer service every 10 s while it runs; nothing wakes the phone for them.
 */
object Widgets {
    fun refreshAll(context: Context) {
        runCatching { TransfersWidget.refresh(context) }
        runCatching { MessagesWidget.refresh(context) }
        runCatching { SearchWidget.refresh(context) }
    }

    internal fun open(context: Context, code: Int, extra: Intent.() -> Unit): PendingIntent =
        PendingIntent.getActivity(context, code, Intent(context, MainActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).apply(extra),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** None on the rescue page (PN-21): the widgets keep their last look. */
    internal fun ids(context: Context, c: Class<*>): IntArray = if (Rescue.active(context)) intArrayOf() else AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, c))
}

class TransfersWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = refresh(context)

    companion object {
        private val rows = listOf(
            Triple(R.id.ligne0, R.id.nom0, R.id.barre0), Triple(R.id.ligne1, R.id.nom1, R.id.barre1),
            Triple(R.id.ligne2, R.id.nom2, R.id.barre2), Triple(R.id.ligne3, R.id.nom3, R.id.barre3),
        )

        fun refresh(context: Context) {
            val ids = Widgets.ids(context, TransfersWidget::class.java)
            if (ids.isEmpty()) return
            val app = context.applicationContext as PartageApp
            val discreet = app.prefs.settings.value.privateLockScreen
            val list = app.engines.transfers.value.filter { it.state in setOf(TransferState.DOWNLOADING, TransferState.STALLED, TransferState.QUEUED, TransferState.METADATA, TransferState.CHECKING) }
                .sortedByDescending { it.downRate }
            val v = RemoteViews(context.packageName, R.layout.widget_transferts)
            v.setTextViewText(R.id.titre, if (list.isEmpty()) "Partage P2P" else appText(R.string.ux_widgets_partage_cours, list.size))
            v.setTextViewText(R.id.vide, if (list.isEmpty()) appText(R.string.ux_widgets_aucun_telechargement_cours) else "")
            v.setViewVisibility(R.id.vide, if (list.isEmpty()) View.VISIBLE else View.GONE)
            rows.forEachIndexed { i, (row, name, bar) ->
                val t = list.getOrNull(i)
                v.setViewVisibility(row, if (t == null) View.GONE else View.VISIBLE)
                if (t != null) {
                    val pct = (t.progress * 100).toInt()
                    v.setTextViewText(name, (if (discreet) appText(R.string.ux_widgets_telechargement, i + 1) else t.name) + " · $pct %")
                    v.setProgressBar(bar, 100, pct, t.state == TransferState.METADATA)
                }
            }
            v.setOnClickPendingIntent(R.id.widget_racine, Widgets.open(context, 7101) { putExtra(TransferNotifications.EXTRA_TAB, Tabs.TORRENTS) })
            AppWidgetManager.getInstance(context).updateAppWidget(ids, v)
        }
    }
}

class MessagesWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = refresh(context)

    companion object {
        fun refresh(context: Context) {
            val ids = Widgets.ids(context, MessagesWidget::class.java)
            if (ids.isEmpty()) return
            val app = context.applicationContext as PartageApp
            val chats = runCatching { app.engines.ed2k.community.conversations.value }.getOrDefault(emptyList())
            val unread = chats.sumOf { it.unread }
            val latest = chats.filter { it.unread > 0 }.maxByOrNull { it.messages.lastOrNull()?.time ?: 0 }
            val discreet = app.prefs.settings.value.discreetMessages
            val v = RemoteViews(context.packageName, R.layout.widget_messages)
            v.setTextViewText(R.id.nombre, if (unread == 0) appText(R.string.ux_widgets_aucun_message) else if (unread > 1) appText(R.string.ux_widgets_non_lus, unread) else appText(R.string.ux_widgets_non, unread))
            v.setTextViewText(R.id.detail, when {
                latest == null -> appText(R.string.ux_widgets_messagerie_partage)
                discreet -> appText(R.string.ux_widgets_nouveau_message)
                else -> appText(R.string.ux_widgets_de, latest.name)
            })
            v.setOnClickPendingIntent(R.id.widget_racine, Widgets.open(context, 7102) {
                if (latest != null) putExtra(MessageActions.EXTRA_CHAT, latest.key) else putExtra(TransferNotifications.EXTRA_TAB, Tabs.EMULE)
            })
            AppWidgetManager.getInstance(context).updateAppWidget(ids, v)
        }
    }
}

class SearchWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = refresh(context)

    companion object {
        fun refresh(context: Context) {
            val ids = Widgets.ids(context, SearchWidget::class.java)
            if (ids.isEmpty()) return
            val v = RemoteViews(context.packageName, R.layout.widget_recherche)
            v.setOnClickPendingIntent(R.id.widget_racine, Widgets.open(context, 7103) { putExtra(TransferNotifications.EXTRA_TAB, Tabs.SEARCH) })
            AppWidgetManager.getInstance(context).updateAppWidget(ids, v)
        }
    }
}

/**
 * FX-25: the Flux on the home screen: its unread count and the last items arrived. Refreshed
 * after each reading of the feeds; the store is read off the main thread.
 */
class FluxWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        Thread { try { refresh(context) } finally { pending.finish() } }.start()
    }

    companion object {
        private val rows = listOf(R.id.element0, R.id.element1, R.id.element2, R.id.element3)

        @Volatile private var last = 0L

        /** Call off the main thread: the first call reads the Flux from disk. At most every 5 s unless [force]. */
        fun refresh(context: Context, force: Boolean = true) {
            val ids = Widgets.ids(context, FluxWidget::class.java)
            if (ids.isEmpty()) return
            val now = System.currentTimeMillis()
            if (!force && !Due.passed(last, 5_000, now)) return
            last = now
            val app = context.applicationContext as PartageApp
            val hub = app.engines.flux
            val muted = hub.book.settings.mutedSources
            val unread = hub.store.unread(muted)
            val latest = hub.store.query(fr.lillite.partage.core.feed.FeedFilter(), fr.lillite.partage.core.feed.FeedSort.DATE, limit = 40)
                .filter { i -> hub.store.shown(i, fr.lillite.partage.core.feed.FeedFilter(), muted) && !i.noSource }.take(rows.size)
            val discreet = app.prefs.settings.value.privateLockScreen
            val v = RemoteViews(context.packageName, R.layout.widget_flux)
            v.setTextViewText(R.id.titre, if (unread == 0) appText(R.string.ux_widgets_flux) else if (unread > 1) appText(R.string.ux_widgets_flux_non_lus, unread) else appText(R.string.ux_widgets_flux_non, unread))
            v.setTextViewText(R.id.vide, if (latest.isEmpty()) appText(R.string.ux_widgets_rien_recu_instant) else "")
            v.setViewVisibility(R.id.vide, if (latest.isEmpty()) View.VISIBLE else View.GONE)
            rows.forEachIndexed { i, row ->
                val item = latest.getOrNull(i)
                v.setViewVisibility(row, if (item == null || discreet) View.GONE else View.VISIBLE)
                if (item != null) v.setTextViewText(row, (if (item.read) "" else "• ") + item.title)
            }
            v.setOnClickPendingIntent(R.id.widget_racine, Widgets.open(context, 7104) { putExtra(TransferNotifications.EXTRA_TAB, Tabs.FEED) })
            AppWidgetManager.getInstance(context).updateAppWidget(ids, v)
        }
    }
}
