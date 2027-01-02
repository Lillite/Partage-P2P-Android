package fr.lillite.partage

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import fr.lillite.partage.core.Category
import fr.lillite.partage.core.Due
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.UnifiedSearch
import fr.lillite.partage.core.files.decodeStored
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** One saved search (ED-24): the query, its networks, and the results already seen. */
@Serializable
data class SavedSearch(
    val id: Long,
    val text: String,
    val category: String = Category.ALL.name,
    val minSize: Long? = null,
    val maxSize: Long? = null,
    val extension: String? = null,
    val minSources: Int = 0,
    val minComplete: Int = 0,
    val codec: String? = null,
    val minBitrate: Int = 0,
    val minDuration: Int = 0,
    val emule: Boolean = true,
    val bittorrent: Boolean = true,
    /** Checked in the background, with a notification when something new turns up. */
    val alert: Boolean = true,
    val lastCheck: Long = 0,
    /** Keys of the results seen so far (the newest 2 000). */
    val seen: List<String> = emptyList(),
    /** Titles found new at the last check, shown until the search is opened. */
    val fresh: List<String> = emptyList(),
    /** OE-52: the other titles of the work it was saved from (in the languages chosen then). */
    val variants: List<String> = emptyList(),
    /** OE-61: the exact search it was saved as ([fr.lillite.partage.core.ExactSearch.code]), "" when not exact. */
    val exact: String = "",
) {
    fun query() = SearchQuery(
        text, runCatching { Category.valueOf(category) }.getOrDefault(Category.ALL), minSize, maxSize, extension,
        minSources, minComplete, codec, minBitrate, minDuration,
        variants = variants, exact = fr.lillite.partage.core.ExactSearch.of(exact),
    )

    companion object {
        fun of(id: Long, q: SearchQuery, emule: Boolean, bittorrent: Boolean) = SavedSearch(
            id, q.text, q.category.name, q.minSize, q.maxSize, q.extension, q.minSources, q.minComplete,
            q.codec, q.minBitrate, q.minDuration, emule, bittorrent,
            variants = q.variants, exact = q.exact?.code.orEmpty(),
        )
    }
}

/** The saved searches, in one JSON file; [check] runs the due ones and notifies new results. */
class SavedSearches(private val context: Context, private val file: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val _list = MutableStateFlow(load())
    val list: StateFlow<List<SavedSearch>> = _list.asStateFlow()

    private fun load(): List<SavedSearch> = runCatching {
        fr.lillite.partage.core.security.PrivateStore.readText(file)?.let { json.decodeStored(LIST, it, file) } ?: emptyList()
    }.getOrElse { Journal.w(TAG, "recherches.json illisible : ${it.message}"); emptyList() }

    @Synchronized private fun change(f: (List<SavedSearch>) -> List<SavedSearch>) {
        val next = f(_list.value)
        _list.value = next
        runCatching {
            fr.lillite.partage.core.security.PrivateStore.writeText(file, json.encodeToString(LIST, next))
        }.onFailure { Journal.w(TAG, "Enregistrement impossible : ${it.message}") }
    }

    /** Saves a search; the results on screen count as seen, so only later ones alert. */
    fun add(q: SearchQuery, emule: Boolean, bittorrent: Boolean, seenKeys: List<String>) = change { l ->
        val s = SavedSearch.of(System.currentTimeMillis(), q, emule, bittorrent).copy(seen = seenKeys.takeLast(MAX_SEEN), lastCheck = System.currentTimeMillis())
        l.filterNot { it.query() == q && it.emule == emule && it.bittorrent == bittorrent } + s
    }

    fun remove(id: Long) = change { l -> l.filterNot { it.id == id } }
    /** Synchronisation (CF-90) : ajoute celles de l'autre appareil qui manquent ici, sans rien retirer. */
    fun merge(theirs: List<SavedSearch>) = change { mine ->
        mine + theirs.filter { t -> mine.none { it.id == t.id || (it.query() == t.query() && it.emule == t.emule && it.bittorrent == t.bittorrent) } }
    }
    fun setAlert(id: Long, on: Boolean) = change { l -> l.map { if (it.id == id) it.copy(alert = on) else it } }
    /** The user opened the search: its new results are no longer new. */
    fun opened(id: Long) = change { l -> l.map { if (it.id == id) it.copy(fresh = emptyList()) else it } }

    suspend fun check(force: Boolean, hours: Int, search: (SearchQuery, Boolean, Boolean) -> UnifiedSearch): Int {
        val now = System.currentTimeMillis()
        val due = _list.value.filter { it.alert && (force || Due.passed(it.lastCheck, hours.coerceIn(1, 168) * 3_600_000L, now)) }
        var total = 0
        for (s in due) {
            val q = runCatching { s.query() }.getOrNull() ?: continue
            val snap = withTimeoutOrNull(90_000) {
                var last: fr.lillite.partage.core.SearchSnapshot? = null
                search(q, s.emule, s.bittorrent).run(q).takeWhile { last = it; !it.finished }.collect {}
                last
            } ?: continue
            // « Supprimé depuis » (CF-38) is new information, not a reason to stop alerting as before
            val newHits = snap.hits.filter { it.key !in s.seen && (it.check.marks - fr.lillite.partage.core.HitMark.DELETED - fr.lillite.partage.core.HitMark.DEAD).isEmpty() }
                // OE-61: an exact search alerts only on the names that hold it exactly
                .filter { fr.lillite.partage.core.ExactMatch.keeps(it.title, q) }
            val firstRun = s.seen.isEmpty()
            change { l ->
                l.map {
                    if (it.id != s.id) it else it.copy(
                        lastCheck = now,
                        seen = (it.seen + snap.hits.map { h -> h.key }).distinct().takeLast(MAX_SEEN),
                        fresh = if (firstRun) it.fresh else (it.fresh + newHits.map { h -> h.title }).distinct().takeLast(50),
                    )
                }
            }
            if (!firstRun && newHits.isNotEmpty()) {
                total += newHits.size
                Journal.i(TAG, "${Journal.hidden(s.text)} : ${newHits.size} nouveau(x) résultat(s)")
                notify(s, newHits.map { it.title })
            }
        }
        return total
    }

    private fun notify(s: SavedSearch, titles: List<String>) = runCatching {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, appText(R.string.nt_recherches_canal), NotificationManager.IMPORTANCE_DEFAULT))
        val open = Intent(context, MainActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(EXTRA_SAVED, s.id)
        val pi = PendingIntent.getActivity(context, s.id.toInt(), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val settings = (context.applicationContext as? PartageApp)?.prefs?.settings?.value
        val b = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .setContentTitle(appText(R.string.nt_nouveaux_resultats, s.text, titles.size.toString()))
            .setContentText(titles.first())
            .setStyle(NotificationCompat.InboxStyle().also { st -> titles.take(5).forEach { st.addLine(it) } })
            .setContentIntent(pi)
            .setAutoCancel(true)
        if (settings != null) QuietHours.apply(context, settings, b, "alerte(s) de recherche")
        val n = b.build()
        nm.notify(NOTIFY_BASE + (s.id % 1000).toInt(), n)
    }.onFailure { Journal.w(TAG, "Notification impossible : ${it.message}") }

    companion object {
        private const val TAG = "Recherches"
        private const val CHANNEL = "recherches"
        private const val NOTIFY_BASE = 4000
        private const val MAX_SEEN = 2_000
        private val LIST = kotlinx.serialization.builtins.ListSerializer(SavedSearch.serializer())
        const val EXTRA_SAVED = "recherche_enregistree"
    }
}
