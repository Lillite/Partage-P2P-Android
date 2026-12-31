package fr.lillite.partage.health

import android.content.Context
import androidx.core.content.edit
import fr.lillite.partage.Link
import fr.lillite.partage.PartageApp
import fr.lillite.partage.R
import fr.lillite.partage.TransferService
import fr.lillite.partage.core.Elapsed
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.ResumeReport
import fr.lillite.partage.core.ResumeReport.Cause
import fr.lillite.partage.core.ResumeReport.Reason
import fr.lillite.partage.core.StartMode
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.DateFormat
import java.util.Date

/**
 * PN-29: after a run cut short while the networks ran, one line says what goes on and what waits.
 * It follows the transfers until the user has read it.
 */
class ResumeNotice(private val app: PartageApp) {
    private val prefs = app.getSharedPreferences("reprise", Context.MODE_PRIVATE)
    private val version = app.packageManager.getPackageInfo(app.packageName, 0).longVersionCode
    private val crashed = app.crashes.abnormalExit || app.crashes.startMode != StartMode.NORMAL
    private val cause: Cause? = ResumeReport.causeOf(
        ResumeReport.Mark(prefs.getBoolean("enMarche", false), prefs.getString("allumage", "").orEmpty(), prefs.getLong("version", 0)),
        Elapsed.boot, version, crashed,
    )

    @Volatile private var read = cause == null
    private var startedAt = 0L
    private var logged = false

    private val _report = MutableStateFlow<ResumeReport?>(null)
    val report: StateFlow<ResumeReport?> = _report.asStateFlow()

    /** The networks start or stop because they were asked to: only a run cut short leaves the mark. */
    fun running(on: Boolean) {
        prefs.edit { putBoolean("enMarche", on).putString("allumage", Elapsed.boot).putLong("version", version) }
        startedAt = if (on) Elapsed.source() else 0
    }

    /** Called while the app is shown and by the transfer service. */
    fun look() {
        if (read) return
        val e = app.engines
        // the transfers come back one after the other: a moment, or the line would first say « 0 »
        if (e.started && Elapsed.source() - startedAt < SETTLE_MS) return
        val states = e.transfers.value.map { it.state }
        val r = ResumeReport.of(
            cause!!, app.crashes.lastExitAt, states, e.started, online = app.link.value != Link.NONE && app.internet.state.value == null,
            careful = minOf(e.torrent.safeModePaused, states.count { it == fr.lillite.partage.core.TransferState.PAUSED }),
            held = TransferService.autoPaused.all().size + TransferService.pausedByRule.all().size,
        )
        _report.value = r
        if (!logged && e.started) {
            logged = true
            Journal.i("Réseaux", text(r))
        }
    }

    fun seen() {
        read = true
        _report.value = null
    }

    companion object {
        private const val SETTLE_MS = 15_000L

        fun text(r: ResumeReport): String {
            val cause = appText(
                when (r.cause) {
                    Cause.CRASH -> R.string.prot_apres_plantage
                    Cause.STOPPED -> R.string.prot_apres_arret
                    Cause.PHONE_OFF -> R.string.prot_apres_extinction
                },
            )
            val at = if (r.at > 0) " (" + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(r.at)) + ")" else ""
            val waits = r.waiting.entries.map { (reason, n) ->
                when (reason) {
                    Reason.NETWORKS_OFF -> appText(R.string.prot_attend_reseaux)
                    Reason.NO_INTERNET -> appText(R.string.prot_attend_internet, n)
                    Reason.HELD -> appText(R.string.prot_attend_regle, n)
                    Reason.CAREFUL -> appText(R.string.prot_attend_prudence, n)
                    Reason.ERROR -> appText(R.string.prot_attend_erreur, n)
                }
            }
            return cause + at + " : " + (listOf(appText(R.string.prot_repris, r.resumed)) + waits).joinToString(", ")
        }
    }
}
