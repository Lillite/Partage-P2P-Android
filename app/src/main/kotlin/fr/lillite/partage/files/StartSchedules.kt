package fr.lillite.partage.files

import android.content.Context
import androidx.core.content.edit
import fr.lillite.partage.R
import fr.lillite.partage.core.BackgroundErrors
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.TransferEngine
import fr.lillite.partage.core.files.decodeKeepingTheRest
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * Starting one transfer later (CF-48): at a given time, as soon as the phone is on Wi-Fi, or
 * both. The transfer waits paused; nothing else changes (general limits and the scheduler stay).
 */
class StartSchedules(context: Context, private val engines: () -> List<TransferEngine>, private val onWifi: () -> Boolean) {
    @Serializable
    data class Schedule(val network: NetworkId, val id: String, val name: String, val at: Long? = null, val wifi: Boolean = false)

    private val prefs = context.getSharedPreferences("demarrages-programmes", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val _list = MutableStateFlow(json.decodeKeepingTheRest(ListSerializer(Schedule.serializer()), prefs.getString("liste", null) ?: "[]").orEmpty())
    val list: StateFlow<List<Schedule>> = _list.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + BackgroundErrors.handler("Programmation"))

    init {
        scope.launch { while (true) { delay(30_000); runCatching { tick() } } }
    }

    private fun save(l: List<Schedule>) { _list.value = l; prefs.edit { putString("liste", json.encodeToString(l)) } }

    @Synchronized fun set(s: Schedule) {
        engines().firstOrNull { it.network == s.network }?.pause(s.id)
        save(_list.value.filter { !(it.network == s.network && it.id == s.id) } + s)
        Journal.i(TAG, "${Journal.hidden(s.name)} démarrera " + describe(s))
    }

    @Synchronized fun cancel(network: NetworkId, id: String) = save(_list.value.filter { !(it.network == network && it.id == id) })

    fun of(network: NetworkId, id: String): Schedule? = _list.value.firstOrNull { it.network == network && it.id == id }

    @Synchronized fun tick(now: Long = System.currentTimeMillis()) {
        val due = _list.value.filter { (it.at == null || it.at <= now) && (!it.wifi || onWifi()) }
        if (due.isEmpty()) return
        val done = due.filter { started(it, engines()) }.toSet()
        if (done.isEmpty()) return
        done.forEach { Journal.i(TAG, "Démarrage programmé : ${Journal.hidden(it.name)}") }
        save(_list.value - done)
    }

    companion object {
        private const val TAG = "Programmation"

        /** [s] started; false while its network is stopped or has not listed it yet: tried again at the next look. */
        internal fun started(s: Schedule, engines: List<TransferEngine>): Boolean {
            val e = engines.firstOrNull { it.network == s.network } ?: return false
            if (!e.status.value.running || e.transfers.value.none { it.id == s.id }) return false
            return runCatching { e.resume(s.id) }.onFailure { Journal.w(TAG, "Démarrage programmé impossible pour l'instant : ${it.message}") }.isSuccess
        }

        fun describe(s: Schedule): String = listOfNotNull(
            s.at?.let { appText(R.string.nt_programme_a, java.text.SimpleDateFormat("EEE d MMM HH:mm", java.util.Locale.getDefault()).format(java.util.Date(it))) },
            if (s.wifi) appText(R.string.nt_programme_wifi) else null,
        ).joinToString(", ").ifEmpty { appText(R.string.nt_programme_asap) }
    }
}
