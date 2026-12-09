package fr.lillite.partage.wishes

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import fr.lillite.partage.MainActivity
import fr.lillite.partage.core.Category
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.core.SearchSnapshot
import fr.lillite.partage.core.UnifiedSearch
import fr.lillite.partage.core.search.Series
import fr.lillite.partage.core.search.Wishlist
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
        if (f.isFile) json.decodeFromString(s, f.readText()) else emptyList()
    }.getOrElse { Journal.w(TAG, "${f.name} illisible : ${it.message}"); emptyList() }

    private fun <T> save(f: File, s: kotlinx.serialization.KSerializer<List<T>>, list: List<T>) = runCatching {
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(json.encodeToString(s, list))
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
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

    /**
     * Runs what is due: the wishes every [hours] hours, the series' calendars twice a day and their
     * aired episodes every [hours] hours. Returns the titles downloaded. At most [maxSearches]
     * searches per run, so that a long list never floods the sources.
     */
    suspend fun check(
        force: Boolean,
        hours: Int,
        search: (SearchQuery, Boolean, Boolean) -> UnifiedSearch,
        autoAllowed: (String) -> Boolean,
        download: suspend (String) -> Unit,
        episodes: suspend (Int) -> List<Series.Episode>,
        maxSearches: Int = 12,
    ): List<String> {
        val now = System.currentTimeMillis()
        val every = hours.coerceIn(1, 168) * 3_600_000L
        val taken = ArrayList<String>()
        var budget = maxSearches

        for (w in _wishes.value.filter { it.enabled && !it.done && (force || now - it.lastCheck >= every) }) {
            if (budget-- <= 0) break
            val q = SearchQuery(w.text, runCatching { Category.valueOf(w.category) }.getOrDefault(Category.ALL))
            val pick = run(q, w.criteria, search)?.let { Wishlist.pick(w.text, w.criteria.core(), it.hits, autoAllowed) }
            if (pick != null && runCatching { download(pick.link.link) }.isSuccess) {
                Journal.i(TAG, "Souhait « ${w.text} » trouvé : ${pick.hit.title}")
                taken += pick.hit.title
                notify("Souhait trouvé : ${w.text}", pick.hit.title, w.id)
                changeWishes { l -> l.map { if (it.id == w.id) it.copy(lastCheck = now, gotTitle = pick.hit.title, gotAt = now) else it } }
            } else {
                changeWishes { l -> l.map { if (it.id == w.id) it.copy(lastCheck = now) else it } }
            }
        }

        for (s in _shows.value.filter { it.enabled }) {
            var show = s
            if (force || now - show.lastCalendar >= CALENDAR_MS) {
                runCatching { episodes(show.tvmaze) }.onSuccess { eps ->
                    show = show.copy(lastCalendar = now, episodes = eps.map { FollowedShow.Ep(it.season, it.number, it.name, it.airedAt) })
                    val snapshot = show
                    changeShows { l -> l.map { if (it.tvmaze == snapshot.tvmaze) it.copy(lastCalendar = now, episodes = snapshot.episodes) else it } }
                }.onFailure { Journal.w(TAG, "Calendrier de « ${show.name} » : ${it.message}") }
            }
            if (!force && now - show.lastCheck < every) continue
            for (e in show.due(now, AIR_DELAY_MS).take(3)) {
                if (budget-- <= 0) break
                val code = Series.code(e.season, e.number)
                val q = SearchQuery(Series.query(show.name, e), Category.VIDEO)
                val pick = run(q, show.criteria, search)?.let { Wishlist.pick(show.name, show.criteria.core(e.season, e.number), it.hits, autoAllowed) }
                if (pick != null && runCatching { download(pick.link.link) }.isSuccess) {
                    Journal.i(TAG, "« ${show.name} » $code trouvé : ${pick.hit.title}")
                    taken += pick.hit.title
                    notify("${show.name} $code", pick.hit.title, show.tvmaze.toLong())
                    changeShows { l -> l.map { if (it.tvmaze == show.tvmaze) it.copy(got = it.got + code) else it } }
                }
            }
            changeShows { l -> l.map { if (it.tvmaze == show.tvmaze) it.copy(lastCheck = now) else it } }
        }
        return taken
    }

    private suspend fun run(q: SearchQuery, c: WishCriteria, search: (SearchQuery, Boolean, Boolean) -> UnifiedSearch): SearchSnapshot? =
        withTimeoutOrNull(90_000) {
            var last: SearchSnapshot? = null
            search(q, c.emule, c.bittorrent).run(q).takeWhile { last = it; !it.finished }.collect {}
            last
        }

    private fun notify(title: String, text: String, id: Long) = runCatching {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Liste de souhaits et séries", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(
            context, 7600, Intent(context, MainActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title).setContentText("Téléchargement lancé : $text").setContentIntent(open).setAutoCancel(true)
        val settings = (context.applicationContext as? fr.lillite.partage.PartageApp)?.prefs?.settings?.value
        if (settings != null) fr.lillite.partage.QuietHours.apply(context, settings, b, "souhait(s) trouvé(s)")
        nm.notify(NOTIFY_BASE + (id % 1000).toInt(), b.build())
    }

    companion object {
        private const val TAG = "Souhaits"
        private const val CHANNEL = "souhaits"
        private const val NOTIFY_BASE = 7700
        /** TVmaze's calendar is read twice a day at most. */
        private const val CALENDAR_MS = 12 * 3_600_000L
        /** Files of an episode appear some time after it airs: searched one hour after. */
        private const val AIR_DELAY_MS = 3_600_000L
    }
}
