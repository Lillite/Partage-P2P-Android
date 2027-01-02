@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package fr.lillite.partage.ui

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The app's own page for a site that wants a human first: Cloudflare's check, a captcha, or a
 * sign-in. The user does it here; "J'ai fini" keeps the site's cookies and this page's browser
 * identity, which the searches then reuse. Nothing is filled in or clicked for the user.
 * [toSearch]: the page is there to search on the site itself (DG-79): no access to keep, only a page to close.
 */
@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
fun SiteVerificationDialog(vm: MainViewModel, url: String, onDone: (url: String, cookies: String?, userAgent: String) -> Unit, onCancel: () -> Unit, toSearch: Boolean = false) {
    var progress by remember { mutableIntStateOf(0) }
    var current by remember { mutableStateOf(url) }
    val agent = remember { arrayOf(fr.lillite.partage.search.Http.BROWSER_UA) }
    val prefs by vm.settings.collectAsState()
    val pages = prefs.webPages
    val look = remember { WebPageLook() }
    val page = remember { SitePage(url) }
    DisposableEffect(page) { onDispose(page::close) }
    LaunchedEffect(page) { page.watch() }
    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val dark = appIsDark()
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(appText(if (toSearch) R.string.page_site_chercher else R.string.ui_sitesscreen_verification_site), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    TextButton(onCancel) { Text(appText(if (toSearch) R.string.page_site_fermer else R.string.ui_searchextras_annuler)) }
                    if (!toSearch) TextButton({
                        val page = current
                        CookieManager.getInstance().flush()
                        onDone(page, CookieManager.getInstance().getCookie(page), agent[0])
                    }) { Text(appText(R.string.ui_sitesscreen_fini)) }
                }
                FeedCheckStep(vm)
                // the site's address on a line of its own: always readable before typing a password
                Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        fr.lillite.partage.search.siteOf(current).orEmpty(), Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    WebPageMenu(current, look.isCheck, pages) { change -> vm.update { it.copy(webPages = change(it.webPages)) } }
                }
                Text(
                    appText(if (toSearch) R.string.page_site_chercher_aide else R.string.ui_sitesscreen_passe_verification_connecte),
                    Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.bodySmall,
                )
                // DG-75: its room is kept when it goes, so that the page under it never moves
                Box(Modifier.fillMaxWidth().height(8.dp), contentAlignment = Alignment.BottomCenter) {
                    if (page.searching) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else if (progress in 1..99) LinearProgressIndicator({ progress / 100f }, Modifier.fillMaxWidth())
                }
                // VP-5: this page goes to the Internet by itself: closed while everything is held, opened again after
                val held by produceState(fr.lillite.partage.core.net.NetGuard.why()) {
                    while (true) {
                        value = fr.lillite.partage.core.net.NetGuard.why()
                        page.followPhoneProxy()
                        kotlinx.coroutines.delay(500)
                    }
                }
                if (held == null && page.searching) Text(appText(R.string.page_site_recherche), Modifier.padding(16.dp))
                held?.let { Text(it, Modifier.padding(16.dp)) } ?: page.shownFailure?.let { SitePageFailure(it, page::retry) }
                if (held == null) AndroidView(
                    modifier = Modifier.fillMaxSize().clipToBounds(),
                    factory = { ctx ->
                        val view = look.create(ctx, pages, dark, url)
                        view.readableByServices()
                        // Settings set on the view itself, by explicit calls, so that code analysis follows them.
                        view.getSettings().setAllowContentAccess(false)
                        view.getSettings().setAllowFileAccess(false)
                        // Cloudflare's check and captchas are JavaScript: without it nothing can be passed.
                        // The page gets nothing else: no bridge to the app, no files, no content:// links,
                        // no plain HTTP inside HTTPS, and Safe Browsing stays on.
                        view.getSettings().setJavaScriptEnabled(true)
                        view.getSettings().setDomStorageEnabled(true)
                        view.getSettings().setMixedContentMode(android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW)
                        view.getSettings().setSafeBrowsingEnabled(true)
                        view.getSettings().setGeolocationEnabled(false)
                        agent[0] = view.getSettings().getUserAgentString()
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
                        view.webViewClient = object : WebViewClient() {
                            // Stays in this page. Other kinds of links (intent:…) are ignored, except a magnet the user
                            // touched (DG-77): it opens the app's own add screen, which asks before anything is downloaded.
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                val ignored = !(request.url.scheme == "https" || request.url.scheme == "http") || fr.lillite.partage.core.LocalHosts.isI2pHost(request.url.host)
                                if (request.hasGesture()) page.followed()
                                if (!ignored) page.going(request)
                                else if (request.hasGesture() && page.wanted()) vm.openPageMagnet(request.url.toString(), fr.lillite.partage.search.siteOf(view.url).orEmpty())
                                return ignored
                            }

                            // LD-41: this page goes straight to the Internet: nothing on I2P (scripts and images included),
                            // which would be asked of a DNS server and reached without the router.
                            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): android.webkit.WebResourceResponse? {
                                look.requested(request)
                                page.requested(request)
                                return if (!fr.lillite.partage.core.LocalHosts.isI2pHost(request.url.host) && fr.lillite.partage.core.net.NetGuard.why() == null) null
                                else android.webkit.WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)))
                            }
                            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, answer: android.webkit.WebResourceResponse) { look.failed(request) }

                            // DG-74: the engine's own error page shows the whole address: the app's message takes its place
                            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) = page.failed(request, error)
                            override fun onReceivedSslError(view: WebView, handler: android.webkit.SslErrorHandler, error: android.net.http.SslError) {
                                handler.cancel() // never accepted: a password may be typed here
                                page.refusedCertificate(error)
                            }
                            override fun onPageStarted(view: WebView, u: String?, icon: android.graphics.Bitmap?) {
                                look.started(u)
                                u?.let { current = it }
                            }
                            override fun onPageCommitVisible(view: WebView, u: String?) = page.drawn()
                            override fun onPageFinished(view: WebView, u: String?) {
                                look.finished(u)
                                page.drawn()
                                u?.let { current = it }
                            }
                        }
                        view.webChromeClient = object : android.webkit.WebChromeClient() {
                            override fun onProgressChanged(view: WebView, p: Int) { progress = p }
                        }
                        view.setOnTouchListener { _, e ->
                            if (e.actionMasked == android.view.MotionEvent.ACTION_UP) page.touched()
                            false // only seen on its way: the page gets every touch
                        }
                        // DG-79: a .torrent file goes to the app's add screen; any other download stays ignored
                        view.setDownloadListener { link, _, disposition, type, _ ->
                            if (fr.lillite.partage.search.SearchDownloads.isTorrent(link, disposition, type) && page.wanted()) {
                                vm.openPageTorrent(link, CookieManager.getInstance().getCookie(link), agent[0], fr.lillite.partage.search.siteOf(view.url).orEmpty())
                            }
                        }
                        page.open(view)
                        view
                    },
                    update = { v ->
                        look.apply(pages, dark)
                        v.visibility = if (!page.hidden) android.view.View.VISIBLE else android.view.View.INVISIBLE
                    },
                    onRelease = { v ->
                        look.released()
                        page.released()
                        // Already off since creation; repeated here because code analysis looks at each WebView on its own.
                        v.getSettings().setAllowContentAccess(false)
                        v.stopLoading()
                        v.destroy()
                    },
                )
            }
        }
    }
}

