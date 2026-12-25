@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package fr.lillite.partage.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import fr.lillite.partage.BtTabSettings
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.core.Format
import fr.lillite.partage.i18n.appText

/**
 * One entry of the Outils sub-tab: a title, what it does, and the settings page it opens.
 * [title] and [summary] stay French (the plan, the search and the tests read them); the screen shows [titleRes] and [summaryRes].
 */
internal data class BtTool(val page: String, val title: String, val summary: String, val titleRes: Int, val summaryRes: Int)

/**
 * The BitTorrent tools gathered in one place (LA-13, OA-61). The settings pages that were listed
 * here too (Filtre IP, Vitesse réduite, Éditeur brut) live in BitTorrent › Réglages since lot 3 of
 * the cahier OA, by family; the eight sections are there too, behind one link. The RSS feeds and
 * the statistics are at their own place ([BT_TOOLS_ELSEWHERE]).
 */
internal val BT_TOOLS = listOf(
    BtTool("create", "Créer un torrent", "Fabriquer un .torrent ou un magnet à partir de vos fichiers.", R.string.zf_reg_creer_torrent, R.string.zf_btt_fabriquer_torrent_magnet),
    BtTool("trackers", "Trackers publics", "Catalogue des trackers publics ajoutés aux torrents publics.", R.string.zf_reg_trackers_publics, R.string.zf_btt_catalogue_trackers_publics),
    BtTool(INDEX_PAGE, "Index des torrents", "Contenu, protection, fraîcheur, parcourir, exporter et importer l'index local.", R.string.zf_reg_index_torrents, R.string.zf_btt_contenu_protection_fraicheur),
    BtTool("seedbox", "Seedbox", "Envoyer des torrents à une seedbox.", R.string.zf_reg_seedbox, R.string.zf_btt_envoyer_torrents_seedbox),
    BtTool("bt-mutable", "Torrents mutables", "Suivre les liens qui changent de version (BEP 46) et publier les vôtres.", R.string.zf_reg_torrents_mutables, R.string.zf_btt_suivre_liens_changent),
    BtTool("bt-avis", "Notes et avis", "Noter vos torrents publics et lire les avis des autres (DHT, signés).", R.string.zf_reg_notes_avis, R.string.zf_btt_noter_vos_torrents),
    BtTool("bt-annuaire-torrents", "Annuaire des torrents", "Publier votre liste de torrents publics et parcourir celle des membres que vous suivez.", R.string.zf_reg_annuaire_torrents, R.string.zf_btt_publier_votre_liste),
    BtTool("bt-crossseed", "Cross-seed", "Partager aussi les torrents d'autres sites qui ont les mêmes fichiers, sans rien télécharger.", R.string.zf_reg_cross_seed, R.string.zf_btt_partager_aussi_torrents),
    BtTool("bt-irc", "Annonces IRC", "Ajouter tout seul les torrents annoncés sur un salon IRC, avec une définition autodl et des filtres.", R.string.zf_reg_annonces_irc, R.string.zf_btt_ajouter_tout_seul),
    BtTool("bt-chat", "Salons de discussion BiglyBT", "Discuter avec les utilisateurs de BiglyBT, salons généraux et salon de chaque torrent public.", R.string.zf_reg_salons_discussion_biglybt, R.string.zf_btt_discuter_utilisateurs_biglybt),
)

/** OA-19: the BitTorrent settings pages that left this list for BitTorrent › Réglages (still opened by their routes). */
internal val BT_TOOLS_MOVED = listOf("ipfilter", "schedule", "raw")

/**
 * OA-23, lot 3b: the pages that left this list for their single place outside the Réglages
 * sub-tab: the RSS feeds (Flux › Gestion des flux et règles) and the statistics (BitTorrent ›
 * Statistiques). Their routes still open them there.
 */
internal val BT_TOOLS_ELSEWHERE = listOf("rss", "stats")

@Composable
fun BtToolsTab(vm: MainViewModel, open: (String) -> Unit, openSettings: () -> Unit) {
    var history by rememberSaveable { mutableStateOf(false) }
    var display by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 8.dp).testTag("outils-bittorrent")) {
        ToolEntry(appText(R.string.zf_btt_affichage_liste), appText(R.string.zf_btt_densite_informations_montrees)) { display = true }
        ToolEntry(appText(R.string.zf_btt_historique_telechargements), appText(R.string.zf_btt_tous_torrents_termines)) { history = true }
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        BT_TOOLS.forEach { t -> ToolEntry(appText(t.titleRes), appText(t.summaryRes)) { open(t.page) } }
        // LE-37: next to the Seedbox, whose qBittorrent and Transmission clients it drives
        ToolEntry(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.distants_titre), androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.distants_resume)) { open(REMOTES_PAGE) }
        // LF-1..7: import, export, editor (texts in values/strings.xml)
        ToolEntry(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.lf_import_titre), androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.lf_import_resume)) { open(BT_IMPORT_PAGE) }
        ToolEntry(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.lf_editer_titre), androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.lf_editer_resume)) { open(BT_EDIT_PAGE) }
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        // OA-19: one link to the Réglages sub-tab, instead of the eight sections listed again
        ToolEntry(shownPageTitle("bt-reglages"), androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.oa_bt_reglages_resume), openSettings)
    }
    if (history) BtHistoryScreen(vm) { history = false }
    if (display) BtDisplayDialog(vm) { display = false }
}

