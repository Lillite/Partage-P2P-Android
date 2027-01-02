package fr.lillite.partage

import fr.lillite.partage.core.feed.FeedSourceInfo
import fr.lillite.partage.i18n.appText
import fr.lillite.partage.search.I2pSites
import fr.lillite.partage.search.RssAutomation
import fr.lillite.partage.search.SiteAccess
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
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
    private val readings = ArrayList<Pair<FeedCheck, Job>>()
    private var startedAt = 0L

    /** Starts a series; returns the first page to open. Called, like all the others, on the main thread. */
    fun start(checks: List<FeedCheck>): String? {
        if (checks.isEmpty()) return null
        left = checks.drop(1)
        readings.clear()
        startedAt = System.currentTimeMillis()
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

    /** « Fini » on a site's page: its access is kept and its feeds read again; returns the next page to open. */
    fun passed(url: String, cookies: String?, userAgent: String): String? {
        val check = _step.value?.check ?: return null
        val host = runCatching { java.net.URI(url).host }.getOrNull()
        if (host == null || cookies.isNullOrBlank()) say(appText(R.string.zf_mvm_aucun_cookie_recu, host ?: check.host))
        else {
            SiteAccess.save(host, cookies, userAgent)
            _reading.update { it + check.feeds }
            readings += check to app.io.launch {
                try {
                    app.engines.checkVerified(check.feeds)
                } finally {
                    _reading.update { it - check.feeds }
                }
            }
        }
        return next()
    }

    /** Ends the series (the last site done, or « Annuler »): says what the sites already done gave. */
    fun stop() {
        left = emptyList()
        if (_step.value == null) return
        _step.value = null
        val done = readings.toList()
        if (done.isEmpty()) return
        val since = startedAt
        app.io.launch {
            done.map { it.second }.joinAll()
            say(outcome(done.flatMap { it.first.feeds }, since) ?: appText(R.string.zf_mvm_acces_enregistre, done.joinToString(", ") { it.first.host }))
        }
    }

    private fun outcome(ids: List<String>, since: Long): String? {
        val rss = app.engines.rss
        return message(rss.feeds.filter { it.url in ids }.map { it.name to rss.health(it) }, since)
    }

    companion object {
        /** FX-31: what to tell of the feeds read since [since]: a site that refuses again at once is named, never called a success. */
        fun message(read: List<Pair<String, RssAutomation.Health>>, since: Long): String? {
            val asked = read.filter { it.second.lastTry >= since }
            if (asked.isEmpty()) return null
            val refused = asked.filter { it.second.verifyUrl != null }.map { it.first }
            val failed = asked.filter { it.second.verifyUrl == null && it.second.error != null }
            val ok = asked.filter { it.second.error == null }.map { it.first }
            return listOfNotNull(
                ok.takeIf { it.isNotEmpty() }?.let { appText(R.string.flux_verif_relu, it.joinToString(", ")) },
                refused.takeIf { it.isNotEmpty() }?.let { appText(R.string.flux_verif_refuse, it.joinToString(", ")) },
                failed.takeIf { it.isNotEmpty() }?.let { f -> f.joinToString(" ") { appText(R.string.flux_verif_echec, it.first, it.second.error.orEmpty()) } },
            ).joinToString(" ")
        }
    }
}