/** Search options › Sites: the sites read through definitions, switched on or off, and the accesses kept. */
@Composable
fun SitesDialog(vm: MainViewModel, accountsFirst: Boolean = false, close: () -> Unit) {
    val catalog = vm.siteCatalog
    val state by catalog.state.collectAsState()
    val accesses by vm.siteAccesses.collectAsState()
    var filter by rememberSaveable { mutableStateOf("") }
    var onlyOn by rememberSaveable { mutableStateOf(false) }
    // private trackers: the sites that need the user's account (sign-in on the site, or a key from their profile)
    var onlyAccounts by rememberSaveable { mutableStateOf(accountsFirst) }
    // RS-157: the sites of one language or one country
    var language by rememberSaveable { mutableStateOf<String?>(null) }
    val secrets by catalog.secrets.collectAsState()
    val enabled = remember(state) { catalog.enabledIds(state) }
    // PF-C15: never a file read from the screen; our own sites come in once read off the main thread
    val warmed by catalog.warmed.collectAsState()
    val sites = remember(state, warmed) { catalog.sites(readMissing = false) }
    fun hostOf(u: String?) = u?.substringAfter("://")?.substringBefore('/')?.removePrefix("www.")
    /** Signed in on the site (an access kept), or a key of it entered. */
    fun connected(s: fr.lillite.partage.search.cardigann.CardigannCatalog.Site): Boolean {
        val hosts = s.links.mapNotNull(::hostOf).toSet()
        return accesses.any { it.host.removePrefix("www.") in hosts } || secrets[s.id].orEmpty().values.any { it.isNotBlank() }
    }
    val noLanguage = appText(R.string.ui_sitesscreen_langue_aucune)
    val groups = remember(sites, noLanguage) { fr.lillite.partage.search.cardigann.SiteLanguages.groups(sites, noLanguage) }
    val inGroup = groups.firstOrNull { it.code == language }?.ids?.toSet()
    // RS-203/204: the texts as shown (French, language names), made off the main thread once per list (PF-C15)
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    val texts by produceState(emptyMap<String, SiteShown>(), sites, locale) {
        value = withContext(Dispatchers.IO) { siteTexts(sites, locale) }
    }
    val shown = sites.filter { s ->
        val t = texts[s.id]
        (inGroup == null || s.id in inGroup) && (!onlyOn || s.id in enabled) && (!onlyAccounts || s.needsAccount) &&
            (
                filter.isBlank() || s.name.contains(filter, true) || s.description.contains(filter, true) || s.language.contains(filter, true) ||
                    // what the page shows is found too: the French description, the language's name, the contents
                    (t != null && (t.description.contains(filter, true) || t.language.contains(filter, true) || t.contents.contains(filter, true)))
                )
    }
    // RS-200: a full page, not a small window: every name, note and button has the width it needs
    SitesPage(appText(R.string.ui_sitesscreen_sites_recherche), close, action = {
        TextButton({ vm.refreshSites() }) { Text(appText(R.string.ui_sitesscreen_mettre_jour)) }
        TextButton(close) { Text(appText(R.string.ui_searchextras_fermer)) }
    }) {
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp).testTag("sites-liste")) {
            item(key = "tete") {
                Column {
                    Text(
                        appText(R.string.ui_sitesscreen_sites_actifs_definitions, enabled.size, sites.size) +
                            (if (state.updatedAt == 0L) appText(R.string.ui_sitesscreen_jamais) else java.text.DateFormat.getDateInstance().format(java.util.Date(state.updatedAt))),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (onlyAccounts) Text(
                        appText(R.string.ui_sitesscreen_ajouter_compte_tracker),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
                    )
                    // RS-202: the filter on the whole width, its chips below and wrapping
                    OutlinedTextField(filter, { filter = it }, Modifier.fillMaxWidth().padding(top = 6.dp), singleLine = true, label = { Text(appText(R.string.ui_sitesscreen_filtrer)) })
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(onlyOn, { onlyOn = !onlyOn }, label = { Text(appText(R.string.ui_sitesscreen_actifs)) })
                        FilterChip(onlyAccounts, { onlyAccounts = !onlyAccounts }, label = { Text(appText(R.string.ui_sitesscreen_compte)) })
                    }
                    SiteLanguageRow(groups, language) { language = it }
                    if (inGroup != null) {
                        // RS-157: every site of the language at once; a site that needs an account is never turned on this way
                        // nor one kept off on purpose, one that looks like a copy, or one for adults: each stays one switch away
                        val public = fr.lillite.partage.search.cardigann.SiteProbes.safeToTurnOn(
                            shown.map { it.id }, sites, fr.lillite.partage.search.cardigann.CardigannCatalog.CHOSEN_OFF,
                            fr.lillite.partage.search.cardigann.CardigannCatalog.DEFAULT_ON, state.probes,
                        )
                        val leftOff = shown.count { !it.needsAccount && it.id !in public }
                        FlowRow {
                            TextButton({ vm.setSitesEnabled(public, true) }, enabled = public.isNotEmpty()) { Text(appText(R.string.ui_sitesscreen_langue_tout_allumer, public.size)) }
                            TextButton({ vm.setSitesEnabled(shown.map { it.id }, false) }) { Text(appText(R.string.ui_sitesscreen_langue_tout_eteindre)) }
                        }
                        if (leftOff > 0) Text(
                            appText(R.string.ui_sitesscreen_langue_laisses_eteints, leftOff),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    HorizontalDivider(Modifier.padding(top = 6.dp))
                }
            }
            itemsByKey(shown, key = { it.id }) { s ->
                SiteRow(
                    s, texts[s.id], s.id in enabled, connected(s), catalog.copySigns(s.id, state).isNotEmpty(),
                    settings = { vm.openSiteSettings(s.id) }, open = { vm.openVerification(it) }, turn = { vm.setSiteEnabled(s.id, it) },
                )
            }
            if (accesses.isNotEmpty()) {
                item(key = "acces") {
                    Text(appText(R.string.ui_sitesscreen_acces_enregistres_cookies), Modifier.padding(top = 10.dp), style = MaterialTheme.typography.labelLarge)
                }
                itemsByKey(accesses, key = { "a:" + it.host }) { p ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(p.host, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton({ vm.forgetSiteAccess(p.host) }) { Text(appText(R.string.ui_sitesscreen_oublier)) }
                    }
                }
            }
        }
    }
}

