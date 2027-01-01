package fr.lillite.partage.wishes

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import fr.lillite.partage.MainActivity
import fr.lillite.partage.R
import fr.lillite.partage.core.Category
import fr.lillite.partage.core.Due
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.SearchSnapshot
import fr.lillite.partage.core.UnifiedSearch
import fr.lillite.partage.core.files.decodeStored
import fr.lillite.partage.core.search.Series
import fr.lillite.partage.core.search.Wishlist
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * The wishlist and the followed series, in two JSON files, and their check: each due wish is
 * searched on the networks it allows, and the result [Wishlist.pick] chooses is downloaded.
 * [autoAllowed] says which sources may start a download without the user: never a site where
 * the user has an account, nor an indexer they added (it may be private).
 */
class Wishes(private val context: Context, dir: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val wishFile = File(dir, "souhaits.json")
    private val showFile = File(dir, "series-suivies.json")

    private val _wishes = MutableStateFlow(load(wishFile, ListSerializer(Wish.serializer())))
    val wishes: StateFlow<List<Wish>> = _wishes.asStateFlow()
    private val _shows = MutableStateFlow(load(showFile, ListSerializer(FollowedShow.serializer())))
    val shows: StateFlow<List<FollowedShow>> = _shows.asStateFlow()

    private fun <T> load(f: File, s: kotlinx.serialization.KSerializer<List<T>>): List<T> = runCatching {
        fr.lillite.partage.core.security.PrivateStore.readText(f)?.let { json.decodeStored(s, it, f) } ?: emptyList()
    }.getOrElse { Journal.w(TAG, "${f.name} illisible : ${it.message}"); emptyList() }

    private fun <T> save(f: File, s: kotlinx.serialization.KSerializer<List<T>>, list: List<T>) = runCatching {
        fr.lillite.partage.core.security.PrivateStore.writeText(f, json.encodeToString(s, list))
    }.onFailure { Journal.w(TAG, "Enregistrement impossible : ${it.message}") }

    @Synchronized fun changeWishes(f: (List<Wish>) -> List<Wish>) {
        val next = f(_wishes.value); _wishes.value = next; save(wishFile, ListSerializer(Wish.serializer()), next)
    }

    @Synchronized fun changeShows(f: (List<FollowedShow>) -> List<FollowedShow>) {
        val next = f(_shows.value); _shows.value = next; save(showFile, ListSerializer(FollowedShow.serializer()), next)
    }

    fun addWish(text: String, category: Category, criteria: WishCriteria) = changeWishes { l ->
        l + Wish(System.currentTimeMillis(), text.trim(), category.name, criteria)
    }

    fun follow(tvmaze: Int, name: String, criteria: WishCriteria, pastToo: Boolean) = changeShows { l ->
        l.filterNot { it.tvmaze == tvmaze } + FollowedShow(tvmaze, name, System.currentTimeMillis(), pastToo, criteria)
    }

    /** Something enabled to look for: otherwise a check does nothing at all. */
    fun hasWork(): Boolean = _wishes.value.any { it.enabled && !it.done } || _shows.value.any { it.enabled }

    /** One check at a time: two at once could take the same wish twice. */
    private val busy = kotlinx.coroutines.sync.Mutex()

    /** When the last searches ran, for a cap per hour (a check runs every minute while the app runs). */
    private val recent = ArrayDeque<Long>()

    /**
     * Runs what is due: the wishes every [hours] hours, the series' calendars twice a day and their
     * aired episodes every [hours] hours. Returns the titles downloaded, or null when a check is
     * already running. At most [perHour] searches in any hour, so that a long list never floods
     * the sources; what is left waits for the next run.
     */
    suspend fun check(
        force: Boolean,
        hours: Int,
        search: (SearchQuery, Boolean, Boolean) -> UnifiedSearch,
        autoAllowed: (String) -> Boolean,
        download: suspend (String) -> Unit,
        episodes: suspend (Int) -> List<Series.Episode>,
        perHour: Int = 12,
    ): List<String>? {
        if (!busy.tryLock()) return null
        try {
            return checkLocked(force, hours, search, autoAllowed, download, episodes, perHour)
        } finally {
            busy.unlock()
        }
    }

    private suspend fun checkLocked(
        force: Boolean,
        hours: Int,
        search: (SearchQuery, Boolean, Boolean) -> UnifiedSearch,
        autoAllowed: (String) -> Boolean,
        download: suspend (String) -> Unit,
        episodes: suspend (Int) -> List<Series.Episode>,
        perHour: Int,
    ): List<String> {
        val now = System.currentTimeMillis()
        val every = hours.coerceIn(1, 168) * 3_600_000L
        val taken = ArrayList<String>()
        while (recent.isNotEmpty() && Due.passed(recent.first(), 3_600_000L, now)) recent.removeFirst()
        fun spend(): Boolean = (recent.size < perHour).also { if (it) recent.addLast(System.currentTimeMillis()) }

        for (w in _wishes.value.filter { it.enabled && !it.done && (force || Due.passed(it.lastCheck, every, now)) }.sortedBy { it.lastCheck }) {
            if (!spend()) return taken
            val q = SearchQuery(w.text, runCatching { Category.valueOf(w.category) }.getOrDefault(Category.ALL))
            // an error never stops the others, and the wish waits its usual time before the next try
            val pick = runCatching { run(q, w.criteria, search)?.let { Wishlist.pick(w.text, w.criteria.core(), it.hits, autoAllowed) } }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; Journal.w(TAG, "Souhait ${Journal.hidden(w.text)} : ${it.message}") }
                .getOrNull()
            if (pick != null && tryDownload(download, pick.link.link)) {
                Journal.i(TAG, "Souhait ${Journal.hidden(w.text)} trouvé : ${Journal.hidden(pick.hit.title)}")
                taken += pick.hit.title
                notify(appText(R.string.nt_souhait_trouve, w.text), pick.hit.title, "souhait-${w.id}")
                changeWishes { l -> l.map { if (it.id == w.id) it.copy(lastCheck = now, gotTitle = pick.hit.title, gotAt = now) else it } }
            } else {
                changeWishes { l -> l.map { if (it.id == w.id) it.copy(lastCheck = now) else it } }
            }
        }

        for (s in _shows.value.filter { it.enabled }) {
            var show = s
            if (force || Due.passed(show.lastCalendar, CALENDAR_MS, now)) {
                runCatching { episodes(show.tvmaze) }.onSuccess { eps ->
                    show = show.copy(lastCalendar = now, episodes = eps.map { FollowedShow.Ep(it.season, it.number, it.name, it.airedAt) })
                    val snapshot = show
                    changeShows { l -> l.map { if (it.tvmaze == snapshot.tvmaze) it.copy(lastCalendar = now, episodes = snapshot.episodes) else it } }
                }.onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    // TVmaze unreachable or the show gone: tried again in an hour, not at every run
                    Journal.w(TAG, "Calendrier de ${Journal.hidden(show.name)} : ${it.message}")
                    val retry = now - CALENDAR_MS + CALENDAR_RETRY_MS
                    show = show.copy(lastCalendar = retry)
                    changeShows { l -> l.map { e -> if (e.tvmaze == s.tvmaze) e.copy(lastCalendar = retry) else e } }
                }
            }
            if (!force && !Due.passed(show.lastCheck, every, now)) continue
            // The least recently searched first: an episode never found does not hold back the next ones.
            val due = show.due(now, AIR_DELAY_MS).sortedBy { show.tried[Series.code(it.season, it.number)] ?: 0L }
            var complete = true
            for (e in due.take(EPISODES_PER_RUN)) {
                if (!spend()) { complete = false; break }
                val code = Series.code(e.season, e.number)
                val q = SearchQuery(Series.query(show.name, e), Category.VIDEO)
                val pick = runCatching {
                    run(q, show.criteria, search)?.let { Wishlist.pick(show.name, show.criteria.core(e.season, e.number), it.hits, autoAllowed) }
                }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; Journal.w(TAG, "${Journal.hidden(show.name)} $code : ${it.message}") }.getOrNull()
                val got = pick != null && tryDownload(download, pick.link.link)
                if (got) {
                    Journal.i(TAG, "${Journal.hidden(show.name)} $code trouvé : ${Journal.hidden(pick!!.hit.title)}")
                    taken += pick.hit.title
                    notify("${show.name} $code", pick.hit.title, "serie-${show.tvmaze}-$code")
                }
                changeShows { l -> l.map { if (it.tvmaze == show.tvmaze) it.copy(got = if (got) it.got + code else it.got, tried = it.tried + (code to now)) else it } }
            }
            if (due.size > EPISODES_PER_RUN) complete = false
            // Searched again at the next run when some episodes had to wait, after [hours] otherwise.
            if (complete) changeShows { l -> l.map { if (it.tvmaze == show.tvmaze) it.copy(lastCheck = now) else it } }
            if (recent.size >= perHour) break
        }
        return taken
    }

    private suspend fun tryDownload(download: suspend (String) -> Unit, link: String): Boolean =
        runCatching { download(link) }.onFailure {
            if (it is kotlinx.coroutines.CancellationException) throw it
            Journal.w(TAG, "Téléchargement non lancé : ${it.message}")
        }.isSuccess

    private suspend fun run(q: SearchQuery, c: WishCriteria, search: (SearchQuery, Boolean, Boolean) -> UnifiedSearch): SearchSnapshot? =
        withTimeoutOrNull(90_000) {
            var last: SearchSnapshot? = null
            search(q, c.emule, c.bittorrent).run(q).takeWhile { last = it; !it.finished }.collect {}
            last
        }

    /** One notification per wish or episode, under its own tag: never in another feature's numbers. */
    private fun notify(title: String, text: String, tag: String) = runCatching {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, appText(R.string.nt_souhaits_canal), NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(
            context, 7600, Intent(context, MainActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title).setContentText(appText(R.string.nt_telechargement_lance, text)).setContentIntent(open).setAutoCancel(true)
        val settings = (context.applicationContext as? fr.lillite.partage.PartageApp)?.prefs?.settings?.value
        if (settings != null) fr.lillite.partage.QuietHours.apply(context, settings, b, "souhait(s) trouvé(s)")
        nm.notify(tag, NOTIFY_ID, b.build())
    }

    companion object {
        private const val TAG = "Souhaits"
        private const val CHANNEL = "souhaits"
        private const val NOTIFY_ID = 1
        /** TVmaze's calendar is read twice a day at most. */
        private const val CALENDAR_MS = 12 * 3_600_000L
        /** Files of an episode appear some time after it airs: searched one hour after. */
        private const val AIR_DELAY_MS = 3_600_000L
        /** A calendar that could not be read is asked again an hour later. */
        private const val CALENDAR_RETRY_MS = 3_600_000L
        /** Episodes of one series searched per run, the least recently searched first. */
        private const val EPISODES_PER_RUN = 3
    }
}
