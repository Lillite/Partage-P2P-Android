package fr.lillite.partage.ui

import android.content.Intent
import android.net.ConnectivityManager
import android.net.http.SslError
import android.os.SystemClock
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import fr.lillite.partage.R
import fr.lillite.partage.core.Journal
import fr.lillite.partage.i18n.appText
import fr.lillite.partage.search.FallbackDns
import fr.lillite.partage.search.Http
import fr.lillite.partage.search.PageTunnel
import fr.lillite.partage.search.frontPage
import fr.lillite.partage.search.pageToOpen
import fr.lillite.partage.search.siteOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * DG-72 to DG-74: the opening of a site's page in the app, and what happens when it fails: another way
 * to the site is looked for once (the searches' encrypted DNS), then the app says what went wrong in
 * its own words, never with the page's whole address. All on the main thread but [requested].
 */
@Suppress("TooManyFunctions") // one per event of the page
internal class SitePage(url: String) {
    enum class Cause { NOT_FOUND, REFUSED, TIMEOUT, CERTIFICATE, OTHER }

    /**
     * [front]: the site's front page, for the user's own browser; [blocked]: encrypted DNS knows another way
     * to the site than the phone's network; [oldEngine]: the phone's web engine cannot be given that way.
     */
    data class Failure(
        val cause: Cause, val site: String, val detail: String, val front: String? = null, val blocked: Boolean = false, val oldEngine: Boolean = false,
    )

    private var view: WebView? = null
    private var target = url
    private var tunnel: PageTunnel? = null

    /** Why the site did not open by the phone's own way, once the other way is being tried. */
    private var direct: Failure? = null

    /** The site the page was last sent to, by a link or a redirection (written from any thread). */
    @Volatile private var heading: String? = siteOf(url)

    /** The sites another way was already looked for. */
    private val looked = HashSet<String>()

    /** Counts the fresh starts (see [fresh]). */
    private var round = 0

    /** Counts the failures, for [findOtherWay] to be called after each. */
    private var failures by mutableIntStateOf(0)

    var failure by mutableStateOf<Failure?>(null)
        private set

    /** The engine still shows its own error page, with the whole address: kept out of sight until another page takes its place. */
    var hidden by mutableStateOf(false)
        private set

    /** When the user last touched the page or one of its links, until something was offered for it (0: nothing touched). */
    @Volatile private var touchedAt = 0L

    /** When a touch was last used for a link (see [wanted]). */
    @Volatile private var usedAt = 0L

    /** Asked again, and not on its way yet: what the engine draws meanwhile is still the old page. */
    private var awaited = false
    private var loads = 0

    /** Another way to the site is being looked for. */
    var searching by mutableStateOf(false)
        private set

    /** The failure to tell, once nothing else is being tried. */
    val shownFailure: Failure? get() = failure.takeIf { !searching }

    fun open(view: WebView) {
        this.view = view
        // a new view after the VPN rule held everything: what was tried before no longer says anything
        leaveRelay()
        fresh()
        hidden = false
        load()
    }

    /** Nothing was tried yet: a search still under way from before no longer counts. */
    private fun fresh() {
        looked.clear()
        direct = null
        round++
    }

    /** From shouldInterceptRequest, on any thread: a new page is on its way. */
    fun requested(request: WebResourceRequest) {
        if (request.hasGesture()) followed()
        if (!request.isForMainFrame) return
        going(request)
        view?.post {
            if (view != null) {
                failure = null
                awaited = false
            }
        }
    }

    /** The user's finger. */
    fun touched() { touchedAt = SystemClock.elapsedRealtime() }

    /**
     * A link the engine says was opened by the user: by TalkBack or a keyboard too. It says so for a few
     * seconds after one touch, whatever the page does: not heard again just after a touch was used.
     */
    fun followed() {
        if (usedAt == 0L || SystemClock.elapsedRealtime() - usedAt > GESTURE_MS) touched()
    }

    /** DG-79: one link, magnet or file, per touch, and soon after it: a page that offers some by itself is not listened to. */
    fun wanted(): Boolean {
        val at = touchedAt
        touchedAt = 0L
        val now = SystemClock.elapsedRealtime()
        return (at != 0L && now - at < TOUCH_MS).also { if (it) usedAt = now }
    }

    /** A link or a redirection leads the page itself elsewhere. */
    fun going(request: WebResourceRequest) {
        if (request.isForMainFrame) heading = siteOf(request.url.toString())
    }

    /** A page took the place of the one before: it is drawn, or loaded in full. */
    fun drawn() {
        if (failure != null || awaited || !hidden) return
        hidden = false
        view?.settings?.offscreenPreRaster = false
    }

    fun failed(request: WebResourceRequest, error: WebResourceError) {
        if (!request.isForMainFrame) return
        val cause = when (error.errorCode) {
            WebViewClient.ERROR_HOST_LOOKUP -> Cause.NOT_FOUND
            WebViewClient.ERROR_CONNECT -> Cause.REFUSED
            WebViewClient.ERROR_TIMEOUT -> Cause.TIMEOUT
            WebViewClient.ERROR_FAILED_SSL_HANDSHAKE -> Cause.CERTIFICATE
            else -> Cause.OTHER
        }
        fail(cause, request.url.toString(), error.description?.toString().orEmpty())
    }

    /** A certificate that does not prove the site, for the page itself (not for one of its images). */
    fun refusedCertificate(error: SslError) {
        val site = siteOf(error.url) ?: return
        if (site == heading || site == siteOf(view?.url) || site == siteOf(target)) fail(Cause.CERTIFICATE, error.url, "SSL ${error.primaryError}")
    }

    private fun fail(cause: Cause, address: String, detail: String) {
        // the code alone (« net::ERR_… »): a description may repeat the address
        val code = CODE.find(detail)?.value.orEmpty()
        target = pageToOpen(address)
        val site = siteOf(address).orEmpty()
        val now = Failure(cause, site, code, frontPage(address))
        // the relay was no help: the page goes back to its usual way, and what the relay itself says
        // (« no tunnel ») tells the user nothing: the first cause stays
        val before = direct?.takeIf { it.site == site }
        failure = when {
            before == null -> now
            RELAY.containsMatchIn(code) -> before
            else -> now.copy(blocked = true)
        }
        if (site in tunnel?.sites.orEmpty()) leaveRelay()
        searching = site !in looked
        hidden = true
        // drawn even out of sight: that is how the next page tells that it may be shown
        view?.settings?.offscreenPreRaster = true
        failures++
        Journal.w("Page web", "Page d'un site pas ouverte : ${cause.name} $code")
    }

    /** As long as the page is open: after each failure, one at a time, looks for another way. */
    suspend fun watch() = snapshotFlow { failures }.collect { findOtherWay() }

    /** When encrypted DNS knows another way, the page is asked again by it, once. */
    private suspend fun findOtherWay() {
        val f = failure
        if (f == null || f.site in looked) {
            searching = false
            return
        }
        val during = round
        val other = withContext(Dispatchers.IO) { runCatching { dns.otherWay(f.site) }.getOrDefault(false) }
        if (during == round) looked += f.site
        if (failure == f) failure = f.copy(blocked = other, oldEngine = other && !SiteProxy.available)
        // a page closed meanwhile must not leave a relay behind: from here to its owner, nothing is given up half-way
        if (other && failure?.site == f.site && mayRelay()) withContext(NonCancellable) {
            val way = withContext(Dispatchers.IO) { runCatching { newTunnel(tunnel?.sites.orEmpty() + f.site) }.getOrNull() }
            if (view == null || failure?.site != f.site) way?.close() else if (way != null) return@withContext take(way)
            stopSearching(f)
        } else stopSearching(f)
    }

    /** Nothing else to try for [f], unless the page has since failed on another site. */
    private fun stopSearching(f: Failure) {
        if (failure == null || failure?.site == f.site) searching = false
    }

    private fun take(way: PageTunnel) {
        Journal.i("Page web", "Le réseau bloque ce site par son nom : page redemandée par l'adresse du DNS chiffré")
        direct = failure
        tunnel = way
        SiteProxy.use(way) {
            searching = false
            load()
        }
    }

    /** A proxy set on the phone while the page is open is not gone round either. */
    fun followPhoneProxy() {
        if (tunnel != null && phoneProxy()) leaveRelay()
    }

    private fun phoneProxy() = view?.context?.getSystemService(ConnectivityManager::class.java)?.defaultProxy != null

    /** An encrypted page on the usual port, an engine that can, and no proxy set on the phone: going round it would show the phone's own address. */
    private fun mayRelay(): Boolean {
        val port = target.toUri().port
        val usual = port == sitePort || (port == -1 && sitePort == HTTPS)
        return usual && target.startsWith("https://") && SiteProxy.available && !phoneProxy()
    }

    /** « Réessayer »: everything from the start, the other way included. */
    fun retry() {
        fresh()
        load()
    }

    private fun load() {
        val v = view ?: return
        failure = null
        awaited = true
        heading = siteOf(target)
        v.loadUrl(target)
        // (a page the site keeps on the phone is not asked of the network: it would never be seen on its way)
        val asked = ++loads
        v.postDelayed({ if (asked == loads) awaited = false }, ON_ITS_WAY_MS)
    }

    fun released() { view = null }

    /** The page is closed: see [released] for its view alone. */
    fun close() {
        view = null
        leaveRelay()
    }

    private fun leaveRelay() {
        tunnel?.let(SiteProxy::leave)
        tunnel = null
    }

    internal companion object {
        private const val HTTPS = 443
        private const val TOUCH_MS = 10_000L
        private const val GESTURE_MS = 6_000L
        private const val ON_ITS_WAY_MS = 2_000L

        /** Replaced by the tests: what encrypted DNS knows, and the relay to some sites. */
        @VisibleForTesting var dns: FallbackDns = Http.dns

        @VisibleForTesting var newTunnel: (Set<String>) -> PageTunnel = { PageTunnel(it) }

        @VisibleForTesting var sitePort = HTTPS

        private val RELAY = Regex("TUNNEL|PROXY")
        private val CODE = Regex("(?:net::)?ERR_[A-Z0-9_]+|SSL \\d+")
    }
}

/** DG-72: the relay the app's web pages go through. The engine has one setting for all its pages: one owner at a time. */
private object SiteProxy {
    private var owner: PageTunnel? = null

    /** The phone's web engine can be given a relay for one site only (any engine updated since 2022). */
    val available: Boolean by lazy { runCatching { supported() }.getOrDefault(false) }

    private fun supported() = WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE) && WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE_REVERSE_BYPASS)

    fun use(tunnel: PageTunnel, ready: () -> Unit) {
        // (asked again in place: Android Lint only follows the question when it is next to the call)
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) return
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE_REVERSE_BYPASS)) return
        // closed only once the engine has left it: its port must never be another app's while pages still go there
        val before = owner
        owner = tunnel
        // the blocked site's encrypted pages only: everything else keeps its usual way, and its rules
        val rule = ProxyConfig.Builder().addProxyRule("http://127.0.0.1:${tunnel.port}", ProxyConfig.MATCH_HTTPS)
            .apply { tunnel.sites.forEach { addBypassRule("$it:${tunnel.sitePort}") } }.setReverseBypassEnabled(true).build()
        ProxyController.getInstance().setProxyOverride(rule, Runnable::run) {
            before?.close()
            onMain(ready)
        }
    }

    fun leave(tunnel: PageTunnel) {
        if (owner === tunnel && WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            owner = null
            ProxyController.getInstance().clearProxyOverride(Runnable::run) { tunnel.close() }
        } else tunnel.close()
    }

    private fun onMain(run: () -> Unit) { android.os.Handler(android.os.Looper.getMainLooper()).post(run) }
}

