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
import fr.lillite.partage.core.Format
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
            Tab(tab == 0, { tab = 0 }, text = { Text("Flux") })
            Tab(tab == 1, { tab = 1 }, text = { Text("Règles") })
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
                OutlinedButton({ adding = true }) { Text("Ajouter un flux") }
                OutlinedButton({ vm.refreshRss(); changed() }) { Text("Actualiser") }
            }
            Text(
                "À son premier passage, un flux est seulement mémorisé : seules les nouveautés sont téléchargées par les règles. " +
                    "Les flux des trackers privés sont en lecture seule par défaut : rien ne s'y télécharge sans toi, " +
                    "et ils ne sont relevés que toutes les ${RssAutomation.PRIVATE_MIN_MINUTES} min au plus, appli ouverte.",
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
                            if (private) "privé" else null,
                            if (auto) "téléchargement auto" else "lecture seule",
                            "toutes les ${vm.rss.intervalMinutes(f)} min",
                            if (wait > 0) "prochain relevé dans $wait min" else null,
                            "${vm.rss.items[f.url]?.size ?: 0} éléments",
                            if (!vm.rss.hasAddress(f)) "adresse à recoller" else null,
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(f.enabled, { v -> edit(f) { it.copy(enabled = v) } })
                IconButton({ vm.rss.setFeeds(vm.rss.feeds.filter { it.url != f.url }); changed() }) { Icon(Icons.Default.Delete, "Supprimer") }
            }
            if (open == f.url) {
                Column(Modifier.padding(start = 28.dp, end = 16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Les règles peuvent télécharger depuis ce flux", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Switch(auto, { v -> edit(f) { it.copy(autoDownload = v) } })
                    }
                    if (private) {
                        Text(
                            if (auto) "Attention au ratio : chaque nouveauté qui passe une règle se télécharge seule depuis ce tracker privé."
                            else "Lecture seule : tu vois les nouveautés et tu télécharges seulement ce que tu choisis.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Relever aussi quand l'appli est fermée", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            Switch(f.background, { v -> edit(f) { it.copy(background = v) } })
                        }
                    }
                    if (!vm.rss.hasAddress(f)) {
                        var again by remember { mutableStateOf("") }
                        Text("L'adresse scellée de ce flux est perdue (clé du téléphone réinitialisée) : recolle-la depuis ton profil sur le site.", style = MaterialTheme.typography.bodySmall)
                        OutlinedTextField(again, { again = it.trim() }, label = { Text("Adresse du flux") }, singleLine = true)
                        TextButton({ vm.setRssAddress(f, again, changed) }, enabled = again.startsWith("https://")) { Text("Enregistrer") }
                    }
                    RssFeedExtras.Section(vm, f) { ch -> edit(f, ch) }
                }
                vm.rss.items[f.url].orEmpty().take(100).forEach { i ->
                    Column(Modifier.fillMaxWidth().clickable { (i.magnet ?: i.torrentUrl)?.let { vm.openAddLink(it, i.title, fr.lillite.partage.bittorrent.TorrentOrigin.RSS) } }.padding(start = 28.dp, end = 16.dp, top = 4.dp, bottom = 4.dp)) {
                        Text(i.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                        Text(listOfNotNull(i.size.takeIf { it > 0 }?.let { Format.size(it) }, i.seeders.takeIf { it > 0 }?.let { "$it sources" }, i.published).joinToString(" · "), style = MaterialTheme.typography.labelSmall)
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
    val sites = remember { vm.accountSitesForRss() }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Flux RSS") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                PrimaryTabRow(mode) {
                    Tab(mode == 0, { mode = 0 }, text = { Text("Coller une adresse") })
                    Tab(mode == 1, { mode = 1 }, text = { Text("Site connecté") })
                }
                if (mode == 0) {
                    OutlinedTextField(url, { url = it.trim(); if (!touched) privateFeed = RssAutomation.looksPrivate(url) }, label = { Text("Adresse (https://…)") }, singleLine = true)
                    OutlinedTextField(name, { name = it }, label = { Text("Nom") }, singleLine = true)
                    OutlinedTextField(minutes, { minutes = it.filter(Char::isDigit) }, label = { Text("Actualiser toutes les … minutes") }, singleLine = true)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // An address with a key in it is always treated as private.
                        Checkbox(privateFeed || RssAutomation.looksPrivate(url), { privateFeed = it; touched = true }, enabled = !RssAutomation.looksPrivate(url))
                        Text("Flux personnel d'un tracker privé")
                    }
                    Text(
                        "Beaucoup de trackers privés donnent dans ton profil (souvent « RSS » ou « Flux ») une adresse personnelle qui contient ta passkey. " +
                            "Colle-la ici : elle est gardée scellée sur le téléphone, masquée dans le journal et le diagnostic, " +
                            "relevée au plus toutes les ${RssAutomation.PRIVATE_MIN_MINUTES} min (ou moins souvent si le flux le demande), en lecture seule par défaut.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else {
                    Text(
                        "Les nouveautés d'un site où tu as un compte, lues comme une recherche sans mots (comme le fait Prowlarr), " +
                            "avec les mêmes précautions que la recherche : au plus toutes les ${RssAutomation.PRIVATE_MIN_MINUTES} min, une requête à la fois, pause si le site demande de ralentir. Lecture seule par défaut.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (sites.isEmpty()) Text("Aucun site à compte activé : Réglages › Outils › Trackers privés.", style = MaterialTheme.typography.bodyMedium)
                    sites.forEach { (site, connected) ->
                        Row(
                            Modifier.fillMaxWidth().clickable(enabled = connected) {
                                vm.addRssFeed(RssAutomation.SITE + site.id, "Nouveautés · " + site.name, RssAutomation.PRIVATE_MIN_MINUTES, true, added)
                                close()
                            }.padding(vertical = 8.dp),
                        ) {
                            Column {
                                Text(site.name, style = MaterialTheme.typography.bodyMedium)
                                Text(if (connected) "compte connecté · ajouter" else "pas encore connecté (Trackers privés › Se connecter)", style = MaterialTheme.typography.labelSmall)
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
            }, enabled = url.startsWith("https://") || url.startsWith("http://")) { Text("Ajouter") }
        },
        dismissButton = { TextButton(close) { Text("Annuler") } },
    )
}

@Composable
private fun Rules(vm: MainViewModel, version: Int, changed: () -> Unit) {
    var editing by remember { mutableStateOf<RssRule?>(null) }
    var isNew by remember { mutableStateOf(false) }
    val rules = remember(version) { vm.rss.rules }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            OutlinedButton({ editing = RssRule(""); isNew = true }, Modifier.padding(8.dp)) { Text("Nouvelle règle") }
        }
        items(rules, key = { it.name }) { r ->
            Row(Modifier.fillMaxWidth().clickable { editing = r; isNew = false }.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(r.name, style = MaterialTheme.typography.titleMedium)
                    Text(listOf("contient « ${r.mustContain} »", r.mustNotContain.takeIf { it.isNotBlank() }?.let { "sauf « $it »" }, r.episodeFilter.takeIf { it.isNotBlank() }?.let { "épisodes $it" }).filterNotNull().joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                }
                Switch(r.enabled, { v -> vm.rss.setRules(vm.rss.rules.map { if (it.name == r.name) it.copy(enabled = v) else it }); changed() })
            }
            HorizontalDivider()
        }
    }
    editing?.let { start ->
        var r by remember(start) { mutableStateOf(start) }
        var test by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(if (isNew) "Nouvelle règle" else "Règle") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    OutlinedTextField(r.name, { r = r.copy(name = it) }, label = { Text("Nom") }, singleLine = true, enabled = isNew)
                    OutlinedTextField(r.mustContain, { r = r.copy(mustContain = it) }, label = { Text("Doit contenir (mots, * ? ; | = ou)") })
                    OutlinedTextField(r.mustNotContain, { r = r.copy(mustNotContain = it) }, label = { Text("Ne doit pas contenir") })
                    Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(r.regex, { r = r.copy(regex = it) }); Text("Expressions régulières") }
                    OutlinedTextField(r.episodeFilter, { r = r.copy(episodeFilter = it) }, label = { Text("Épisodes (ex. 1x05-;2x01-2x08)") })
                    Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(r.smartEpisodes, { r = r.copy(smartEpisodes = it) }); Text("Chaque épisode une seule fois") }
                    OutlinedTextField(r.category, { r = r.copy(category = it) }, label = { Text("Catégorie") }, singleLine = true)
                    FolderField(vm, "Dossier", r.savePath, { r = r.copy(savePath = it) }, emptyLabel = "Dossier par défaut", defaultPath = vm.defaultSavePath())
                    Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(r.startPaused, { r = r.copy(startPaused = it) }); Text("Ajouter en pause") }
                    Text("Flux surveillés (aucun coché = tous)", style = MaterialTheme.typography.labelLarge)
                    vm.rss.feeds.forEach { f ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(f.url in r.feeds, { on -> r = r.copy(feeds = if (on) r.feeds + f.url else r.feeds - f.url) })
                            Text(f.name + if (!vm.rss.autoDownloads(f)) " (lecture seule : rien n'y est téléchargé)" else "")
                        }
                    }
                    OutlinedTextField(test, { test = it }, label = { Text("Tester sur un titre") }, singleLine = true)
                    if (test.isNotBlank()) Text(if (RssAutomation.matches(r, test)) "✓ Ce titre serait téléchargé" else "✗ Ce titre serait ignoré")
                }
            },
            confirmButton = {
                TextButton({
                    vm.rss.setRules(vm.rss.rules.filter { it.name != r.name } + r)
                    editing = null; changed()
                }, enabled = r.name.isNotBlank() && (isNew.not() || vm.rss.rules.none { it.name == r.name })) { Text("Enregistrer") }
            },
            dismissButton = {
                Row {
                    if (!isNew) TextButton({ vm.rss.setRules(vm.rss.rules.filter { it.name != r.name }); editing = null; changed() }) { Text("Supprimer") }
                    TextButton({ editing = null }) { Text("Annuler") }
                }
            },
        )
    }
}
