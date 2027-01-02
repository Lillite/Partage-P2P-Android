package fr.lillite.partage.ui

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import fr.lillite.partage.R
import fr.lillite.partage.WebPageSettings
import fr.lillite.partage.WebPages
import fr.lillite.partage.i18n.appText

/**
 * AF-31 to AF-35: the look of one web page shown in the app (dark, forced zoom, text size), shared by
 * every WebView. Neither the browser's identity nor the cookies are touched, and nothing of the page
 * is read: the only script ever added rewrites the page's zoom rule.
 *
 * Call [create] to make the WebView, [requested], [failed], [started] and [finished] from its client,
 * [apply] from AndroidView's update and [released] from its onRelease.
 */
internal class WebPageLook {
    private var view: WebView? = null
    private var theme: ContextThemeWrapper? = null
    private var settings = WebPageSettings()
    private var appDark = false
    private var site: String? = null
    private var finished = false
    private var phoneTextZoom = 100
    private var zoomAdded = false

    /** The page shown is an anti-robot check. Written by the page's own threads too, hence [lock]. */
    private var check = false

    /** The same for the page on its way, from its first request until it replaces the one shown; null: none. */
    private var nextCheck: Boolean? = null
    private val lock = Any()

    /** AF-35: the page shown is an anti-robot check, where the zoom is not forced. */
    var isCheck by mutableStateOf(false)
        private set

    fun create(context: Context, settings: WebPageSettings, appDark: Boolean, url: String): WebView {
        this.settings = settings
        this.appDark = appDark
        site = WebPages.siteOf(url)
        // a new view (made again once the network is back) knows nothing of the pages before it
        finished = false
        zoomAdded = false
        isCheck = false
        synchronized(lock) {
            check = false
            nextCheck = null
        }
        // The page's engine takes « dark or light » from the theme of the context the view is made with.
        val themed = ContextThemeWrapper(context, themeOf(look().dark))
        val made = WebView(themed)
        // DG-75: said outright, or the engine takes the screen's height (« 100vh ») for zero and such pages collapse
        made.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        theme = themed
        view = made
        phoneTextZoom = made.settings.textZoom
        // Two fingers zoom on every page that allows it (without this, on none), and no old +/- buttons.
        made.getSettings().setSupportZoom(true)
        made.getSettings().setBuiltInZoomControls(true)
        made.getSettings().setDisplayZoomControls(false)
        refresh()
        return made
    }

    /** From AndroidView's onRelease, before the view is destroyed: a late request must not reach it. */
    fun released() {
        view = null
        theme = null
    }

    fun apply(settings: WebPageSettings, appDark: Boolean) {
        if (settings == this.settings && appDark == this.appDark) return
        this.settings = settings
        this.appDark = appDark
        refresh()
    }

    /** From shouldInterceptRequest, on any thread. */
    fun requested(request: WebResourceRequest) {
        if (request.isForMainFrame) synchronized(lock) { nextCheck = false }
        if (WebPages.isRobotCheck(request.url.toString())) checkSeen()
    }

    /** From onReceivedHttpError: a check page is most often sent with an error code (403, 503). */
    fun failed(request: WebResourceRequest) {
        if (request.isForMainFrame) checkSeen()
    }

    private fun checkSeen() {
        synchronized(lock) {
            check = true
            if (nextCheck != null) nextCheck = true
        }
        // a check that comes once the page is there (after « Se connecter »): our script goes away
        view?.post { if (finished) showCheck() }
    }

    private fun showCheck() {
        isCheck = synchronized(lock) { check }
        refresh()
    }

    fun started(url: String?) {
        finished = false
        zoomAdded = false
        isCheck = false
        synchronized(lock) {
            // the address itself too: a redirection is never announced by a request
            check = nextCheck == true || WebPages.isRobotCheck(url.orEmpty())
            nextCheck = null
        }
        site = WebPages.siteOf(url)
        refresh()
    }

    fun finished(url: String?) {
        finished = true
        site = WebPages.siteOf(url)
        showCheck()
    }

    private fun look() = WebPages.look(settings, site, appDark)

    private fun refresh() {
        val v = view ?: return
        val look = look()
        theme?.setTheme(themeOf(look.dark))
        // A site with its own dark colours uses them; the others are darkened by the page's engine.
        // (asked again in place: Android Lint only follows the question when it is next to the call)
        if (darkensPages() && WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) WebSettingsCompat.setAlgorithmicDarkeningAllowed(v.settings, look.dark)
        v.settings.textZoom = phoneTextZoom * look.textPercent / 100
        if (!finished) return
        val force = look.forceZoom && !synchronized(lock) { check }
        if (force && !zoomAdded) {
            zoomAdded = true
            v.evaluateJavascript(FORCE_ZOOM, null)
        } else if (!force && zoomAdded) {
            zoomAdded = false
            v.evaluateJavascript(OWN_ZOOM, null)
        }
    }

