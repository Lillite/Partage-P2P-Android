package fr.lillite.partage.diag

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.cpu.CpuGovernor
import fr.lillite.partage.core.cpu.CpuLimitSettings
import fr.lillite.partage.core.cpu.CpuLoad
import fr.lillite.partage.core.cpu.CpuState
import fr.lillite.partage.core.cpu.CpuStep
import fr.lillite.partage.core.cpu.Heat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * PF-I1 to PF-I3, PF-I9: reads the heat Android reports and the app's own processor load every
 * [EVERY_MS], and keeps the step of the processor limit. The engines apply its overlay over their
 * settings; nothing here changes a setting (PF-I6).
 */
class CpuWatch(private val context: Context, private val settings: () -> CpuLimitSettings) {
    private val governor = CpuGovernor()
    private val load = CpuLoad(ticksPerSecond = clockTicks(), cores = Runtime.getRuntime().availableProcessors())
    private val stat = File("/proc/self/stat")
    private val _state = MutableStateFlow(CpuState(mode = settings().mode))
    val state: StateFlow<CpuState> = _state.asStateFlow()
    private var lastAt = 0L

    /**
     * PF-I10: the heat the readings use; Android's own ([heat]) unless a test lays another one,
     * so the steps can be tried on any machine, cold or hot. Null = Android's.
     */
    @Volatile var heatSource: (() -> Heat)? = null

    /** One reading if [EVERY_MS] went by (or [force]); true when the step changed. */
    @Synchronized fun sampleIfDue(force: Boolean = false, nanos: Long = System.nanoTime()): Boolean {
        if (!force && lastAt != 0L && nanos - lastAt < EVERY_MS * 1_000_000) return false
        lastAt = nanos
        val before = _state.value
        val l = runCatching { load.sample(stat.readText(), nanos) }.getOrNull()
        val next = governor.next(settings(), heatSource?.invoke() ?: heat(), l, nanos)
        _state.value = next
        if (next.step != before.step) log(before.step, next)
        return next.step != before.step
    }

    private fun log(before: CpuStep, now: CpuState) {
        val why = when {
            !now.limited -> "plus de limite"
            now.becauseHot -> "téléphone chaud"
            else -> "taux choisi de ${settings().target} %"
        }
        Journal.event(
            Journal.Level.INFO, "Processeur", "Limite du processeur : palier ${before.level} → ${now.step.level} ($why) · " + CpuText.line(now),
            "palier" to now.step.level, "thermique" to (now.heat.status ?: -1),
        )
    }

    /** The heat now: thermal status (Android 10+), headroom (Android 11+), battery temperature (Android 9, or no headroom). */
    fun heat(): Heat {
        val pm = context.getSystemService(PowerManager::class.java)
        val status = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) pm?.currentThermalStatus else null
        // getThermalHeadroom answers NaN when asked more than once a second: read every [EVERY_MS]
        val headroom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) runCatching { pm?.getThermalHeadroom(HEADROOM_SECONDS) }.getOrNull() else null
        val h = headroom?.takeIf { !it.isNaN() }
        // Android 9, or a phone without headroom: the battery's temperature (a sticky broadcast, no wake-up)
        val battery = if (h == null) batteryCelsius() else null
        return Heat(status, h, battery)
    }

    private fun batteryCelsius(): Float? = runCatching {
        val i: Intent? = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)?.takeIf { it != Int.MIN_VALUE }?.let { it / 10f }
    }.getOrNull()

    companion object {
        const val EVERY_MS = 5_000L

        /** Headroom forecast this many seconds ahead. */
        private const val HEADROOM_SECONDS = 10

        private fun clockTicks(): Long = runCatching { android.system.Os.sysconf(android.system.OsConstants._SC_CLK_TCK) }.getOrDefault(100L).takeIf { it > 0 } ?: 100L
    }
}

/** PF-I8, PF-I9: the words of the processor limit, for the Accueil, the notification and the diagnostic. */
object CpuText {
    /** One line: step, thermal status, headroom, load, time limited. */
    fun line(s: CpuState): String = buildString {
        append("palier ${s.step.level}/${CpuStep.MAX.level}")
        s.heat.status?.let { append(" · état thermique $it") }
        s.heat.headroom?.let { append(" · marge thermique " + String.format(java.util.Locale.ROOT, "%.2f", it)) }
        s.heat.batteryCelsius?.let { append(" · batterie " + String.format(java.util.Locale.ROOT, "%.1f", it) + " °C") }
        s.load?.let { append(" · charge de l'appli " + String.format(java.util.Locale.ROOT, "%.0f", it) + " %") }
        if (s.limitedMs > 0) append(" · bridé depuis le lancement : ${s.limitedMs / 60_000} min ${s.limitedMs / 1_000 % 60} s")
    }
}