/** DG-74: why the site's page did not open, in the app's words, and what can be done. */
@Composable
internal fun SitePageFailure(failure: SitePage.Failure, retry: () -> Unit) {
    val context = LocalContext.current
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(appText(R.string.page_site_echec, failure.site), style = MaterialTheme.typography.titleMedium)
        val why = when (failure.cause) {
            SitePage.Cause.NOT_FOUND -> R.string.page_site_introuvable
            SitePage.Cause.REFUSED -> R.string.page_site_refusee
            SitePage.Cause.TIMEOUT -> R.string.page_site_delai
            SitePage.Cause.CERTIFICATE -> R.string.page_site_certificat
            SitePage.Cause.OTHER -> R.string.page_site_autre
        }
        Text(appText(why))
        if (failure.blocked) Text(appText(R.string.page_site_bloque))
        if (failure.oldEngine) Text(appText(R.string.page_site_moteur))
        if (failure.detail.isNotEmpty()) Text(appText(R.string.page_site_detail, failure.detail), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(retry) { Text(appText(R.string.page_site_reessayer)) }
            OutlinedButton({
                failure.front?.let { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, it.toUri())) } }
            }) { Text(appText(R.string.page_site_navigateur)) }
        }
        Text(appText(R.string.page_site_navigateur_aide), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
