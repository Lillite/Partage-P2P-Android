package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import fr.lillite.partage.Indexer
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.core.EngineStatus
import kotlinx.coroutines.launch

/**
 * What was the page « Réseaux et sources » (cahier OA, OA-23, lot 3b), spread over its single
 * places, nothing lost: the network switches, Wi-Fi uniquement, connexion instable and the IPv6
 * firewall are lines of Tous les réseaux; the BitTorrent encryption and anonymous mode are in
 * BitTorrent › Réglages › Sécurité; the choice of an eD2k server is eMule › Serveurs. This file
 * keeps the two blocks that moved whole: the state of the engines ([EnginesStatus], on Tous les
 * réseaux until the Centre de santé) and the search sources ([SearchSourcesSection], in
 * Recherche › Réglages de la recherche › Sources).
 */
@Composable
fun EnginesStatus(vm: MainViewModel) {
    val bt by vm.torrentStatus.collectAsState()
    val ed2k by vm.ed2kStatus.collectAsState()
    val link by vm.link.collectAsState()
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        Text("Connexion actuelle : " + when (link) {
            fr.lillite.partage.Link.WIFI -> "Wi-Fi ou réseau illimité"
            fr.lillite.partage.Link.MOBILE -> "données mobiles"
            fr.lillite.partage.Link.NONE -> "aucune"
        }, style = MaterialTheme.typography.bodyMedium)

        val localOk by vm.localNetwork.collectAsState()
        if (!localOk) {
            val ctx = androidx.compose.ui.platform.LocalContext.current
            Card(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Text("Accès au réseau local refusé", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
                    Text(
                        "Sans lui, Android 17 bloque l'ouverture automatique du port sur ta box (UPnP, NAT-PMP), les pairs sur le même Wi-Fi, " +
                            "la découverte locale et l'interface web. Internet fonctionne quand même, mais avec moins de pairs.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row {
                        TextButton({ (ctx as? fr.lillite.partage.MainActivity)?.askLocalNetwork() }) { Text("Autoriser") }
                        TextButton({
                            runCatching {
                                ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + ctx.packageName)))
                            }
                        }) { Text("Réglages de l'appli") }
                    }
                }
            }
        }
        StatusCard("BitTorrent", bt)
        StatusCard("eMule (eD2k + Kad)", ed2k)
        Text(
            "Sur BitTorrent et eD2k, votre adresse IP est visible des pairs. Utilisez un VPN si vous voulez la masquer.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/** OA-23: the search sources alone, as a page (its route; Recherche shows them in its settings). */
@Composable
fun SearchSourcesPage(vm: MainViewModel) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) { SearchSourcesSection(vm) }
}

/**
 * The sources of the search (OA-23): Internet Archive, PeerTube, every public source one by one,
 * the indexers added by hand and the window to add one. Shown in Recherche › Réglages de la recherche.
 */