@Composable
private fun ToolEntry(title: String, summary: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Settings of the torrent list and the tab (LA-4, LA-8, LA-14 to LA-18, LA-21). */
@Composable
fun BtDisplayDialog(vm: MainViewModel, onClose: () -> Unit) {
    val settings by vm.settings.collectAsState()
    val s = settings.btTab
    fun set(change: (BtTabSettings) -> BtTabSettings) = vm.update { it.copy(btTab = change(it.btTab)) }
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClick = onClose) { Text(appText(R.string.zf_reg_fermer)) } },
        title = { Text(appText(R.string.zf_btt_affichage_liste)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).testTag("affichage-liste-bt")) {
                Label(appText(R.string.zf_btt_densite))
                Chips(BtDensity.entries.map { it.name to it.label }, s.density) { v -> set { it.copy(density = v) } }
                Label(appText(R.string.zf_btt_informations_montrees))
                Check(appText(R.string.zf_tdf_debits), s.showRates) { v -> set { it.copy(showRates = v) } }
                Check(appText(R.string.zf_btt_pairs_sources), s.showPeers) { v -> set { it.copy(showPeers = v) } }
                Check(appText(R.string.zf_btt_ratio), s.showRatio) { v -> set { it.copy(showRatio = v) } }
                Check(appText(R.string.zf_btt_temps_restant), s.showEta) { v -> set { it.copy(showEta = v) } }
                Check(appText(R.string.zf_btt_categorie_etiquettes), s.showLabels) { v -> set { it.copy(showLabels = v) } }
                Check(appText(R.string.zf_btt_position_file), s.showQueue) { v -> set { it.copy(showQueue = v) } }
                Check(appText(R.string.zf_btt_taille), s.showSize) { v -> set { it.copy(showSize = v) } }
                Check(appText(R.string.zf_btt_couleur_selon_etat), s.stateColors) { v -> set { it.copy(stateColors = v) } }
                Check(appText(R.string.zf_btt_badge_public), s.networkBadge) { v -> set { it.copy(networkBadge = v) } }
                Check(appText(R.string.zf_btt_glisser_mettre_pause), s.swipeToPause) { v -> set { it.copy(swipeToPause = v) } }
                Label(appText(R.string.zf_btt_unites_tailles))
                Chips(Format.Units.entries.map { it.name to it.label }, s.sizeUnits) { v -> set { it.copy(sizeUnits = v) } }
                Check(appText(R.string.zf_btt_debits_bits_seconde), s.bitRates) { v -> set { it.copy(bitRates = v) } }
                Label(appText(R.string.zf_btt_rafraichissement_liste))
                Chips(listOf(1, 2, 5).map { "$it" to "$it s" }, "${s.refreshSeconds}") { v -> set { it.copy(refreshSeconds = v.toInt()) } }
                Label(appText(R.string.zf_reg_notifications))
                Check(appText(R.string.zf_btt_telechargement_termine), s.notifyFinished) { v -> set { it.copy(notifyFinished = v) } }
                Check(appText(R.string.zf_btt_erreur_torrent), s.notifyError) { v -> set { it.copy(notifyError = v) } }
                Check(appText(R.string.zf_btt_disque_presque_plein), s.notifyDiskFull) { v -> set { it.copy(notifyDiskFull = v) } }
                Label(appText(R.string.zf_btt_graphiques))
                Check(appText(R.string.zf_btt_garder_historique_graphiques), s.keepGraphs) { v -> set { it.copy(keepGraphs = v) } }
            }
        },
    )
}

/** Row density of the torrent list (LA-14). */
enum class BtDensity(private val labelRes: Int) {
    COMFORTABLE(R.string.zf_btt_confortable), COMPACT(R.string.zf_btt_compacte), DETAILED(R.string.zf_btt_detaillee);

    /** Read when shown, in the app's language. */
    val label: String get() = appText(labelRes)
    companion object { fun of(name: String) = entries.firstOrNull { it.name == name } ?: COMFORTABLE }
}

@Composable
private fun Label(t: String) =
    Text(t, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))

@Composable
private fun Chips(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { (v, l) -> FilterChip(selected = v == selected, onClick = { onSelect(v) }, label = { Text(l) }) }
    }
}

@Composable
private fun Check(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Switch) { onChange(!value) }.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = value, onCheckedChange = null)
    }
}