/**
 * RS-200 / RS-208: a full page over the app, with its back arrow, its title and one action. The
 * system back closes it, as before.
 */
@Composable
internal fun SitesPage(title: String, close: () -> Unit, action: @Composable () -> Unit = {}, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().testTag("page-sites")) {
            Column(Modifier.fillMaxSize()) {
                // the back arrow and the actions on a line that wraps, the title on its own line below:
                // a large text or a narrow screen never squeezes the title between buttons
                FlowRow(Modifier.fillMaxWidth().padding(4.dp), verticalArrangement = Arrangement.Center) {
                    IconButton(close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, appText(R.string.fichiers_ecran_retour)) }
                    action()
                }
                Text(title, Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("page-sites-titre"), style = MaterialTheme.typography.titleLarge)
                content()
            }
        }
    }
}

/** RS-203/204: a site's texts as the page shows them; null until they are ready, the definition's own meanwhile. */
internal data class SiteShown(val description: String, val language: String, val contents: String)

/** Made off the main thread: reads the table of French texts once, and runs their rules once per site. */
internal fun siteTexts(sites: List<fr.lillite.partage.search.cardigann.CardigannCatalog.Site>, locale: java.util.Locale): Map<String, SiteShown> {
    val texts = fr.lillite.partage.search.cardigann.SiteTexts
    texts.warm()
    return sites.associate { s ->
        val language = s.language.takeIf { it.isNotBlank() }?.let { java.util.Locale.forLanguageTag(it).getDisplayName(locale).ifBlank { it } }.orEmpty()
        s.id to SiteShown(texts.shown(s.description, of = texts::description), language, texts.contents(s.description).joinToString(", "))
    }
}