    companion object {
        /** The phone's web engine knows how to darken a page (any engine updated since 2022). */
        fun darkensPages(): Boolean = darkens

        // no web engine at all (removed or disabled) makes the question itself fail
        private val darkens by lazy { runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING) }.getOrDefault(false) }

        private fun themeOf(dark: Boolean) =
            if (dark) android.R.style.Theme_Material_NoActionBar else android.R.style.Theme_Material_Light_NoActionBar

        /**
         * AF-32: the page's zoom rule (its « viewport » line) rewritten when it forbids or limits the
         * zoom, then again each time the site changes it. The engine takes the new limits into account
         * at the next drawing only: a nearly invisible dot, taken out at once, makes one happen.
         */
        private val FORCE_ZOOM = """
            (function () {
              if (window.partageZoom) return;
              var before = new Map(), times = 0, waiting = false;
              function parts(rule) {
                // no matchAll: the web engine of an Android 9 never updated (2018) does not have it
                var all = [], each = /([\w-]+)\s*=\s*([^\s,;]+)/g, p;
                while ((p = each.exec(rule))) all.push(p);
                return all;
              }
              function forbids(rule) {
                return parts(rule).some(function (p) {
                  var name = p[1].toLowerCase(), value = p[2].toLowerCase();
                  return name === 'user-scalable' ? !(value === 'yes' || Math.abs(parseFloat(value)) >= 1) : name === 'maximum-scale' && !(parseFloat(value) >= 5);
                });
              }
              function free() {
                document.querySelectorAll('meta[name="viewport" i]').forEach(function (m) {
                  var rule = m.getAttribute('content') || '';
                  if (!forbids(rule) || ++times > 50) return;
                  before.set(m, rule);
                  var kept = parts(rule).filter(function (p) { return !/^(user-scalable|maximum-scale|minimum-scale)$/i.test(p[1]); }).map(function (p) { return p[0]; });
                  m.setAttribute('content', kept.concat('maximum-scale=10', 'user-scalable=yes').join(', '));
                  redraw();
                });
              }
              function redraw() {
                var dot = document.createElement('div');
                dot.style.cssText = 'position:fixed;left:0;top:0;width:1px;height:1px;background:rgba(128,128,128,0.02);pointer-events:none';
                document.documentElement.appendChild(dot);
                setTimeout(function () { dot.remove(); }, 500);
              }
              // a moment later, and not for ever: a site that puts its own rule back each time must not freeze
              var watch = new MutationObserver(function () {
                if (waiting) return;
                waiting = true;
                setTimeout(function () { waiting = false; if (window.partageZoom) free(); }, 100);
              });
              window.partageZoom = function () {
                watch.disconnect();
                before.forEach(function (rule, m) { m.setAttribute('content', rule); });
                delete window.partageZoom;
                redraw();
              };
              free();
              if (document.head) watch.observe(document.head, { subtree: true, childList: true, attributes: true, attributeFilter: ['content'] });
            })()
        """.trimIndent()

        private const val OWN_ZOOM = "window.partageZoom && window.partageZoom()"
    }
}

/** The app itself is dark right now (its theme, or the phone's when it follows it). */
@Composable
internal fun appIsDark(): Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f

/** AF-34: « Affichage », above a web page: the exceptions of the site shown. */
@Composable
internal fun WebPageMenu(url: String, isCheck: Boolean, settings: WebPageSettings, onChange: ((WebPageSettings) -> WebPageSettings) -> Unit) {
    val site = WebPages.siteOf(url) ?: return
    var open by remember { mutableStateOf(false) }
    androidx.compose.foundation.layout.Box {
        TextButton({ open = true }) { Text(appText(R.string.pages_web_affichage)) }
        DropdownMenu(open, { open = false }) {
            val darkAsked = settings.dark != "never" && WebPageLook.darkensPages()
            SiteChoice(appText(R.string.pages_web_sombre_ce_site), darkAsked && !WebPages.isIn(site, settings.lightSites), darkAsked) { on ->
                onChange { it.copy(lightSites = WebPages.with(it.lightSites, site, excepted = !on)) }
            }
            SiteChoice(appText(R.string.pages_web_zoom_ce_site), settings.forceZoom && !WebPages.isIn(site, settings.ownZoomSites), settings.forceZoom) { on ->
                onChange { it.copy(ownZoomSites = WebPages.with(it.ownZoomSites, site, excepted = !on)) }
            }
            if (isCheck && settings.forceZoom) DropdownMenuItem({ Text(appText(R.string.pages_web_controle), style = MaterialTheme.typography.bodySmall) }, {}, enabled = false)
        }
    }
}

@Composable
private fun SiteChoice(title: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    DropdownMenuItem(
        text = { Text(title) },
        onClick = { onChange(!checked) },
        modifier = Modifier.semantics {
            role = Role.Checkbox
            toggleableState = ToggleableState(checked)
        },
        trailingIcon = { Checkbox(checked, null, enabled = enabled) },
        enabled = enabled,
    )
}
