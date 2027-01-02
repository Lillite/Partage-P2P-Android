package fr.lillite.partage.health

import android.content.Context
import android.os.BatteryManager
import android.os.PowerManager
import androidx.core.content.edit
import fr.lillite.partage.R
import fr.lillite.partage.automation.BackupNotices
import fr.lillite.partage.core.Due
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.sql.BaseCheck
import fr.lillite.partage.i18n.appText
import java.io.File

/** PN-28: the bases are read whole once a week, only while the phone charges with its screen off. */
object BaseWatch {
    private const val LAST = "dernier"
    private const val DAY_MS = 86_400_000L
    private const val EVERY_MS = 7 * DAY_MS
    private const val ID_DAMAGED = 7408

    /** The Flux and the index of torrents, in the folder of the app's files. */
    private val BASES = listOf("flux.db", "bittorrent/dht-index.db")

    private fun bases(context: Context) = BASES.map { File(context.filesDir, it) }

    /** The bases found damaged, that the next start repairs. */
    fun damaged(context: Context): List<String> = BaseCheck.noted(bases(context))

    private fun quiet(context: Context): Boolean =
        context.getSystemService(BatteryManager::class.java)?.isCharging == true && context.getSystemService(PowerManager::class.java)?.isInteractive == false

    /** True when the bases were all checked now. [quiet]: whether the phone is charging, its screen off. */
    @Synchronized
    fun runIfDue(context: Context, now: Long = System.currentTimeMillis(), quiet: () -> Boolean = { quiet(context) }): Boolean {
        val kept = context.getSharedPreferences("controle-bases", Context.MODE_PRIVATE)
        if (!Due.passed(kept.getLong(LAST, 0), EVERY_MS, now) || !quiet()) return false
        val before = damaged(context)
        val results = bases(context).filter { it.isFile }.associate { it.name to BaseCheck.check(it) { !quiet() } }
        val found = damaged(context)
        if ((found - before.toSet()).isNotEmpty()) BackupNotices.notify(context, ID_DAMAGED, appText(R.string.panne_abimes), appText(R.string.bases_abimees, found.joinToString()))
        // the user is back: another time
        if (BaseCheck.Result.STOPPED in results.values) return false
        Journal.i("Bases", "Contrôle régulier : " + results.entries.joinToString { "${it.key} ${it.value}" })
        // one that could not be read now: tomorrow
        val again = if (BaseCheck.Result.UNKNOWN in results.values) EVERY_MS - DAY_MS else 0
        kept.edit { putLong(LAST, now - again) }
        return again == 0L
    }
}
