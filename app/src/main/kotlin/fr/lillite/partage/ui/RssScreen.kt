package fr.lillite.partage.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.PrimaryTabRow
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
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.core.Format
import fr.lillite.partage.i18n.appText
import fr.lillite.partage.search.RssAutomation
import fr.lillite.partage.search.RssFeed
import fr.lillite.partage.search.RssRule

/** RSS: feeds and their latest items, and the automatic download rules. */
@Composable
fun RssScreen(vm: MainViewModel) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var version by remember { mutableIntStateOf(0) } // bumps after each change, to re-read the store
    Column(Modifier.fillMaxSize()) {
        PrimaryTabRow(tab) {
            Tab(tab == 0, { tab = 0 }, text = { Text(appText(R.string.flux_rss_flux)) })
            Tab(tab == 1, { tab = 1 }, text = { Text(appText(R.string.flux_rss_regles)) })
        }
        if (tab == 0) Feeds(vm, version) { version++ } else Rules(vm, version) { version++ }
    }
}

@Composable
private fun Feeds(vm: MainViewModel, version: Int, changed: () -> Unit) {
    var adding by remember { mutableStateOf(false) }
    var open by remember { mutableStateOf<String?>(null) }
    val feeds = remember(version) { vm.rss.feeds }
    fun edit(f: RssFeed, change: (RssFeed) -> RssFeed) { vm.rss.setFeeds(vm.rss.feeds.map { if (it.url == f.url) change(it) else it }); changed() }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ adding = true }) { Text(appText(R.string.flux_rss_ajouter_flux)) }
                OutlinedButton({ vm.refreshRss(); changed() }) { Text(appText(R.string.flux_rss_actualiser)) }
            }
            Text(
                appText(R.string.flux_rss_son_premier_passage, RssAutomation.PRIVATE_MIN_MINUTES),
                Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
            )
        }
        items(feeds, key = { it.url }) { f ->
            val private = vm.rss.isPrivate(f)
            val auto = vm.rss.autoDownloads(f)
            Row(Modifier.fillMaxWidth().clickable { open = if (open == f.url) null else f.url }.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(f.name, style = MaterialTheme.typography.titleMedium)
                    val wait = vm.rss.waitMinutes(f)
                    Text(
                        listOfNotNull(
                            if (private) appText(R.string.flux_rss_prive) else null,
                            if (auto) appText(R.string.flux_rss_telechargement_auto) else appText(R.string.flux_rss_lecture_seule),
                            appText(R.string.flux_rss_toutes_min, vm.rss.intervalMinutes(f)),
                            if (wait > 0) appText(R.string.flux_rss_prochain_releve_min, wait) else null,
                            appText(R.string.flux_rss_elements, vm.rss.items[f.url]?.size ?: 0),
                            if (!vm.rss.hasAddress(f)) appText(R.string.flux_rss_adresse_recoller) else null,
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(f.enabled, { v -> edit(f) { it.copy(enabled = v) } }, Modifier.named(f.name))
                IconButton({ vm.rss.setFeeds(vm.rss.feeds.filter { it.url != f.url }); changed() }) { Icon(Icons.Default.Delete, appText(R.string.flux_rss_supprimer)) }
            }
            if (open == f.url) {
                Column(Modifier.padding(start = 28.dp, end = 16.dp)) {
                    Row(Modifier.switchRow(auto) { v -> edit(f) { it.copy(autoDownload = v) } }, verticalAlignment = Alignment.CenterVertically) {
                        Text(appText(R.string.flux_rss_regles_peuvent_telecharger), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Switch(auto, null, RowControl)
                    }
                    if (private) {
                        Text(
                            if (auto) appText(R.string.flux_rss_attention_ratio_chaque)
                            else appText(R.string.flux_rss_lecture_seule_vois),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Row(Modifier.switchRow(f.background) { v -> edit(f) { it.copy(background = v) } }, verticalAlignment = Alignment.CenterVertically) {
                            Text(appText(R.string.flux_rss_relever_aussi_quand), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            Switch(f.background, null, RowControl)
                        }
                    }
                    if (!vm.rss.hasAddress(f)) {
                        var again by remember { mutableStateOf("") }
                        Text(appText(R.string.flux_rss_adresse_scellee_flux), style = MaterialTheme.typography.bodySmall)
                        OutlinedTextField(again, { again = it.trim() }, label = { Text(appText(R.string.flux_rss_adresse_flux)) }, singleLine = true)
                        TextButton({ vm.setRssAddress(f, again, changed) }, enabled = again.startsWith("https://")) { Text(appText(R.string.flux_rss_enregistrer)) }
                    }
                    RssFeedExtras.Section(vm, f) { ch -> edit(f, ch) }
                }
                vm.rss.items[f.url].orEmpty().take(100).forEach { i ->
                    Column(Modifier.fillMaxWidth().clickable { RssFeedExtras.open(vm, f, i) }.padding(start = 28.dp, end = 16.dp, top = 4.dp, bottom = 4.dp)) {
                        Text(i.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                        Text(listOfNotNull(i.size.takeIf { it > 0 }?.let { Format.size(it) }, i.seeders.takeIf { it > 0 }?.let { appText(R.string.flux_rss_sources, it) }, i.published).joinToString(" · "), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            HorizontalDivider()
        }
    }
    if (adding) AddFeedDialog(vm, { adding = false }) { changed(); vm.refreshRss() }
}

/** A feed pasted (public, or a private tracker's personal feed), or the latest uploads of a site where the user has an account. */
@Composable
private fun AddFeedDialog(vm: MainViewModel, close: () -> Unit, added: () -> Unit) {
    var mode by rememberSaveable { mutableIntStateOf(0) }
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var minutes by remember { mutableStateOf("30") }
    var privateFeed by remember { mutableStateOf(false) }
    var touched by remember { mutableStateOf(false) }
    // PF-C15: never a file read from the screen; our own sites come in once read off the main thread
    val warmed by vm.siteCatalog.warmed.collectAsState()
    val sites = remember(warmed) { vm.accountSitesForRss(readMissing = false) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(appText(R.string.flux_rss_flux_rss)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                PrimaryTabRow(mode) {
                    Tab(mode == 0, { mode = 0 }, text = { Text(appText(R.string.flux_rss_coller_adresse)) })
                    Tab(mode == 1, { mode = 1 }, text = { Text(appText(R.string.flux_rss_site_connecte)) })
                }
                if (mode == 0) {
                    OutlinedTextField(url, { url = it.trim(); if (!touched) privateFeed = RssAutomation.looksPrivate(url) }, label = { Text(appText(R.string.flux_rss_adresse_https)) }, singleLine = true)
                    OutlinedTextField(name, { name = it }, label = { Text(appText(R.string.flux_rss_nom)) }, singleLine = true)
                    OutlinedTextField(minutes, { minutes = it.filter(Char::isDigit) }, label = { Text(appText(R.string.flux_rss_actualiser_toutes_minutes)) }, singleLine = true)
                    Row(Modifier.checkRow(privateFeed || RssAutomation.looksPrivate(url), enabled = !RssAutomation.looksPrivate(url)) { privateFeed = it
                        touched = true }, verticalAlignment = Alignment.CenterVertically) {
                        // An address with a key in it is always treated as private.
                        Checkbox(privateFeed || RssAutomation.looksPrivate(url), null, RowControl, enabled = !RssAutomation.looksPrivate(url))
                        Text(appText(R.string.flux_rss_flux_personnel_tracker))
                    }
                    Text(
                        appText(R.string.flux_rss_beaucoup_trackers_prives, RssAutomation.PRIVATE_MIN_MINUTES),
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else {
                    Text(
                        appText(R.string.flux_rss_nouveautes_site_compte, RssAutomation.PRIVATE_MIN_MINUTES),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (sites.isEmpty()) Text(appText(R.string.flux_rss_aucun_site_compte), style = MaterialTheme.typography.bodyMedium)
                    sites.forEach { (site, connected) ->
                        Row(
                            Modifier.fillMaxWidth().clickable(enabled = connected) {
                                vm.addRssFeed(RssAutomation.SITE + site.id, appText(R.string.flux_rss_nouveautes) + site.name, RssAutomation.PRIVATE_MIN_MINUTES, true, added)
                                close()
                            }.padding(vertical = 8.dp),
                        ) {
                            Column {
                                Text(site.name, style = MaterialTheme.typography.bodyMedium)
                                Text(if (connected) appText(R.string.flux_rss_compte_connecte_ajouter) else appText(R.string.flux_rss_encore_connecte_trackers), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (mode == 0) TextButton({
                vm.addRssFeed(url, name, (minutes.toIntOrNull() ?: 30), privateFeed, added)
                close()
            }, enabled = url.startsWith("https://") || url.startsWith("http://")) { Text(appText(R.string.flux_rss_ajouter)) }
        },
        dismissButton = { TextButton(close) { Text(appText(R.string.flux_rss_annuler)) } },
    )
}

@Composable
private fun Rules(vm: MainViewModel, version: Int, changed: () -> Unit) {
    var editing by remember { mutableStateOf<RssRule?>(null) }
    var isNew by remember { mutableStateOf(false) }
    val rules = remember(version) { vm.rss.rules }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            OutlinedButton({ editing = RssRule(""); isNew = true }, Modifier.padding(8.dp)) { Text(appText(R.string.flux_rss_nouvelle_regle)) }
        }
        items(rules, key = { it.name }) { r ->
            Row(Modifier.fillMaxWidth().clickable { editing = r; isNew = false }.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(r.name, style = MaterialTheme.typography.titleMedium)
                    Text(
                        listOf(
                            appText(R.string.flux_rss_contient, r.mustContain),
                            r.mustNotContain.takeIf { it.isNotBlank() }?.let { appText(R.string.flux_rss_sauf, it) },
                            r.episodeFilter.takeIf { it.isNotBlank() }?.let { appText(R.string.flux_rss_episodes, it) },
                        ).filterNotNull().joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(r.enabled, { v -> vm.rss.setRules(vm.rss.rules.map { if (it.name == r.name) it.copy(enabled = v) else it })
                    changed() }, Modifier.named(r.name))
            }
            HorizontalDivider()
        }
    }
    editing?.let { start ->
        var r by remember(start) { mutableStateOf(start) }
        var test by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(if (isNew) appText(R.string.flux_rss_nouvelle_regle) else appText(R.string.flux_rss_regle)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    OutlinedTextField(r.name, { r = r.copy(name = it) }, label = { Text(appText(R.string.flux_rss_nom)) }, singleLine = true, enabled = isNew)
                    OutlinedTextField(r.mustContain, { r = r.copy(mustContain = it) }, label = { Text(appText(R.string.flux_rss_doit_contenir_mots)) })
                    OutlinedTextField(r.mustNotContain, { r = r.copy(mustNotContain = it) }, label = { Text(appText(R.string.flux_rss_ne_doit_pas_contenir)) })
                    Row(Modifier.checkRow(r.regex) { r = r.copy(regex = it) }, verticalAlignment = Alignment.CenterVertically) { Checkbox(r.regex, null, RowControl)
                        Text(appText(R.string.flux_rss_expressions_regulieres)) }
                    OutlinedTextField(r.episodeFilter, { r = r.copy(episodeFilter = it) }, label = { Text(appText(R.string.flux_rss_episodes2)) })
                    Row(Modifier.checkRow(r.smartEpisodes) { r = r.copy(smartEpisodes = it) }, verticalAlignment = Alignment.CenterVertically) { Checkbox(r.smartEpisodes, null, RowControl)
                        Text(appText(R.string.flux_rss_chaque_episode_seule)) }
                    OutlinedTextField(r.category, { r = r.copy(category = it) }, label = { Text(appText(R.string.flux_rss_categorie)) }, singleLine = true)
                    FolderField(vm, appText(R.string.flux_rss_dossier), r.savePath, { r = r.copy(savePath = it) }, emptyLabel = appText(R.string.flux_rss_dossier_defaut), defaultPath = vm.defaultSavePath())
                    Row(Modifier.checkRow(r.startPaused) { r = r.copy(startPaused = it) }, verticalAlignment = Alignment.CenterVertically) { Checkbox(r.startPaused, null, RowControl)
                        Text(appText(R.string.flux_rss_ajouter_pause)) }
                    Text(appText(R.string.flux_rss_flux_surveilles_aucun), style = MaterialTheme.typography.labelLarge)
                    vm.rss.feeds.forEach { f ->
                        Row(Modifier.checkRow(f.url in r.feeds) { on -> r = r.copy(feeds = if (on) r.feeds + f.url else r.feeds - f.url) }, verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(f.url in r.feeds, null, RowControl)
                            Text(f.name + if (!vm.rss.autoDownloads(f)) appText(R.string.flux_rss_lecture_seule_rien) else "")
                        }
                    }
                    OutlinedTextField(test, { test = it }, label = { Text(appText(R.string.flux_rss_tester_titre)) }, singleLine = true)
                    if (test.isNotBlank()) Text(if (RssAutomation.matches(r, test)) appText(R.string.flux_rss_titre_serait_telecharge) else appText(R.string.flux_rss_titre_serait_ignore))
                }
            },
            confirmButton = {
                TextButton({
                    vm.rss.setRules(vm.rss.rules.filter { it.name != r.name } + r)
                    editing = null; changed()
                }, enabled = r.name.isNotBlank() && (isNew.not() || vm.rss.rules.none { it.name == r.name })) { Text(appText(R.string.flux_rss_enregistrer)) }
            },
            dismissButton = {
                Row {
                    if (!isNew) TextButton({ vm.rss.setRules(vm.rss.rules.filter { it.name != r.name }); editing = null; changed() }) { Text(appText(R.string.flux_rss_supprimer)) }
                    TextButton({ editing = null }) { Text(appText(R.string.flux_rss_annuler)) }
                }
            },
        )
    }
}
