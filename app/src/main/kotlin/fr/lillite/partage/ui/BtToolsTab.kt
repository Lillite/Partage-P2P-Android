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
import fr.lillite.partage.core.Format

/** One entry of the Outils sub-tab: a title, what it does, and the settings page it opens. */
internal data class BtTool(val page: String, val title: String, val summary: String)

/**
 * The BitTorrent tools gathered in one place (LA-13). They stay reachable from Réglages exactly
 * as before: this list only adds a second, shorter way to reach them.
 */
internal val BT_TOOLS = listOf(
    BtTool("create", "Créer un torrent", "Fabriquer un .torrent ou un magnet à partir de vos fichiers."),
    BtTool("trackers", "Trackers publics", "Catalogue des trackers publics ajoutés aux torrents publics."),
    BtTool("ipfilter", "Filtre IP et pairs bannis", "Listes de blocage et pairs que vous avez bannis."),
    BtTool("schedule", "Vitesse réduite et planificateur", "Mode tortue et plages horaires."),
    BtTool("rss", "Flux RSS et téléchargement automatique", "Abonnements et règles de téléchargement."),
    BtTool("stats", "Statistiques de l'appli", "Totaux depuis l'installation, tous réseaux."),
    BtTool(INDEX_PAGE, "Index des torrents", "Contenu, protection, fraîcheur, parcourir, exporter et importer l'index local."),
    BtTool("seedbox", "Seedbox", "Envoyer des torrents à une seedbox."),
    BtTool("raw", "Éditeur brut libtorrent", "Tous les réglages du moteur, pour les experts."),
)

@Composable
fun BtToolsTab(vm: MainViewModel) {
    var history by rememberSaveable { mutableStateOf(false) }
    var display by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 8.dp).testTag("outils-bittorrent")) {
        ToolEntry("Affichage de la liste", "Densité, informations montrées, unités, couleurs, notifications.") { display = true }
        ToolEntry("Historique des téléchargements", "Tous les torrents terminés ou retirés, avec leur magnet.") { history = true }
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        BT_TOOLS.forEach { t -> ToolEntry(t.title, t.summary) { vm.openSettings(t.page) } }
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        Text("Réglages BitTorrent", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        fr.lillite.partage.bittorrent.SettingItem.Section.entries.forEach { sec -> ToolEntry(sec.title, sec.summary) { vm.openSettings(sec.name) } }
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
        confirmButton = { TextButton(onClick = onClose) { Text("Fermer") } },
        title = { Text("Affichage de la liste") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).testTag("affichage-liste-bt")) {
                Label("Densité")
                Chips(BtDensity.entries.map { it.name to it.label }, s.density) { v -> set { it.copy(density = v) } }
                Label("Informations montrées")
                Check("Débits", s.showRates) { v -> set { it.copy(showRates = v) } }
                Check("Pairs et sources", s.showPeers) { v -> set { it.copy(showPeers = v) } }
                Check("Ratio", s.showRatio) { v -> set { it.copy(showRatio = v) } }
                Check("Temps restant", s.showEta) { v -> set { it.copy(showEta = v) } }
                Check("Catégorie et étiquettes", s.showLabels) { v -> set { it.copy(showLabels = v) } }
                Check("Position dans la file", s.showQueue) { v -> set { it.copy(showQueue = v) } }
                Check("Taille", s.showSize) { v -> set { it.copy(showSize = v) } }
                Check("Couleur selon l'état", s.stateColors) { v -> set { it.copy(stateColors = v) } }
                Check("Badge Public / I2P", s.networkBadge) { v -> set { it.copy(networkBadge = v) } }
                Check("Glisser pour mettre en pause", s.swipeToPause) { v -> set { it.copy(swipeToPause = v) } }
                Label("Unités des tailles")
                Chips(Format.Units.entries.map { it.name to it.label }, s.sizeUnits) { v -> set { it.copy(sizeUnits = v) } }
                Check("Débits en bits par seconde (Mbit/s)", s.bitRates) { v -> set { it.copy(bitRates = v) } }
                Label("Rafraîchissement de la liste")
                Chips(listOf(1, 2, 5).map { "$it" to "$it s" }, "${s.refreshSeconds}") { v -> set { it.copy(refreshSeconds = v.toInt()) } }
                Label("Notifications")
                Check("Téléchargement terminé", s.notifyFinished) { v -> set { it.copy(notifyFinished = v) } }
                Check("Erreur d'un torrent", s.notifyError) { v -> set { it.copy(notifyError = v) } }
                Check("Disque presque plein", s.notifyDiskFull) { v -> set { it.copy(notifyDiskFull = v) } }
                Label("Graphiques")
                Check("Garder l'historique des graphiques après un redémarrage", s.keepGraphs) { v -> set { it.copy(keepGraphs = v) } }
            }
        },
    )
}

/** Row density of the torrent list (LA-14). */
enum class BtDensity(val label: String) {
    COMFORTABLE("Confortable"), COMPACT("Compacte"), DETAILED("Détaillée");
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
