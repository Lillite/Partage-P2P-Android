package fr.lillite.partage

import android.webkit.CookieManager
import fr.lillite.partage.core.feed.FeedSourceInfo
import fr.lillite.partage.i18n.appText
import fr.lillite.partage.search.I2pSites
import fr.lillite.partage.search.RssAutomation
import fr.lillite.partage.search.SiteAccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** FX-28: a site whose check holds [feeds] back: [url] is the page to open, [name] what the screen calls it. */
data class FeedCheck(val host: String, val url: String, val name: String, val feeds: Set<String>) {
    companion object {
        /** The sites to open for [sources]: one page per site, even when several feeds wait for it. */
        fun of(sources: List<FeedSourceInfo>): List<FeedCheck> = sources
            .filter { it.enabled }
            .mapNotNull { s ->
                // LD-41: the app's page reaches the Internet only
                val url = s.verifyUrl?.takeIf { !I2pSites.isI2pUrl(it) } ?: return@mapNotNull null
                val host = runCatching { java.net.URI(url).host }.getOrNull() ?: return@mapNotNull null
                Triple(SiteAccess.key(host), url, s)
            }
            .groupBy { it.first }
            .map { (host, waiting) ->
                FeedCheck(host, waiting.first().second, waiting.joinToString(", ") { it.third.name }, waiting.mapTo(LinkedHashSet()) { it.third.id })
            }
    }
}

/**
 * FX-29 to FX-31: the checks of the Flux, passed by the user one site after the other in the app's
 * page. Each site's feeds are read again as soon as its check is done; what came of it is said once
 * at the end. Nothing is passed for the user.
 */
class FeedChecks(private val app: PartageApp, private val say: (String) -> Unit) {
    /** The site on screen, its place in the series and how many there are. */
    data class Step(val check: FeedCheck, val number: Int, val total: Int)

    private val _step = MutableStateFlow<Step?>(null)
    val step: StateFlow<Step?> = _step.asStateFlow()

    private val _reading = MutableStateFlow<Set<String>>(emptySet())

    /** The feeds being read again. */
    val reading: StateFlow<Set<String>> = _reading.asStateFlow()

    private var left: List<FeedCheck> = emptyList()

    /** A site done in this series: when « Fini » was pressed, and its reading (null: it gave no access). */
    private class Done(val check: FeedCheck, val at: Long, val reading: Deferred<Boolean>?)

    private val done = ArrayList<Done>()

    /** Whether [feed] still waits for a check, now: the list on screen is a few seconds behind. */
    fun waits(feed: String): Boolean = app.engines.rss.let { rss -> rss.feeds.firstOrNull { it.url == feed }?.let(rss::health)?.verifyUrl != null }

    /** Starts a series; returns the first page to open. Called, like all the others, on the main thread. */
    fun start(checks: List<FeedCheck>): String? {
        if (checks.isEmpty()) return null
        left = checks.drop(1)
        done.clear()
        _step.value = Step(checks.first(), 1, checks.size)
        return checks.first().url
    }

    /** The next page to open; null, and the outcome said, when it was the last. */
    fun next(): String? {
        val now = _step.value ?: return null
        val following = left.firstOrNull() ?: run {
            stop()
            return null
        }
        left = left.drop(1)
        _step.value = Step(following, now.number + 1, now.total)
        return following.url
    }

    /**
     * « Fini » on a site's page, now at [url]: its access is kept and its feeds read again; returns the
     * next page to open. The page may have ended on another host (sign-in, moved site): what the
     * browser holds for the feed's own site is kept too.
     */
    fun passed(url: String, cookies: String?, userAgent: String): String? {
        val check = _step.value?.check ?: return null
        val end = runCatching { java.net.URI(url).host }.getOrNull()?.takeIf { !cookies.isNullOrBlank() }
        val own = CookieManager.getInstance().getCookie(check.url)?.takeIf { it.isNotBlank() }
        end?.let { SiteAccess.save(it, cookies.orEmpty(), userAgent) }
        own?.let { SiteAccess.save(check.host, it, userAgent) }
        done += Done(check, System.currentTimeMillis(), if (end == null && own == null) null else read(check.feeds))
        return next()
    }

    private fun read(feeds: Set<String>): Deferred<Boolean> {
        _reading.update { it + feeds }
        return app.io.async {
            try {
                runCatching { app.engines.checkVerified(feeds) }.onFailure { if (it is CancellationException) throw it }.getOrDefault(true)
            } finally {
                _reading.update { it - feeds }
            }
        }
    }

    /** Ends the series (the last site done, or « Annuler »): says what the sites already done gave. */
    fun stop() {
        left = emptyList()
        if (_step.value == null) return
        _step.value = null
        val all = done.toList()
        if (all.isEmpty()) return
        app.io.launch {
            val rss = app.engines.rss
            val offline = all.filter { it.reading?.await() == false }
            val read = (all - offline.toSet()).filter { it.reading != null }
                .flatMap { d -> rss.feeds.filter { it.url in d.check.feeds }.map { it.name to rss.health(it) }.filter { it.second.lastTry >= d.at } }
            val said = message(read, all.filter { it.reading == null }.map { it.check.name }, offline.map { it.check.name })
            say(said.ifEmpty { appText(R.string.zf_mvm_acces_enregistre, all.joinToString(", ") { it.check.host }) })
        }
    }

    companion object {
        /**
         * FX-31: what came of the series. A site that refuses again at once is named, never called a
         * success; nor is one that gave no access ([without]) or was not asked, the phone being [offline].
         */
        fun message(read: List<Pair<String, RssAutomation.Health>>, without: List<String> = emptyList(), offline: List<String> = emptyList()): String {
            fun line(text: Int, names: List<String>) = names.takeIf { it.isNotEmpty() }?.let { appText(text, it.joinToString(", ")) }
            return (
                listOfNotNull(
                    line(R.string.flux_verif_relu, read.filter { it.second.error == null }.map { it.first }),
                    line(R.string.flux_verif_refuse, read.filter { it.second.verifyUrl != null }.map { it.first }),
                ) + read.filter { it.second.verifyUrl == null && it.second.error != null }.map { appText(R.string.flux_verif_echec, it.first, it.second.error.orEmpty()) } +
                    listOfNotNull(line(R.string.flux_verif_sans_acces, without), line(R.string.flux_verif_hors_ligne, offline))
                ).joinToString(" ")
        }
    }
}
