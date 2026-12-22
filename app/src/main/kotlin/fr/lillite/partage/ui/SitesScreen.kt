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
                        Text("Vérification du site", style = MaterialTheme.typography.titleMedium)
                        Text(
                            runCatching { java.net.URI(current).host }.getOrNull() ?: current,
                            style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    TextButton(onCancel) { Text("Annuler") }
                    TextButton({
                        val page = current
                        CookieManager.getInstance().flush()
                        onDone(page, CookieManager.getInstance().getCookie(page), agent[0])
                    }) { Text("J'ai fini") }
                }
                Text(
                    "Passe la vérification ou connecte-toi, attends que le site s'affiche normalement, puis touche « J'ai fini ».",
                    Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.bodySmall,
                )
                if (progress in 1..99) LinearProgressIndicator({ progress / 100f }, Modifier.fillMaxWidth().padding(top = 4.dp))
                AndroidView(
                    modifier = Modifier.fillMaxSize().padding(top = 4.dp),
                    factory = { ctx ->
                        val view = WebView(ctx)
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
                                if (!fr.lillite.partage.core.LocalHosts.isI2pHost(request.url.host)) null
                                else android.webkit.WebResourceResponse("text/plain", "utf-8", 403, "Refusé", emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)))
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
fun SitesDialog(vm: MainViewModel, accountsFirst: Boolean = false, onExtensions: (() -> Unit)? = null, close: () -> Unit) {
    val catalog = vm.siteCatalog
    val state by catalog.state.collectAsState()
    val accesses by vm.siteAccesses.collectAsState()
    var filter by rememberSaveable { mutableStateOf("") }
    var onlyOn by rememberSaveable { mutableStateOf(false) }
    // private trackers: the sites that need the user's account (sign-in on the site, or a key from their profile)
    var onlyAccounts by rememberSaveable { mutableStateOf(accountsFirst) }
    val secrets by catalog.secrets.collectAsState()
    val enabled = catalog.enabledIds(state)
    val sites = remember(state) { catalog.sites() }
    fun hostOf(u: String?) = u?.substringAfter("://")?.substringBefore('/')?.removePrefix("www.")
    /** Signed in on the site (an access kept), or a key of it entered. */
    fun connected(s: fr.lillite.partage.search.cardigann.CardigannCatalog.Site): Boolean {
        val hosts = s.links.mapNotNull(::hostOf).toSet()
        return accesses.any { it.host.removePrefix("www.") in hosts } || secrets[s.id].orEmpty().values.any { it.isNotBlank() }
    }
    val shown = sites.filter { s ->
        (!onlyOn || s.id in enabled) && (!onlyAccounts || s.needsAccount) &&
            (filter.isBlank() || s.name.contains(filter, true) || s.description.contains(filter, true) || s.language.contains(filter, true))
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Sites de recherche") },
        text = {
            Column {
                Text(
                    "${enabled.size} sites actifs sur ${sites.size}. Les définitions viennent de Prowlarr et Jackett (mises à jour chaque semaine) ; " +
                        "les sites marqués « compte » attendent que tu te connectes. Mise à jour : " +
                        (if (state.updatedAt == 0L) "jamais" else java.text.DateFormat.getDateInstance().format(java.util.Date(state.updatedAt))),
                    style = MaterialTheme.typography.bodySmall,
                )
                // OA-23: Recherche › Sites › Extensions qBittorrent, the single place of the Python search extensions
                if (onExtensions != null) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.qbt_titre), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    TextButton(onExtensions, Modifier.testTag("sites-extensions-qbt")) { Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.oa_gerer)) }
                }
                if (onlyAccounts) Text(
                    "Ajouter un compte de tracker privé : 1. tape le nom du tracker dans « Filtrer ». " +
                        "2. « Se connecter » ouvre le site dans l'appli : connecte-toi comme d'habitude, l'accès est gardé chiffré sur le téléphone " +
                        "(l'appli ne voit jamais ton mot de passe). Pour un tracker à clé, « Réglages » explique où trouver la clé API ou la passkey et où la coller. " +
                        "3. Active l'interrupteur. Le tracker est alors cherché avec prudence (peu de pages, pauses), pour ne jamais te faire bannir.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(filter, { filter = it }, Modifier.weight(1f), singleLine = true, label = { Text("Filtrer") })
                    FilterChip(onlyOn, { onlyOn = !onlyOn }, label = { Text("Actifs") }, modifier = Modifier.padding(start = 6.dp))
                    FilterChip(onlyAccounts, { onlyAccounts = !onlyAccounts }, label = { Text("Avec compte") }, modifier = Modifier.padding(start = 6.dp))
                }
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(shown, key = { it.id }) { s ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(s.name + if (s.needsAccount) (if (connected(s)) " · compte connecté" else " · compte") else "", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    listOf(s.description, s.language).filter { it.isNotBlank() }.joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (s.id in enabled || s.needsAccount) TextButton({ vm.openSiteSettings(s.id) }) { Text("Réglages") }
                            val link = s.links.firstOrNull()
                            if (link != null && (s.needsAccount || s.id in enabled)) TextButton({ vm.openVerification(link) }) {
                                Text(if (s.needsAccount) "Se connecter" else "Ouvrir")
                            }
                            Switch(s.id in enabled, { vm.setSiteEnabled(s.id, it) })
                        }
                    }
                    if (accesses.isNotEmpty()) {
                        item(key = "acces") {
                            HorizontalDivider(Modifier.padding(vertical = 6.dp))
                            Text("Accès enregistrés (cookies chiffrés sur le téléphone)", style = MaterialTheme.typography.labelLarge)
                        }
                        items(accesses, key = { "a:" + it.host }) { p ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(p.host, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                TextButton({ vm.forgetSiteAccess(p.host) }) { Text("Oublier") }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(close) { Text("Fermer") } },
        dismissButton = { TextButton({ vm.refreshSites() }) { Text("Mettre à jour") } },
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
    val def = remember(id, state) { catalog.info(id) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(def?.name ?: id) },
        text = {
            if (def == null) { Text("Définition en cours de téléchargement… rouvre dans un instant."); return@AlertDialog }
            val required = def.requiredFields.toSet()
            val current = def.defaultConfig() + state.config[id].orEmpty()
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                Text(
                    buildString {
                        append(if (def.type == "public") "Site public." else "Site à compte (${def.type}) : recherches prudentes (5 pages, une requête toutes les 2 s au moins, 30 par 10 min) pour ne jamais te faire bannir.")
                        if (def.needsSession) append(" Connecte-toi sur le site avec « Se connecter » ; l'appli ne voit jamais ton mot de passe.")
                        if (required.isNotEmpty()) append(" Les clés se trouvent dans ton profil sur le site.")
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
                if (def.needsSession) def.links.firstOrNull()?.let { link ->
                    TextButton({ vm.openVerification(link) }) { Text("Se connecter sur le site") }
                }
                for (s in def.userSettings) {
                    val name = s["name"]?.toString() ?: continue
                    val type = s["type"]?.toString()?.lowercase().orEmpty()
                    val label = s["label"]?.toString() ?: name
                    s["help"]?.toString()?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    when (type) {
                        "info" -> Text(htmlText(s["default"]?.toString().orEmpty()), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 4.dp))
                        "checkbox" -> Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(label, Modifier.weight(1f))
                            Switch(current[name]?.toString().equals("true", true), { v -> vm.setSiteSetting(id, name, if (v) "True" else "False", false) })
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
                                label = { Text(label + if (name in required) " (obligatoire)" else "") },
                                singleLine = true, modifier = Modifier.fillMaxWidth(),
                                visualTransformation = if (secret) androidx.compose.ui.text.input.PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                            )
                            if (name in required) {
                                // How to get it: plain steps, and the site's own pages (never a made-up address).
                                val guide = remember(id, name) { fr.lillite.partage.search.KeyGuides.forField(def, name, label) }
                                val uri = androidx.compose.ui.platform.LocalUriHandler.current
                                Column(Modifier.padding(start = 4.dp, top = 2.dp, bottom = 6.dp)) {
                                    Text("Comment trouver « $label » :", style = MaterialTheme.typography.labelMedium)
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
        confirmButton = { TextButton(close) { Text("Fermer") } },
    )
}

/** Notes of the definitions are short HTML ("<a href>", "<br>"): shown as plain text. */
private fun htmlText(html: String): String =
    androidx.core.text.HtmlCompat.fromHtml(html, androidx.core.text.HtmlCompat.FROM_HTML_MODE_COMPACT).toString().trim()