/**
 * RS-201: one site: its name on the whole width, never cut by its buttons, with its switch at the
 * right; below, its whole description, what the definition says of it, and its buttons on a line
 * that wraps. Nothing shown before is left out.
 */
@Composable
internal fun SiteRow(
    s: fr.lillite.partage.search.cardigann.CardigannCatalog.Site,
    texts: SiteShown?,
    on: Boolean,
    connected: Boolean,
    copy: Boolean,
    settings: () -> Unit,
    open: (String) -> Unit,
    turn: (Boolean) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("site-" + s.id)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                s.name + if (s.needsAccount) (if (connected) appText(R.string.ui_sitesscreen_compte_connecte) else appText(R.string.ui_sitesscreen_compte2)) else "",
                Modifier.weight(1f).padding(end = 8.dp).testTag("site-nom"), style = MaterialTheme.typography.titleSmall,
            )
            Switch(on, turn, Modifier.named(s.name).testTag("site-interrupteur"))
        }
        // RS-203: the whole description, in French when all of it is known, else as the site wrote it
        if (s.description.isNotBlank()) Text(texts?.description ?: s.description, style = MaterialTheme.typography.bodySmall)
        // RS-204: what the definition says, added below
        Text(siteSummary(s, texts), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        // RS-164: the weekly probe saw the signs of a fake copy (turned off by default, never taken out)
        if (copy) Text(
            appText(R.string.ui_sitesscreen_copie_douteuse),
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error,
        )
        val link = s.links.firstOrNull()
        if (on || s.needsAccount) FlowRow(Modifier.testTag("site-boutons")) {
            TextButton(settings) { Text(appText(R.string.ui_searchsitesdialog_reglages)) }
            if (link != null) TextButton({ open(link) }) {
                Text(if (s.needsAccount) appText(R.string.ui_searchsitesdialog_connecter) else appText(R.string.ui_messaging_ouvrir))
            }
        }
        HorizontalDivider(Modifier.padding(top = 4.dp))
    }
}

