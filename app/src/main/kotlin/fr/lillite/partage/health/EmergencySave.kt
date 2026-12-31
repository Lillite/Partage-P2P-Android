package fr.lillite.partage.health

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.core.content.ContextCompat
import fr.lillite.partage.PartageApp
import fr.lillite.partage.TransferService
import fr.lillite.partage.core.BatteryAlarm
import fr.lillite.partage.core.Journal
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicBoolean

/** PN-22: writes everything when the battery is about to die or the phone is being turned off. */
class EmergencySave(private val app: PartageApp) : BroadcastReceiver() {
    private val alarm = BatteryAlarm()
    private val saving = AtomicBoolean(false)

    fun install() {
        val filter = IntentFilter(Intent.ACTION_SHUTDOWN).apply { addAction(Intent.ACTION_BATTERY_CHANGED) }
        runCatching { ContextCompat.registerReceiver(app, this, filter, ContextCompat.RECEIVER_NOT_EXPORTED) }
            .onFailure { Journal.w("Appli", "Batterie et extinction non surveillées", it) }
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_SHUTDOWN -> save("extinction du téléphone")

            Intent.ACTION_BATTERY_CHANGED -> {
                val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
                val percent = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1).let { if (it < 0) -1 else it * 100 / scale }
                if (alarm.due(percent, intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0)) save("batterie à $percent %")
            }
        }
    }

    private fun save(why: String) {
        if (!saving.compareAndSet(false, true)) return
        val pending = goAsync()
        app.io.launch {
            try { now(why) } finally {
                saving.set(false)
                pending?.finish()
            }
        }
    }

    /** Both networks at the same time, within the ten seconds Android leaves to a phone being turned off. */
    internal fun now(why: String): Boolean {
        val started = System.nanoTime()
        app.prefs.flush(maxMs = 1_000)
        val e = app.engines
        // own thread: only called from the background scope of the app, never the main thread
        val whole = runBlocking {
            listOf({ e.torrent.saveNow(WAIT_MS) }, { e.ed2k.saveNow(WAIT_MS) }).map { f ->
                async(kotlinx.coroutines.Dispatchers.IO) { runCatching(f).onFailure { Journal.w("Appli", "Enregistrement de secours", it) }.getOrDefault(false) }
            }.awaitAll().all { it }
        }
        listOf(TransferService.autoPaused, TransferService.pausedByWidget, TransferService.pausedByRule).forEach { runCatching { it.save() } }
        Journal.i("Appli", "Tout est enregistré ($why) en ${(System.nanoTime() - started) / 1_000_000} ms" + if (whole) "" else ", sauf des téléchargements qui n'ont pas répondu à temps")
        Journal.flush()
        return whole
    }

    private companion object {
        const val WAIT_MS = 5_000L
    }
}
