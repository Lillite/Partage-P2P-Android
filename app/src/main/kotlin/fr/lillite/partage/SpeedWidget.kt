package fr.lillite.partage

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.launch

/** Home screen widget: speeds, active transfers, and a pause button. */
class SpeedWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = refresh(context)

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_TOGGLE && !Rescue.active(context)) {
            val e = (context.applicationContext as PartageApp).engines
            if (!e.started) TransferService.start(context)
            val app = context.applicationContext as PartageApp
            val pending = goAsync()
            app.io.launch {
                try {
                    runCatching {
                        val list = TransferService.pausedByWidget
                        if (pauseOn(e)) {
                            e.torrent.resumeAll()
                            // Only the eMule downloads this button paused come back; the ones paused by hand stay paused.
                            // Through the service's list: those eMule has not given back yet are resumed when it does.
                            val back = list.all()
                            TransferService.autoPaused.hold(back)
                            TransferService.autoPaused.save()
                            back.forEach(list::drop)
                            list.save()
                        } else {
                            e.torrent.pauseAll()
                            val active = e.ed2k.transfers.value.filter { it.state != TransferState.PAUSED && it.state != TransferState.FINISHED && it.state != TransferState.SEEDING }
                            list.hold(active.map { it.network to it.id })
                            list.save()
                            active.forEach { runCatching { e.ed2k.pause(it.id) } }
                        }
                    }
                    runCatching { refresh(context) }
                } finally { pending.finish() }
            }
        }
    }

    companion object {
        const val ACTION_TOGGLE = "fr.lillite.partage.WIDGET_TOGGLE"

        /** After a kill BitTorrent runs again by itself, not eMule: its list tells that a pause is still on. */
        private fun pauseOn(e: Engines) = e.torrent.isAllPaused || !TransferService.pausedByWidget.isEmpty()

        fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, SpeedWidget::class.java))
            if (ids.isEmpty() || Rescue.active(context)) return
            val e = (context.applicationContext as PartageApp).engines
            val list = e.torrent.torrents.value
            val mule = if (e.started) e.ed2k.transfers.value else emptyList()
            val muleActive = mule.count { it.state == TransferState.DOWNLOADING || it.state == TransferState.STALLED || it.state == TransferState.QUEUED }
            val v = RemoteViews(context.packageName, R.layout.widget_speed)
            v.setTextViewText(R.id.widget_rates, "↓ ${Format.rate(list.sumOf { it.downRate } + mule.sumOf { it.downRate })}  ↑ ${Format.rate(list.sumOf { it.upRate } + mule.sumOf { it.upRate })}")
            val emuleText = if (mule.isEmpty()) "" else " · eMule $muleActive/${mule.size}"
            v.setTextViewText(R.id.widget_count, when {
                !e.started -> appText(R.string.sv_arrete)
                e.torrent.isAllPaused -> appText(R.string.sv_widget_pause, list.size, emuleText)
                else -> appText(R.string.sv_widget_actifs, list.count { it.isActive }, list.size, emuleText)
            })
            v.setTextViewText(R.id.widget_toggle, if (e.started && pauseOn(e)) appText(R.string.sv_reprendre) else appText(R.string.sv_pause))
            v.setOnClickPendingIntent(R.id.widget_toggle, PendingIntent.getBroadcast(context, 0,
                Intent(context, SpeedWidget::class.java).setAction(ACTION_TOGGLE), PendingIntent.FLAG_IMMUTABLE))
            v.setOnClickPendingIntent(R.id.widget_root, PendingIntent.getActivity(context, 0,
                Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            manager.updateAppWidget(ids, v)
        }
    }
}
