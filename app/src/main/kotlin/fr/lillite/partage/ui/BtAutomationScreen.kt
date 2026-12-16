package fr.lillite.partage.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.bittorrent.AutoRemove
import fr.lillite.partage.bittorrent.BtAutomationSettings
import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.bittorrent.GridAction
import fr.lillite.partage.bittorrent.Trackers
import fr.lillite.partage.bittorrent.WeekGrid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext


private fun kib(v: Int) = if (v <= 0) 0 else (v / 1024).coerceAtLeast(1)

private typealias SetAuto = ((BtAutomationSettings) -> BtAutomationSettings) -> Unit

private fun setter(vm: MainViewModel): SetAuto = { f -> vm.updateBt { it.copy(automation = f(it.automation)) } }

/** Réglages › BitTorrent › Automatisation (LD-35): planning, removals, queue, trackers. */
@Composable
fun BtAutomationScreen(vm: MainViewModel, bt: BtSettings) {
    val a = bt.automation
    val set = setter(vm)
    LazyColumn(Modifier.fillMaxSize().testTag("bt-automatisation")) {
        item { GridPart(a, set) }
        item { HorizontalDivider(); RemovePart(vm, a, set) }
        item {
            HorizontalDivider()
            OrgTitle("File et torrents bloqués")
            OrgSwitch("Partage intelligent (LD-21)", "Les torrents dont vous êtes la seule source restent actifs, même file pleine (trois au plus).", a.smartSeeding) { v -> set { it.copy(smartSeeding = v) } }
            OrgNumber("Relancer un téléchargement sans pair après (minutes, 0 = jamais) (LD-22)", a.stallMinutes, 0..1440) { v -> set { it.copy(stallMinutes = v) } }
            OrgNumber("Revérifier les torrents terminés tous les (jours, 0 = jamais) (LD-23)", a.recheckDays, 0..365) { v -> set { it.copy(recheckDays = v) } }
            OrgNote("Une revérification à la fois, seulement sur chargeur.")
        }
        item {
            HorizontalDivider()
            OrgTitle("Extraction des archives (LD-25)")
            OrgChoice("Extraire les archives des torrents", listOf(null, true, false), a.extract, { if (it == null) "Comme Réglages › Fichiers" else if (it) "Oui" else "Non" }) { v -> set { it.copy(extract = v) } }
            OrgTextList("Seulement ces catégories (vide = toutes)", a.extractCategories.toList(), emptyList(), { it.isNotBlank() }) { v -> set { it.copy(extractCategories = v.toSet()) } }
        }
        item { HorizontalDivider(); TrackersPart(vm, a, set) }
    }
}

/** LD-19: the week, hour by hour; a tap gives the next action. */
@Composable
private fun GridPart(a: BtAutomationSettings, set: SetAuto) {
    val g = a.grid
    var brush by remember { mutableStateOf(GridAction.PAUSE) }
    Column(Modifier.padding(bottom = 8.dp)) {
        OrgTitle("Planificateur de la semaine (LD-19)")
        OrgSwitch("Utiliser la grille", "En plus du planificateur simple, qui reste tel quel.", g.enabled) { v -> set { it.copy(grid = it.grid.copy(enabled = v)) } }
        OrgChoice("Action posée d'un appui", GridAction.entries, brush, { it.label }) { brush = it }
        val days = listOf("lun.", "mar.", "mer.", "jeu.", "ven.", "sam.", "dim.")
        for (d in 1..7) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 1.dp)) {
                Text(days[d - 1], Modifier.width(36.dp), style = MaterialTheme.typography.labelSmall)
                for (h in 0..23) {
                    val act = g.at(d, h)
                    Box(
                        Modifier.size(11.dp).padding(0.5.dp).background(colorOf(act)).border(0.5.dp, MaterialTheme.colorScheme.outline)
                            .semantics { contentDescription = "${days[d - 1]} $h h : ${act.label}" }
                            .clickable { set { it.copy(grid = it.grid.with(listOf(d), listOf(h), if (act == brush) GridAction.FULL else brush)) } },
                    )
                }
            }
        }
        Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GridAction.entries.forEach { act ->
                Row { Box(Modifier.size(10.dp).background(colorOf(act))); Text(" " + act.label, style = MaterialTheme.typography.labelSmall) }
            }
        }
        OrgNumber("Limites réduites : réception (Kio/s, 0 = aucune)", kib(g.reducedDownload), 0..1_000_000) { v -> set { it.copy(grid = it.grid.copy(reducedDownload = v * 1024)) } }
        OrgNumber("Limites réduites : envoi (Kio/s, 0 = aucune)", kib(g.reducedUpload), 0..1_000_000) { v -> set { it.copy(grid = it.grid.copy(reducedUpload = v * 1024)) } }
        TextButton({ set { it.copy(grid = WeekGrid(enabled = g.enabled, reducedDownload = g.reducedDownload, reducedUpload = g.reducedUpload)) } }, Modifier.padding(horizontal = 8.dp)) { Text("Tout remettre en pleine vitesse") }
    }
}

private fun colorOf(a: GridAction): Color = when (a) {
    GridAction.FULL -> Color(0xFF4CAF50)
    GridAction.REDUCED -> Color(0xFFFFC107)
    GridAction.UPLOAD_ONLY -> Color(0xFF2196F3)
    GridAction.DOWNLOAD_ONLY -> Color(0xFF9C27B0)
    GridAction.PAUSE -> Color(0xFFF44336)
}

