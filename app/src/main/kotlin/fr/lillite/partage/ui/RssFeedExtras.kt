package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.i18n.appText
import fr.lillite.partage.search.FeedAuth
import fr.lillite.partage.search.LinkRewrite
import fr.lillite.partage.search.RssFeed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** LD-33 (cookies and headers of a feed) and LD-34 (page address to .torrent address) in the feed's details. */
object RssFeedExtras {
    /**
     * Opens an item in the add window. LD-33: a .torrent of a feed with cookies is fetched with
     * them (same host only); otherwise as before.
     */
    fun open(vm: MainViewModel, f: RssFeed, i: fr.lillite.partage.search.RssItem) {
        val torrent = i.torrentUrl
        // the rules' own choice: a private feed's .torrent first, and never a magnet made from its hash
        val link = fr.lillite.partage.search.RssMatch(f, i, fr.lillite.partage.search.RssRule(""), vm.rss.closed(f, i)).link
        if (link != torrent || torrent == null || f.headers.isEmpty()) {
            if (link == null) vm.say(appText(R.string.flux_ecran_sans_lien))
            else vm.openAddLink(link, i.title, fr.lillite.partage.bittorrent.TorrentOrigin.RSS)
            return
        }
        vm.background {
            val bytes = vm.bt.fetchTorrent(torrent, vm.rss.headersOf(f))
            // the add window opens on the main thread
            android.os.Handler(android.os.Looper.getMainLooper()).post { vm.openAddFile(bytes, fr.lillite.partage.bittorrent.TorrentOrigin.RSS, f.name) }
        }
    }

    @Composable
    fun Section(vm: MainViewModel, f: RssFeed, edit: ((RssFeed) -> RssFeed) -> Unit) {
        var headerDialog by remember { mutableStateOf(false) }
        var rewriteDialog by remember { mutableStateOf(false) }
        Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            Text(appText(R.string.ux_rssfeedextras_connexion_flux_cookies), style = MaterialTheme.typography.labelLarge)
            f.headers.keys.sorted().forEach { k ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // the stored value is a sealed reference: only its name is shown, never the value
                    Text(appText(R.string.em_libelle_valeur, k, FeedAuth.shown(k, appText(R.string.ux_rssfeedextras_scelle))), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton({ edit { it.copy(headers = it.headers - k) } }) { Text(appText(R.string.ux_rssfeedextras_retirer)) }
                }
            }
            TextButton({ headerDialog = true }) { Text(appText(R.string.ux_rssfeedextras_ajouter_cookie_tete)) }
            Text(appText(R.string.ux_rssfeedextras_adresse_page_vers), style = MaterialTheme.typography.labelLarge)
            f.rewrites.forEach { r ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${r.pattern} → ${r.replacement}", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    TextButton({ edit { it.copy(rewrites = it.rewrites - r) } }) { Text(appText(R.string.ux_rssfeedextras_retirer)) }
                }
            }
            TextButton({ rewriteDialog = true }) { Text(appText(R.string.ux_rssfeedextras_ajouter_regle_lien)) }
        }
        if (headerDialog) HeaderDialog(vm, { headerDialog = false }, edit)
        if (rewriteDialog) RewriteDialog(vm, f, { rewriteDialog = false }, edit)
    }

    @Composable
    private fun HeaderDialog(vm: MainViewModel, close: () -> Unit, edit: ((RssFeed) -> RssFeed) -> Unit) {
        val scope = rememberCoroutineScope()
        var name by remember { mutableStateOf("Cookie") }
        var value by remember { mutableStateOf("") }
        val clean = if (name.equals("Cookie", true)) FeedAuth.cookieHeader(value) else value.trim()
        AlertDialog(
            onDismissRequest = close,
            title = { Text(appText(R.string.ux_rssfeedextras_cookie_tete_flux)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    OutlinedTextField(name, { name = it.trim() }, label = { Text(appText(R.string.ux_rssfeedextras_nom_cookie_authorization)) }, singleLine = true)
                    OutlinedTextField(value, { value = it }, label = { Text(appText(R.string.ux_rssfeedextras_valeur)) })
                    Text(FeedAuth.COOKIE_GUIDE, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton({
                    val n = name
                    val v = clean
                    // sealed off the main thread, then saved on it (the screen state changes)
                    scope.launch {
                        val ref = withContext(Dispatchers.IO) { vm.rss.sealValue(v) }
                        edit { it.copy(headers = it.headers + (n to ref)) }
                    }
                    close()
                }, enabled = clean.isNotBlank() && FeedAuth.valid(name, clean)) { Text(appText(R.string.ux_emuleschedule_enregistrer)) }
            },
            dismissButton = { TextButton(close) { Text(appText(R.string.ux_emuleschedule_annuler)) } },
        )
    }

    @Composable
    private fun RewriteDialog(vm: MainViewModel, f: RssFeed, close: () -> Unit, edit: ((RssFeed) -> RssFeed) -> Unit) {
        var pattern by remember { mutableStateOf("") }
        var replacement by remember { mutableStateOf("") }
        val rule = LinkRewrite(pattern, replacement)
        val preview = if (rule.valid) LinkRewrite.preview(vm.rss.items[f.url].orEmpty(), listOf(rule)) else emptyList()
        AlertDialog(
            onDismissRequest = close,
            title = { Text(appText(R.string.ux_rssfeedextras_regle_lien)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(appText(R.string.ux_rssfeedextras_flux_donne_page), style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(pattern, { pattern = it }, label = { Text(appText(R.string.ux_rssfeedextras_motif_torrent)) }, singleLine = true, isError = pattern.isNotBlank() && !rule.valid)
                    OutlinedTextField(replacement, { replacement = it }, label = { Text(appText(R.string.ux_rssfeedextras_adresse_torrent_download)) }, singleLine = true)
                    if (preview.isNotEmpty()) Text(appText(R.string.ux_rssfeedextras_apercu_derniers_elements), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelLarge)
                    preview.forEach { (page, out) ->
                        Text(page, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("→ " + (out ?: appText(R.string.ux_rssfeedextras_correspond)), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            },
            confirmButton = {
                TextButton({ edit { it.copy(rewrites = it.rewrites + rule) }; close() }, enabled = rule.valid && replacement.isNotBlank()) { Text(appText(R.string.ux_rssfeedextras_ajouter)) }
            },
            dismissButton = { TextButton(close) { Text(appText(R.string.ux_emuleschedule_annuler)) } },
        )
    }
}
