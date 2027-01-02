package fr.lillite.partage.ui

import android.content.Intent
import android.net.ConnectivityManager
import android.net.http.SslError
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * DG-72 to DG-74: the opening of a site's page in the app, and what happens when it fails: another way
 * to the site is looked for once (the searches' encrypted DNS), then the app says what went wrong in
 * its own words, never with the page's whole address. All on the main thread but [requested].
 */
@Suppress("TooManyFunctions") // one per event of the page
internal class SitePage(url: String) {
    enum class Cause { NOT_FOUND, REFUSED, TIMEOUT, CERTIFICATE, OTHER }

    /** [front]: the site's front page, for the user's own browser; [blocked]: encrypted DNS knows another way to the site than the phone's network. */
    data class Failure(val cause: Cause, val site: String, val detail: String, val front: String? = null, val blocked: Boolean = false)

    private var view: WebView? = null
    private var target = url
    private var tunnel: PageTunnel? = null

    /** The sites another way was already looked for. */
    private val looked = HashSet<String>()

    /** Counts the failures, for [findOtherWay] to be called once for each. */
    var failures by mutableIntStateOf(0)
        private set

    var failure by mutableStateOf<Failure?>(null)
        private set

    /** Another way to the site is being looked for. */
    var searching by mutableStateOf(false)
        private set

    /** The failure to tell, once nothing else is being tried. */
    val shownFailure: Failure? get() = failure.takeIf { !searching }

    fun open(view: WebView) {
        this.view = view
        failure = null
        view.loadUrl(target)
    }

    /** From shouldInterceptRequest, on any thread: a new page is on its way. */
    fun requested(request: WebResourceRequest) {
        if (request.isForMainFrame) view?.post {
            if (view != null) failure = null
        }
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
        val shown = view?.url ?: target
        if (hostOf(error.url) == hostOf(shown) || hostOf(error.url) == hostOf(target)) fail(Cause.CERTIFICATE, error.url, "SSL ${error.primaryError}")
    }

    private fun fail(cause: Cause, address: String, detail: String) {
        // the code alone (« net::ERR_… »): a description may repeat the address
        val code = CODE.find(detail)?.value.orEmpty()
        target = pageToOpen(address)
        val site = hostOf(address).orEmpty()
        // the relay was no help: the page goes back to its usual way
        if (site in tunnel?.sites.orEmpty()) leaveRelay()
        searching = site !in looked
        failure = Failure(cause, site, code, frontPage(address))
        failures++
        Journal.w("Page web", "Page d'un site pas ouverte : ${cause.name} $code")
    }

    /** After a failure: when encrypted DNS knows another way, the page is asked again by it, once. */
    suspend fun findOtherWay() {
        val f = failure ?: return
        if (!looked.add(f.site)) return
        val other = withContext(Dispatchers.IO) { runCatching { dns.otherWay(f.site) }.getOrDefault(false) }
        if (failure == f) failure = f.copy(blocked = other)
        val way = if (failure?.site == f.site && other && mayRelay()) withContext(Dispatchers.IO) { runCatching { newTunnel(tunnel?.sites.orEmpty() + f.site) }.getOrNull() } else null
        if (way == null || view == null) {
            way?.close()
            searching = false
            return
        }
        Journal.i("Page web", "Le réseau bloque ce site par son nom : page redemandée par l'adresse du DNS chiffré")
        tunnel = way
        SiteProxy.use(way) {
            searching = false
            load()
        }
    }

    /** An encrypted page on the usual port, an engine that can, and no proxy set on the phone: going round it would show the phone's own address. */
    private fun mayRelay(): Boolean {
        val port = target.toUri().port
        val usual = port == sitePort || (port == -1 && sitePort == HTTPS)
        val proxied = view?.context?.getSystemService(ConnectivityManager::class.java)?.defaultProxy != null
        return usual && target.startsWith("https://") && SiteProxy.available && !proxied
    }

    /** « Réessayer »: everything from the start, the other way included. */
    fun retry() {
        looked.clear()
        load()
    }

    private fun load() {
        val v = view ?: return
        failure = null
        v.loadUrl(target)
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

        /** Replaced by the tests: what encrypted DNS knows, and the relay to some sites. */
        @VisibleForTesting var dns: FallbackDns = Http.dns

        @VisibleForTesting var newTunnel: (Set<String>) -> PageTunnel = { PageTunnel(it) }

        @VisibleForTesting var sitePort = HTTPS

        private val CODE = Regex("(?:net::)?ERR_[A-Z0-9_]+|SSL \\d+")
    }
}

private fun hostOf(u: String?): String? = runCatching { java.net.URI(u).host }.getOrNull()

/** DG-72: the relay the app's web pages go through. The engine has one setting for all its pages: one owner at a time. */
private object SiteProxy {
    private var owner: PageTunnel? = null

    /** The phone's web engine can be given a relay for one site only (any engine updated since 2022). */
    val available: Boolean by lazy { runCatching { supported() }.getOrDefault(false) }

    private fun supported() = WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE) && WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE_REVERSE_BYPASS)

    fun use(tunnel: PageTunnel, ready: () -> Unit) {
        // (asked again in place: Android Lint only follows the question when it is next to the call)
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE) || !WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE_REVERSE_BYPASS)) return
        owner?.close()
        owner = tunnel
        // the blocked site's encrypted pages only: everything else keeps its usual way, and its rules
        val rule = ProxyConfig.Builder().addProxyRule("http://127.0.0.1:${tunnel.port}", ProxyConfig.MATCH_HTTPS)
            .apply { tunnel.sites.forEach(::addBypassRule) }.setReverseBypassEnabled(true).build()
        ProxyController.getInstance().setProxyOverride(rule, Runnable::run) { onMain(ready) }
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