/** RS-204: « Site public · chinois (Chine) · films, séries, général », from the definition alone. */
@Composable
private fun siteSummary(s: fr.lillite.partage.search.cardigann.CardigannCatalog.Site, texts: SiteShown?): String {
    val kind = when (s.type) {
        "public" -> appText(R.string.ui_sitesscreen_resume_public)
        "semi-private" -> appText(R.string.ui_sitesscreen_resume_semi_prive)
        else -> appText(R.string.ui_sitesscreen_resume_prive)
    }
    return listOf(kind, texts?.language ?: s.language, texts?.contents.orEmpty()).filter { it.isNotBlank() }.joinToString(" · ")
}

/**
 * The settings of one site, built from its definition: keys the site gives in the user's profile
 * (API key, passkey…, sealed on the phone), and its options (sort, categories…). Sign-in fields are
 * never asked here: the user signs in on the site itself, so the app never holds the password.
 */
@Composable
fun SiteSettingsDialog(vm: MainViewModel, id: String, close: () -> Unit) {
    val catalog = vm.siteCatalog
    val state by catalog.state.collectAsState()
    val secrets by catalog.secrets.collectAsState()
    // PF-C15: the definition is read off the main thread (a file on disk, parsed once). The last
    // one read stays shown while a setting is changed, so the dialog never blinks.
    // read again once a download of the definition ends (fetched), not only when a setting changes
    val fetched by catalog.fetched.collectAsState()
    val unavailable by catalog.unavailable.collectAsState()
    val read by produceState<Pair<String, fr.lillite.partage.search.SiteInfo?>?>(null, id, state, fetched) {
        value = id to withContext(Dispatchers.IO) {
            // the French texts read here too, never on the main thread (PF-C15)
            fr.lillite.partage.search.cardigann.SiteTexts.warm()
            catalog.info(id)
        }
    }
    val loaded = read?.takeIf { it.first == id }
    val def = loaded?.second
    // RS-208: a full page too; RS-205: names, choices and notes in the app's language, keys and values unchanged
    SitesPage(def?.name ?: id, close, action = { TextButton(close) { Text(appText(R.string.ui_searchextras_fermer)) } }) {
        SiteSettingsBody(vm, id, loaded != null, def, id in unavailable, state.config[id].orEmpty(), secrets[id].orEmpty())
    }
}

