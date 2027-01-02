@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package fr.lillite.partage.ui

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SiteVerificationDialog(url: String, onDone: (url: String, cookies: String?, userAgent: String) -> Unit, onCancel: () -> Unit) {
    var progress by remember { mutableIntStateOf(0) }
    var current by remember { mutableStateOf(url) }
    val agent = remember { arrayOf(fr.lillite.partage.search.Http.BROWSER_UA) }
    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(appText(R.string.ui_sitesscreen_verification_site), style = MaterialTheme.typography.titleMedium)
                        Text(
                            runCatching { java.net.URI(current).host }.getOrNull() ?: current,
                            style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    TextButton(onCancel) { Text(appText(R.string.ui_searchextras_annuler)) }
                    TextButton({
                        val page = current
                        CookieManager.getInstance().flush()
                        onDone(page, CookieManager.getInstance().getCookie(page), agent[0])
                    }) { Text(appText(R.string.ui_sitesscreen_fini)) }
                }
                Text(
                    appText(R.string.ui_sitesscreen_passe_verification_connecte),
                    Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.bodySmall,
                )
                if (progress in 1..99) LinearProgressIndicator({ progress / 100f }, Modifier.fillMaxWidth().padding(top = 4.dp))
                // VP-5: this page goes to the Internet by itself: closed while everything is held, opened again after
                val held by produceState(fr.lillite.partage.core.net.NetGuard.why()) {
                    while (true) { value = fr.lillite.partage.core.net.NetGuard.why(); kotlinx.coroutines.delay(500) }
                }
                held?.let { Text(it, Modifier.padding(16.dp)) } ?: AndroidView(
                    modifier = Modifier.fillMaxSize().padding(top = 4.dp),
                    factory = { ctx ->
                        val view = WebView(ctx)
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
                            // Stays in this page, except for other kinds of links (magnet:, intent:…), which are ignored.
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                                !(request.url.scheme == "https" || request.url.scheme == "http") || fr.lillite.partage.core.LocalHosts.isI2pHost(request.url.host)

                            // LD-41: this page goes straight to the Internet: nothing on I2P (scripts and images included),
                            // which would be asked of a DNS server and reached without the router.
                            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): android.webkit.WebResourceResponse? =
                                if (!fr.lillite.partage.core.LocalHosts.isI2pHost(request.url.host) && fr.lillite.partage.core.net.NetGuard.why() == null) null
                                else android.webkit.WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)))
                            override fun onPageStarted(view: WebView, u: String?, icon: android.graphics.Bitmap?) { u?.let { current = it } }
                            override fun onPageFinished(view: WebView, u: String?) { u?.let { current = it } }
                        }
                        view.webChromeClient = object : android.webkit.WebChromeClient() {
                            override fun onProgressChanged(view: WebView, p: Int) { progress = p }
                        }
                        view.loadUrl(url)
                        view
                    },
                    onRelease = { v ->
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
    val shown = sites.filter { s ->
        (inGroup == null || s.id in inGroup) && (!onlyOn || s.id in enabled) && (!onlyAccounts || s.needsAccount) &&
            (filter.isBlank() || s.name.contains(filter, true) || s.description.contains(filter, true) || s.language.contains(filter, true))
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(appText(R.string.ui_sitesscreen_sites_recherche)) },
        text = {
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(filter, { filter = it }, Modifier.weight(1f), singleLine = true, label = { Text(appText(R.string.ui_sitesscreen_filtrer)) })
                    FilterChip(onlyOn, { onlyOn = !onlyOn }, label = { Text(appText(R.string.ui_sitesscreen_actifs)) }, modifier = Modifier.padding(start = 6.dp))
                    FilterChip(onlyAccounts, { onlyAccounts = !onlyAccounts }, label = { Text(appText(R.string.ui_sitesscreen_compte)) }, modifier = Modifier.padding(start = 6.dp))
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
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton({ vm.setSitesEnabled(public, true) }, enabled = public.isNotEmpty()) { Text(appText(R.string.ui_sitesscreen_langue_tout_allumer, public.size)) }
                        TextButton({ vm.setSitesEnabled(shown.map { it.id }, false) }) { Text(appText(R.string.ui_sitesscreen_langue_tout_eteindre)) }
                    }
                    if (leftOff > 0) Text(
                        appText(R.string.ui_sitesscreen_langue_laisses_eteints, leftOff),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(shown, key = { it.id }) { s ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(s.name + if (s.needsAccount) (if (connected(s)) appText(R.string.ui_sitesscreen_compte_connecte) else appText(R.string.ui_sitesscreen_compte2)) else "", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    listOf(s.description, s.language).filter { it.isNotBlank() }.joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                )
                                // RS-164: the weekly probe saw the signs of a fake copy (turned off by default, never taken out)
                                if (catalog.copySigns(s.id, state).isNotEmpty()) Text(
                                    appText(R.string.ui_sitesscreen_copie_douteuse),
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error,
                                )
                            }
                            if (s.id in enabled || s.needsAccount) TextButton({ vm.openSiteSettings(s.id) }) { Text(appText(R.string.ui_searchsitesdialog_reglages)) }
                            val link = s.links.firstOrNull()
                            if (link != null && (s.needsAccount || s.id in enabled)) TextButton({ vm.openVerification(link) }) {
                                Text(if (s.needsAccount) appText(R.string.ui_searchsitesdialog_connecter) else appText(R.string.ui_messaging_ouvrir))
                            }
                            Switch(s.id in enabled, { vm.setSiteEnabled(s.id, it) }, Modifier.named(s.name))
                        }
                    }
                    if (accesses.isNotEmpty()) {
                        item(key = "acces") {
                            HorizontalDivider(Modifier.padding(vertical = 6.dp))
                            Text(appText(R.string.ui_sitesscreen_acces_enregistres_cookies), style = MaterialTheme.typography.labelLarge)
                        }
                        items(accesses, key = { "a:" + it.host }) { p ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(p.host, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                TextButton({ vm.forgetSiteAccess(p.host) }) { Text(appText(R.string.ui_sitesscreen_oublier)) }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(close) { Text(appText(R.string.ui_searchextras_fermer)) } },
        dismissButton = { TextButton({ vm.refreshSites() }) { Text(appText(R.string.ui_sitesscreen_mettre_jour)) } },
    )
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
        value = id to withContext(Dispatchers.IO) { catalog.info(id) }
    }
    val loaded = read?.takeIf { it.first == id }
    val def = loaded?.second
    AlertDialog(
        onDismissRequest = close,
        title = { Text(def?.name ?: id) },
        text = {
            if (loaded == null) {
                LinearProgressIndicator(Modifier.fillMaxWidth().testTag("reglages-site-lecture"))
                return@AlertDialog
            }
            if (def == null) {
                val why = if (id in unavailable) R.string.ui_sitesscreen_definition_indisponible else R.string.ui_sitesscreen_definition_cours_telechargement
                Text(appText(why))
                return@AlertDialog
            }
            val required = def.requiredFields.toSet()
            val current = def.defaultConfig() + state.config[id].orEmpty()
            Column(Modifier.heightIn(max = 480.dp).testTag("reglages-site").verticalScroll(rememberScrollState())) {
                Text(
                    buildString {
                        append(if (def.type == "public") appText(R.string.ui_sitesscreen_site_public) else appText(R.string.ui_sitesscreen_site_compte_recherches, def.type))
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
                    val label = s["label"]?.toString() ?: name
                    s["help"]?.toString()?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    when (type) {
                        "info" -> Text(htmlText(s["default"]?.toString().orEmpty()), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 4.dp))

                        "checkbox" -> Row(Modifier.switchRow(current[name]?.toString().equals("true", true)) { v -> vm.setSiteSetting(id, name, if (v) "True" else "False", false) }, verticalAlignment = Alignment.CenterVertically) {
                            Text(label, Modifier.weight(1f))
                            Switch(current[name]?.toString().equals("true", true), null, RowControl)
                        }
                        "select" -> {
                            val options = (s["options"] as? Map<*, *>)?.entries?.map { it.key.toString() to it.value.toString() }.orEmpty()
                            var open by remember { mutableStateOf(false) }
                            val chosen = current[name]?.toString()
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(label, Modifier.weight(1f))
                                TextButton({ open = true }) { Text(options.firstOrNull { it.first == chosen }?.second ?: chosen ?: "—") }
                                DropdownMenu(open, { open = false }) {
                                    options.forEach { (k, v) -> DropdownMenuItem({ Text(v) }, { vm.setSiteSetting(id, name, k, false); open = false }) }
                                }
                            }
                        }
                        "text", "password" -> {
                            val secret = type == "password" || name in required
                            var value by remember(id, name) {
                                mutableStateOf(if (secret) secrets[id]?.get(name).orEmpty() else current[name]?.toString().orEmpty())
                            }
                            OutlinedTextField(
                                value, { value = it.trim(); vm.setSiteSetting(id, name, value, secret) },
                                label = { Text(label + if (name in required) appText(R.string.ui_sitesscreen_obligatoire) else "") },
                                singleLine = true, modifier = Modifier.fillMaxWidth(),
                                visualTransformation = if (secret) androidx.compose.ui.text.input.PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                            )
                            if (name in required) {
                                // How to get it: plain steps, and the site's own pages (never a made-up address).
                                val guide = remember(id, name) { fr.lillite.partage.search.KeyGuides.forField(def, name, label) }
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
        },
        confirmButton = { TextButton(close) { Text(appText(R.string.ui_searchextras_fermer)) } },
    )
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
