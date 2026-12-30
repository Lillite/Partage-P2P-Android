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
import fr.lillite.partage.R
import fr.lillite.partage.core.EngineStatus
import fr.lillite.partage.i18n.appText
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
        Text(appText(R.string.up_networksscreen_connexion_actuelle) + when (link) {
            fr.lillite.partage.Link.WIFI -> appText(R.string.up_networksscreen_reseau_illimite)
            fr.lillite.partage.Link.MOBILE -> appText(R.string.up_networksscreen_donnees_mobiles)
            fr.lillite.partage.Link.NONE -> appText(R.string.up_networksscreen_aucune)
        }, style = MaterialTheme.typography.bodyMedium)

        val localOk by vm.localNetwork.collectAsState()
        if (!localOk) {
            val ctx = androidx.compose.ui.platform.LocalContext.current
            Card(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Text(appText(R.string.up_networksscreen_acces_reseau_local), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
                    Text(
                        appText(R.string.up_networksscreen_sans_lui_android),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row {
                        TextButton({ (ctx as? fr.lillite.partage.MainActivity)?.askLocalNetwork() }) { Text(appText(R.string.up_networksscreen_autoriser)) }
                        TextButton({
                            runCatching {
                                ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + ctx.packageName)))
                            }
                        }) { Text(appText(R.string.up_networksscreen_reglages_appli)) }
                    }
                }
            }
        }
        StatusCard("BitTorrent", bt)
        StatusCard("eMule (eD2k + Kad)", ed2k)
        Text(
            appText(R.string.up_networksscreen_bittorrent_votre_adresse),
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
        Toggle(appText(R.string.up_networksscreen_internet_archive), settings.internetArchive) { v -> vm.update { it.copy(internetArchive = v) } }
        Toggle(appText(R.string.up_networksscreen_peertube_sepia_search), settings.peertube) { v -> vm.update { it.copy(peertube = v) } }
        Text(
            appText(R.string.up_networksscreen_videos_peertube_telechargent),
            style = MaterialTheme.typography.bodySmall,
        )
        val publics = vm.engines.publicSources().map { it.name }
        Toggle(appText(R.string.up_networksscreen_toutes_sources_publiques, publics.count { it !in settings.disabledSources }, publics.size), publics.none { it in settings.disabledSources }) { v ->
            vm.update { it.copy(disabledSources = if (v) it.disabledSources - publics.toSet() else it.disabledSources + publics) }
        }
        Text(
            appText(R.string.up_networksscreen_moteurs_dht_btdigg),
            style = MaterialTheme.typography.bodySmall,
        )
        vm.engines.publicSources().forEach { src ->
            Toggle(src.name, src.name !in settings.disabledSources) { v ->
                vm.update { it.copy(disabledSources = if (v) it.disabledSources - src.name else it.disabledSources + src.name) }
            }
        }
        settings.indexers.forEachIndexed { i, idx ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(idx.name + when (idx.kind) { "rss" -> " (RSS)"; "page" -> appText(R.string.up_networksscreen_page_web); "bitmagnet" -> " (bitmagnet)"; "peertube" -> " (PeerTube)"; else -> "" }, Modifier.weight(1f))
                Switch(idx.enabled, { v -> vm.update { s -> s.copy(indexers = s.indexers.toMutableList().also { it[i] = idx.copy(enabled = v) }) } }, Modifier.named(idx.name))
                IconButton({ vm.update { s -> s.copy(indexers = s.indexers.filterIndexed { j, _ -> j != i }) } }) { Icon(Icons.Default.Delete, appText(R.string.up_networksscreen_supprimer)) }
            }
        }
        OutlinedButton({ addIndexer = true }) { Text(appText(R.string.up_networksscreen_ajouter_indexeur_torznab)) }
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
            title = { Text(appText(R.string.up_networksscreen_nouvelle_source)) },
            text = {
                Column {
                    listOf(
                        "torznab" to appText(R.string.up_networksscreen_api_torznab), "bitmagnet" to appText(R.string.up_networksscreen_serveur_bitmagnet_chez),
                        "rss" to appText(R.string.up_networksscreen_flux_rss_recherche), "page" to appText(R.string.up_networksscreen_page_resultats_liens),
                        "peertube" to appText(R.string.up_networksscreen_serveur_peertube),
                        "prowlarr" to androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.sources_import_prowlarr),
                        "jackett" to androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.sources_import_jackett),
                    ).forEach { (k, label) ->
                        Row(Modifier.radioRow(kind == k, enabled = !busy) {
                            kind = k
                            importState = null
                        }, verticalAlignment = Alignment.CenterVertically) {
                            // not during an import: its result belongs to the kind it was started for
                            RadioButton(kind == k, null, RowControl, enabled = !busy)
                            Text(label)
                        }
                    }
                    if (!importing) OutlinedTextField(name, { name = it }, label = { Text(appText(R.string.up_networksscreen_nom)) }, singleLine = true)
                    OutlinedTextField(url, { url = it.trim() }, label = { Text(when {
                        templated -> appText(R.string.up_networksscreen_adresse_q) + (if (kind == "page") appText(R.string.up_networksscreen_p_page) else "")
                        kind == "bitmagnet" -> appText(R.string.up_networksscreen_adresse_serveur_bitmagnet)
                        kind == "peertube" -> appText(R.string.up_networksscreen_adresse_serveur_peertube)
                        importing -> androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.sources_import_adresse)
                        else -> appText(R.string.up_networksscreen_adresse_api_torznab)
                    }) }, singleLine = true)
                    if (kind == "bitmagnet") Text(
                        appText(R.string.up_networksscreen_bitmagnet_indexe_dht),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (url.isNotEmpty() && !fr.lillite.partage.core.LocalHosts.allowedUrl(url)) Text(
                        androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.sites_adresse_refusee),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                    )
                    if (kind == "torznab" || importing) OutlinedTextField(key, { key = it.trim() }, label = { Text(appText(R.string.up_networksscreen_cle_api)) }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                    if (importing) Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.sources_import_aide), style = MaterialTheme.typography.bodySmall)
                    importState?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("import-indexeurs-etat")) }
                    if (kind == "torznab") Text(
                        appText(R.string.up_networksscreen_trouver_cle_jackett),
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
                    TextButton({ vm.update { it.copy(indexers = it.indexers + Indexer(name.trim(), url, key, kind = kind)) }; addIndexer = false }, enabled = valid) { Text(appText(R.string.up_socle_ajouter)) }
                }
            },
            dismissButton = { TextButton({ addIndexer = false }) { Text(appText(R.string.up_mainactivity_annuler)) } },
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
    Row(Modifier.fillMaxWidth().findMark(label).switchRow(value, onChange = onChange).padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        HelpButton(label)
        Switch(value, null, RowControl)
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
