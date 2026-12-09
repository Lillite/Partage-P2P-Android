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
import androidx.compose.material3.AlertDialog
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
    var web by remember { mutableStateOf<WebView?>(null) }
    var progress by remember { mutableIntStateOf(0) }
    var current by remember { mutableStateOf(url) }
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
                        val w = web
                        val page = w?.url ?: current
                        CookieManager.getInstance().flush()
                        onDone(page, CookieManager.getInstance().getCookie(page), w?.settings?.userAgentString ?: fr.lillite.partage.search.Http.BROWSER_UA)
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
                        WebView(ctx).apply {
                            // Cloudflare's check and captchas are JavaScript: without it nothing can be passed.
                            // The page gets nothing else: no bridge to the app, no files, no content:// links,
                            // no plain HTTP inside HTTPS, and Safe Browsing stays on.
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.allowContentAccess = false
                            settings.allowFileAccess = false
                            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            settings.safeBrowsingEnabled = true
                            settings.setGeolocationEnabled(false)
                            CookieManager.getInstance().setAcceptCookie(true)
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                            webViewClient = object : WebViewClient() {
                                // Stays in this page, except for other kinds of links (magnet:, intent:…), which are ignored.
                                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                                    !(request.url.scheme == "https" || request.url.scheme == "http")
                                override fun onPageFinished(view: WebView, u: String?) { u?.let { current = it } }
                            }
                            webChromeClient = object : android.webkit.WebChromeClient() {
                                override fun onProgressChanged(view: WebView, p: Int) { progress = p }
                            }
                            loadUrl(url)
                            web = this
                        }
                    },
                    onRelease = { it.stopLoading(); it.destroy() },
                )
            }
        }
    }
}

/** Search options › Sites: the sites read through definitions, switched on or off, and the accesses kept. */
@Composable
fun SitesDialog(vm: MainViewModel, close: () -> Unit) {
    val catalog = vm.siteCatalog
    val state by catalog.state.collectAsState()
    val accesses by vm.siteAccesses.collectAsState()
    var filter by rememberSaveable { mutableStateOf("") }
    var onlyOn by rememberSaveable { mutableStateOf(false) }
    val enabled = catalog.enabledIds(state)
    val sites = remember(state) { catalog.sites() }
    val shown = sites.filter { s ->
        (!onlyOn || s.id in enabled) &&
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(filter, { filter = it }, Modifier.weight(1f), singleLine = true, label = { Text("Filtrer") })
                    FilterChip(onlyOn, { onlyOn = !onlyOn }, label = { Text("Actifs") }, modifier = Modifier.padding(start = 6.dp))
                }
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(shown, key = { it.id }) { s ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(s.name + if (s.needsAccount) " · compte" else "", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    listOf(s.description, s.language).filter { it.isNotBlank() }.joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                )
                            }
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