@Composable
fun SearchSourcesSection(vm: MainViewModel) {
    val settings by vm.settings.collectAsState()
    var addIndexer by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().testTag("sources-recherche")) {
        Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.oa_sources_recherche), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(vertical = 8.dp))
        EverywhereSwitch(vm, settings)
        Toggle("Internet Archive", settings.internetArchive) { v -> vm.update { it.copy(internetArchive = v) } }
        Toggle("PeerTube (Sepia Search)", settings.peertube) { v -> vm.update { it.copy(peertube = v) } }
        Text(
            "Les vidéos PeerTube se téléchargent par leur torrent, avec le serveur de la vidéo comme source permanente. " +
                "Pour chercher aussi sur un serveur PeerTube précis, ajoutez-le comme source ci-dessous.",
            style = MaterialTheme.typography.bodySmall,
        )
        val publics = vm.engines.publicSources().map { it.name }
        Toggle("Toutes les sources publiques (${publics.count { it !in settings.disabledSources }}/${publics.size})", publics.none { it in settings.disabledSources }) { v ->
            vm.update { it.copy(disabledSources = if (v) it.disabledSources - publics.toSet() else it.disabledSources + publics) }
        }
        Text(
            "Les moteurs DHT (BTDigg, BT4G, Bitsearch, TorrentKitty, FileMood, DaMagNet…) trouvent aussi ce qu'aucun site ne publie. " +
                "Les sites sans interface officielle sont lus comme des pages : si l'un change, il peut échouer sans gêner les autres.",
            style = MaterialTheme.typography.bodySmall,
        )
        vm.engines.publicSources().forEach { src ->
            Toggle(src.name, src.name !in settings.disabledSources) { v ->
                vm.update { it.copy(disabledSources = if (v) it.disabledSources - src.name else it.disabledSources + src.name) }
            }
        }
        settings.indexers.forEachIndexed { i, idx ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(idx.name + when (idx.kind) { "rss" -> " (RSS)"; "page" -> " (page web)"; "bitmagnet" -> " (bitmagnet)"; "peertube" -> " (PeerTube)"; else -> "" }, Modifier.weight(1f))
                Switch(idx.enabled, { v -> vm.update { s -> s.copy(indexers = s.indexers.toMutableList().also { it[i] = idx.copy(enabled = v) }) } })
                IconButton({ vm.update { s -> s.copy(indexers = s.indexers.filterIndexed { j, _ -> j != i }) } }) { Icon(Icons.Default.Delete, "Supprimer") }
            }
        }
        OutlinedButton({ addIndexer = true }) { Text("Ajouter un indexeur Torznab (Jackett, Prowlarr…), un flux RSS, un serveur PeerTube ou un site") }
    }

    if (addIndexer) {
        var name by remember { mutableStateOf("") }
        var url by remember { mutableStateOf("") }
        var key by remember { mutableStateOf("") }
        var kind by remember { mutableStateOf("torznab") }
        val templated = kind == "rss" || kind == "page"
        // RS-18: a whole instance, one source per indexer (named after each indexer)
        val importing = kind == "prowlarr" || kind == "jackett"
        var importState by remember { mutableStateOf<String?>(null) }
        var busy by remember { mutableStateOf(false) }
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        val res = androidx.compose.ui.platform.LocalResources.current
        val valid = (importing || name.isNotBlank()) && fr.lillite.partage.core.LocalHosts.allowedUrl(url) && (!templated || url.contains("{q}")) && !busy
        AlertDialog(
            onDismissRequest = { addIndexer = false },
            title = { Text("Nouvelle source") },
            text = {
                Column {
                    listOf(
                        "torznab" to "API Torznab", "bitmagnet" to "Serveur bitmagnet (chez toi)",
                        "rss" to "Flux RSS de recherche", "page" to "Page de résultats avec liens magnet",
                        "peertube" to "Serveur PeerTube",
                        "prowlarr" to androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.sources_import_prowlarr),
                        "jackett" to androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.sources_import_jackett),
                    ).forEach { (k, label) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // not during an import: its result belongs to the kind it was started for
                            RadioButton(kind == k, {
                                kind = k
                                importState = null
                            }, enabled = !busy)
                            Text(label)
                        }
                    }
                    if (!importing) OutlinedTextField(name, { name = it }, label = { Text("Nom") }, singleLine = true)
                    OutlinedTextField(url, { url = it.trim() }, label = { Text(when {
                        templated -> "Adresse avec {q} à la place des mots" + (if (kind == "page") " ({p} : page)" else "")
                        kind == "bitmagnet" -> "Adresse du serveur bitmagnet (http://192.168.x.x:3333…)"
                        kind == "peertube" -> "Adresse du serveur PeerTube (https://…)"
                        importing -> androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.sources_import_adresse)
                        else -> "Adresse de l'API Torznab (https://… ou http:// en réseau local)"
                    }) }, singleLine = true)
                    if (kind == "bitmagnet") Text(
                        "bitmagnet indexe le DHT en continu sur un PC ou un NAS : l'appli l'interroge comme un moteur de plus.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (url.isNotEmpty() && !fr.lillite.partage.core.LocalHosts.allowedUrl(url)) Text(
                        androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.sites_adresse_refusee),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                    )
                    if (kind == "torznab" || importing) OutlinedTextField(key, { key = it.trim() }, label = { Text("Clé API") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                    if (importing) Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.sources_import_aide), style = MaterialTheme.typography.bodySmall)
                    importState?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("import-indexeurs-etat")) }
                    if (kind == "torznab") Text(
                        "Où trouver la clé : Jackett l'affiche en haut de son tableau de bord (« API Key ») ; " +
                            "Prowlarr dans Settings › General › Security › API Key. L'adresse Torznab d'un indexeur se copie avec son bouton « Copy Torznab Feed » (Jackett).",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
            confirmButton = {
                if (importing) {
                    TextButton({
                        busy = true
                        importState = res.getString(fr.lillite.partage.R.string.sources_import_en_cours)
                        scope.launch {
                            importState = vm.importIndexers(kind, url, key).fold(
                                { (added, found) ->
                                    if (found == 0) res.getString(fr.lillite.partage.R.string.sources_import_aucun)
                                    else res.getQuantityString(fr.lillite.partage.R.plurals.sources_import_fait, added, added, found)
                                },
                                { e -> res.getString(fr.lillite.partage.R.string.sources_import_echec, e.message ?: e.javaClass.simpleName) },
                            )
                            busy = false
                        }
                    }, enabled = valid) { Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.sources_import_bouton)) }
                } else {
                    TextButton({ vm.update { it.copy(indexers = it.indexers + Indexer(name.trim(), url, key, kind = kind)) }; addIndexer = false }, enabled = valid) { Text("Ajouter") }
                }
            },
            dismissButton = { TextButton({ addIndexer = false }) { Text("Annuler") } },
        )
    }
}

@Composable
private fun StatusCard(title: String, status: EngineStatus) {
    Card(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(status.headline)
            status.details.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun Toggle(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().findMark(label).padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        HelpButton(label)
        Switch(value, onChange)
    }
}

/** RS-41: « Chercher partout », every safe source on at once; each keeps its own switch. */
@Composable
private fun EverywhereSwitch(vm: MainViewModel, settings: fr.lillite.partage.UserSettings) {
    // BitTorrent's settings exist once the engines started (first launch): nothing to show before
    val bt = settings.bt ?: return
    val off = fr.lillite.partage.networks.SearchEverywhere.off(settings, bt)
    Toggle(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.partout_titre), off.isEmpty()) { v ->
        vm.update { s ->
            val b = s.bt ?: return@update s
            if (v) fr.lillite.partage.networks.SearchEverywhere.turnOn(s, b) else fr.lillite.partage.networks.SearchEverywhere.turnOff(s, b)
        }
    }
    Text(
        if (off.isEmpty()) androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.partout_aide)
        else androidx.compose.ui.res.pluralStringResource(fr.lillite.partage.R.plurals.partout_coupees, off.size, off.size),
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.testTag("chercher-partout"),
    )
    TextButton({ vm.openSettings("where") }) { Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.ou_ouvrir)) }
}