/** LD-20: removal by ratio, age or free space, with a preview. */
@Composable
private fun RemovePart(vm: MainViewModel, a: BtAutomationSettings, set: SetAuto) {
    val r = a.autoRemove
    // each change starts from the saved value, so quick taps do not undo each other
    val upd: ((AutoRemove) -> AutoRemove) -> Unit = { f -> set { it.copy(autoRemove = f(it.autoRemove)) } }
    var preview by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    Column {
        OrgTitle("Suppression automatique (LD-20)")
        OrgSwitch("Retirer les torrents terminés tout seuls", "Coupé par défaut. Seulement les torrents complets.", r.enabled) { v -> upd { x -> x.copy(enabled = v) } }
        OrgNumber("Au ratio (x100, 0 = non)", (r.ratio * 100).toInt(), 0..100_000) { v -> upd { x -> x.copy(ratio = v / 100f) } }
        OrgNumber("Terminés depuis (jours, 0 = non)", r.ageDays, 0..3650) { v -> upd { x -> x.copy(ageDays = v) } }
        OrgNumber("Quand l'espace libre passe sous (Mio, 0 = non)", r.minFreeMiB.toInt(), 0..10_000_000) { v -> upd { x -> x.copy(minFreeMiB = v.toLong()) } }
        OrgSwitch("Supprimer aussi les fichiers", "Sans cela, seul le torrent est retiré (l'espace n'est pas libéré).", r.withFiles) { v -> upd { x -> x.copy(withFiles = v) } }
        OrgTextList("Catégories jamais retirées", r.keepCategories.toList(), emptyList(), { it.isNotBlank() }) { v -> upd { x -> x.copy(keepCategories = v.toSet()) } }
        OrgSwitch(
            "Retirer aussi les torrents privés",
            "Coupé par défaut : leur tracker demande souvent une durée de partage. Les fichiers d'un torrent que vous n'avez pas téléchargé (vos propres fichiers partagés) ne sont jamais supprimés.",
            r.includePrivate,
        ) { v -> upd { x -> x.copy(includePrivate = v) } }
        val previewScope = rememberCoroutineScope()
        TextButton({ previewScope.launch { preview = withContext(Dispatchers.IO) { vm.engines.torrent.autoRemovePreview(r) } } }, Modifier.padding(horizontal = 8.dp)) { Text("Aperçu de ce qui serait retiré maintenant") }
        preview?.let { list ->
            if (list.isEmpty()) OrgNote("Rien ne serait retiré.") else list.forEach { (name, why) -> OrgNote("$name : $why") }
        }
    }
}

/** LD-3 to LD-7: trackers of the user's own, dead ones, rules per tracker, replacement, new versions. */
@Composable
private fun TrackersPart(vm: MainViewModel, a: BtAutomationSettings, set: SetAuto) {
    val scope = rememberCoroutineScope()
    var from by remember { mutableStateOf("") }
    var to by remember { mutableStateOf("") }
    var result by remember { mutableStateOf("") }
    Column(Modifier.padding(bottom = 16.dp)) {
        OrgTitle("Trackers")
        OrgNote("Liste personnelle ajoutée à tous les torrents publics, en plus du catalogue (LD-4). Jamais aux torrents privés.")
        OrgTextList("Adresse d'un tracker", a.userTrackers, emptyList(), { Trackers.valid(it.trim()) }) { v -> set { it.copy(userTrackers = v) } }
        OrgSwitch(
            "Retirer les trackers morts ajoutés par l'appli (LD-5)",
            "Selon le catalogue du jour ; jamais ceux du .torrent ; chaque retrait est noté dans le journal du torrent.",
            a.pruneDeadTrackers,
        ) { v -> set { it.copy(pruneDeadTrackers = v) } }
        OrgSwitch("Avertir quand un torrent est remplacé (LD-7)", "Message du tracker (« unregistered », « trumped »…) ou nouvelle version dans un flux.", a.supersededWarnings) { v -> set { it.copy(supersededWarnings = v) } }
        TrackerRulesPart(vm, a, set)
        OrgTitle("Remplacer un tracker partout (LD-3)")
        OrgNote("Une adresse entière, ou seulement un nom d'hôte. Un torrent privé n'est changé que si l'ancienne adresse est déjà la sienne (changement de passkey).")
        OutlinedTextField(from, { from = it }, Modifier.padding(horizontal = 16.dp), singleLine = true, label = { Text("Ancienne adresse ou hôte") })
        OutlinedTextField(to, { to = it }, Modifier.padding(horizontal = 16.dp), singleLine = true, label = { Text("Nouvelle adresse ou hôte") })
        Row(Modifier.padding(horizontal = 8.dp)) {
            TextButton({ scope.launch { result = "${withContext(Dispatchers.IO) { vm.engines.torrent.replaceTracker(from, to, dryRun = true) }} torrent(s) seraient changés" } }, enabled = from.isNotBlank() && to.isNotBlank()) { Text("Aperçu") }
            Button({ scope.launch { result = "${withContext(Dispatchers.IO) { vm.engines.torrent.replaceTracker(from, to) }} torrent(s) changés" } }, enabled = from.isNotBlank() && to.isNotBlank()) { Text("Remplacer") }
        }
        if (result.isNotEmpty()) OrgNote(result)
    }
}