@Composable
private fun SiteSettingsBody(
    vm: MainViewModel,
    id: String,
    read: Boolean,
    def: fr.lillite.partage.search.SiteInfo?,
    unavailable: Boolean,
    config: Map<String, String>,
    secrets: Map<String, String>,
) {
    val texts = fr.lillite.partage.search.cardigann.SiteTexts
    if (!read) {
        LinearProgressIndicator(Modifier.fillMaxWidth().testTag("reglages-site-lecture"))
        return
    }
    if (def == null) {
        val why = if (unavailable) R.string.ui_sitesscreen_definition_indisponible else R.string.ui_sitesscreen_definition_cours_telechargement
        Text(appText(why), Modifier.padding(16.dp))
        return
    }
    val required = def.requiredFields.toSet()
    val current = def.defaultConfig() + config
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).testTag("reglages-site").verticalScroll(rememberScrollState())) {
        Text(
            buildString {
                append(if (def.type == "public") appText(R.string.ui_sitesscreen_site_public) else appText(R.string.ui_sitesscreen_site_compte_recherches, texts.shown(def.type, of = texts::kind)))
                if (def.needsSession) append(appText(R.string.ui_sitesscreen_connecte_toi_site))
                if (required.isNotEmpty()) append(appText(R.string.ui_sitesscreen_cles_trouvent_ton))
            },
            style = MaterialTheme.typography.bodySmall,
        )
        if (def.needsSession) def.links.firstOrNull()?.let { link ->
            TextButton({ vm.openVerification(link) }) { Text(appText(R.string.ui_sitesscreen_connecter_site)) }
        }
        for (s in def.userSettings) {
            val name = s["name"]?.toString() ?: continue
            val type = s["type"]?.toString()?.lowercase().orEmpty()
            val rawLabel = s["label"]?.toString() ?: name
            val label = texts.shown(rawLabel, of = texts::label)
            s["help"]?.toString()?.takeIf { it.isNotBlank() }?.let { Text(htmlText(texts.shown(it, of = texts::text)), style = MaterialTheme.typography.bodySmall) }
            when (type) {
                "info" -> Text(htmlText(texts.shown(s["default"]?.toString().orEmpty(), of = texts::text)), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 4.dp))

                "checkbox" -> Row(Modifier.switchRow(current[name]?.toString().equals("true", true)) { v -> vm.setSiteSetting(id, name, if (v) "True" else "False", false) }, verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f).padding(end = 8.dp))
                    Switch(current[name]?.toString().equals("true", true), null, RowControl)
                }
                "select" -> {
                    // RS-205: the text shown is translated, the key kept and sent is the definition's own
                    val options = texts.choices((s["options"] as? Map<*, *>).orEmpty())
                    var open by remember { mutableStateOf(false) }
                    val chosen = current[name]?.toString()
                    // the name on its own line, the choice below it: neither squeezes the other
                    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Text(label)
                        TextButton({ open = true }) { Text(options.firstOrNull { it.first == chosen }?.second ?: chosen ?: "—") }
                        DropdownMenu(open, { open = false }) {
                            options.forEach { (k, v) ->
                                DropdownMenuItem({ Text(v) }, {
                                    vm.setSiteSetting(id, name, k, false)
                                    open = false
                                })
                            }
                        }
                    }
                }
                "text", "password" -> {
                    val secret = type == "password" || name in required
                    var value by remember(id, name) {
                        mutableStateOf(if (secret) secrets[name].orEmpty() else current[name]?.toString().orEmpty())
                    }
                    OutlinedTextField(
                        value, { value = it.trim(); vm.setSiteSetting(id, name, value, secret) },
                        label = { Text(label + if (name in required) appText(R.string.ui_sitesscreen_obligatoire) else "") },
                        singleLine = true, modifier = Modifier.fillMaxWidth(),
                        visualTransformation = if (secret) androidx.compose.ui.text.input.PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                    )
                    if (name in required) {
                        // How to get it: plain steps, and the site's own pages (never a made-up address).
                        val guide = remember(id, name) { fr.lillite.partage.search.KeyGuides.forField(def, name, rawLabel) }
                        val uri = androidx.compose.ui.platform.LocalUriHandler.current
                        Column(Modifier.padding(start = 4.dp, top = 2.dp, bottom = 6.dp)) {
                            Text(appText(R.string.ui_sitesscreen_comment_trouver, label), style = MaterialTheme.typography.labelMedium)
                            guide.steps.forEachIndexed { i, step -> Text("${i + 1}. $step", style = MaterialTheme.typography.bodySmall) }
                            androidx.compose.foundation.layout.FlowRow {
                                guide.links.forEach { (text, url) ->
                                    TextButton({ runCatching { uri.openUri(url) } }) { Text(text, maxLines = 1) }
                                }
                            }
                        }
                    }
                }
                else -> Unit // multi-select and the rest: the definition's defaults
            }
        }
    }
}

/** Notes of the definitions are short HTML ("<a href>", "<br>"): shown as plain text. */
private fun htmlText(html: String): String =
    androidx.core.text.HtmlCompat.fromHtml(html, androidx.core.text.HtmlCompat.FROM_HTML_MODE_COMPACT).toString().trim()

/** RS-157: one chip per language (and per country when a language has several), the largest first. */
@Composable
private fun SiteLanguageRow(groups: List<fr.lillite.partage.search.cardigann.SiteLanguages.Group>, chosen: String?, choose: (String?) -> Unit) {
    if (groups.isEmpty()) return
    LazyRow(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        item(key = "toutes") {
            FilterChip(chosen == null, { choose(null) }, label = { Text(appText(R.string.ui_sitesscreen_langue_toutes)) }, modifier = Modifier.padding(end = 6.dp))
        }
        items(groups, key = { "l:" + it.code }) { g ->
            FilterChip(chosen == g.code, { choose(if (chosen == g.code) null else g.code) }, label = { Text("${g.name} · ${g.ids.size}") }, modifier = Modifier.padding(end = 6.dp))
        }
    }
}
