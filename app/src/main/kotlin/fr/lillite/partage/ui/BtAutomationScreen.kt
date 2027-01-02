package fr.lillite.partage.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.AutoRemove
import fr.lillite.partage.bittorrent.BtAutomationSettings
import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.bittorrent.GridAction
import fr.lillite.partage.bittorrent.Trackers
import fr.lillite.partage.bittorrent.WeekGrid
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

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
            OrgTitle(appText(R.string.bt_btautomationscreen_file_torrents_bloques))
            OrgSwitch(appText(R.string.bt_btautomationscreen_partage_intelligent), appText(R.string.bt_btautomationscreen_torrents_dont_vous), a.smartSeeding) { v -> set { it.copy(smartSeeding = v) } }
            OrgNumber(appText(R.string.bt_btautomationscreen_relancer_telechargement_sans), a.stallMinutes, 0..1440) { v -> set { it.copy(stallMinutes = v) } }
            OrgNumber(appText(R.string.bt_btautomationscreen_reverifier_torrents_termines), a.recheckDays, 0..365) { v -> set { it.copy(recheckDays = v) } }
            OrgNote(appText(R.string.bt_btautomationscreen_reverification_fois_seulement))
        }
        item {
            HorizontalDivider()
            OrgTitle(appText(R.string.bt_btautomationscreen_extraction_archives))
            OrgChoice(
                appText(R.string.bt_btautomationscreen_extraire_archives_torrents), listOf(null, true, false), a.extract,
                {
                    if (it == null) appText(R.string.bt_btautomationscreen_comme_reglages_fichiers) else if (it) appText(R.string.bt_btautomationscreen_oui) else appText(R.string.bt_btautomationscreen_non)
                },
            ) { v -> set { it.copy(extract = v) } }
            OrgTextList(appText(R.string.bt_btautomationscreen_seulement_ces_categories), a.extractCategories.toList(), emptyList(), { it.isNotBlank() }) { v -> set { it.copy(extractCategories = v.toSet()) } }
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
        OrgTitle(appText(R.string.bt_btautomationscreen_planificateur_semaine))
        OrgSwitch(appText(R.string.bt_btautomationscreen_utiliser_grille), appText(R.string.bt_btautomationscreen_plus_planificateur_simple), g.enabled) { v -> set { it.copy(grid = it.grid.copy(enabled = v)) } }
        OrgChoice(appText(R.string.bt_btautomationscreen_action_posee_appui), GridAction.entries, brush, { it.label }) { brush = it }
        val days = listOf(R.string.bt_jour_lun, R.string.bt_jour_mar, R.string.bt_jour_mer, R.string.bt_jour_jeu, R.string.bt_jour_ven, R.string.bt_jour_sam, R.string.bt_jour_dim).map { appText(it) }
        for (d in 1..7) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 1.dp)) {
                Text(days[d - 1], Modifier.width(36.dp), style = MaterialTheme.typography.labelSmall)
                for (h in 0..23) {
                    val act = g.at(d, h)
                    Box(
                        Modifier.size(11.dp).padding(0.5.dp).background(colorOf(act)).border(0.5.dp, MaterialTheme.colorScheme.outline)
                            .semantics { contentDescription = appText(R.string.bt_grille_case, days[d - 1], h, act.label) }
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
        GridRange(g, brush, days) { on, from, to -> set { it.copy(grid = it.grid.range(on, from, to, brush)) } }
        OrgNumber(appText(R.string.bt_btautomationscreen_limites_reduites_reception), kib(g.reducedDownload), 0..1_000_000) { v -> set { it.copy(grid = it.grid.copy(reducedDownload = v * 1024)) } }
        OrgNumber(appText(R.string.bt_btautomationscreen_limites_reduites_envoi), kib(g.reducedUpload), 0..1_000_000) { v -> set { it.copy(grid = it.grid.copy(reducedUpload = v * 1024)) } }
        TextButton({ set { it.copy(grid = WeekGrid(enabled = g.enabled, reducedDownload = g.reducedDownload, reducedUpload = g.reducedUpload)) } }, Modifier.padding(horizontal = 8.dp)) {
            Text(appText(R.string.bt_btautomationscreen_tout_remettre_pleine))
        }
    }
}

/**
 * AL-9: the same grid without aiming at its small cells: days, a start, an end, one button. The
 * week is also written out, for those who do not tell its colours apart or have it read aloud.
 */
@Composable
private fun GridRange(g: WeekGrid, brush: GridAction, days: List<String>, apply: (Set<Int>, Int, Int) -> Unit) {
    var on by rememberSaveable { mutableStateOf((1..5).toList()) }
    var from by rememberSaveable { mutableIntStateOf(8) }
    var to by rememberSaveable { mutableIntStateOf(18) }
    // the hour typed is not one: nothing is set from the last good one
    var fromOk by remember { mutableStateOf(true) }
    var toOk by remember { mutableStateOf(true) }
    OrgTitle(appText(R.string.al_grille_plage))
    FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (d in 1..7) FilterChip(d in on, { on = if (d in on) on - d else on + d }, { Text(days[d - 1]) })
    }
    OrgNumberLive(appText(R.string.al_grille_de), from, 0..23, { fromOk = it }) { from = it }
    OrgNumberLive(appText(R.string.al_grille_a), to, 1..24, { toOk = it }) { to = it }
    if (to <= from) OrgNote(appText(R.string.al_grille_lendemain))
    Button({ apply(on.toSet(), from, to) }, Modifier.padding(horizontal = 16.dp), enabled = on.isNotEmpty() && fromOk && toOk) { Text(appText(R.string.al_grille_poser, brush.label)) }
    for (d in 1..7) {
        val runs = g.runs(d)
        if (runs.any { it.action != GridAction.FULL }) {
            OrgNote(appText(R.string.em_libelle_valeur, days[d - 1], runs.map { appText(R.string.al_grille_heures, it.from, it.to, it.action.label) }.joinToString(", ")))
        }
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
        OrgTitle(appText(R.string.bt_btautomationscreen_suppression_automatique))
        OrgSwitch(appText(R.string.bt_btautomationscreen_retirer_torrents_termines), appText(R.string.bt_btautomationscreen_coupe_defaut_seulement), r.enabled) { v -> upd { x -> x.copy(enabled = v) } }
        OrgNumber(appText(R.string.bt_btautomationscreen_ratio_non), (r.ratio * 100).roundToInt(), 0..100_000, deletes = true) { v -> upd { x -> x.copy(ratio = v / 100f) } }
        OrgNumber(appText(R.string.bt_btautomationscreen_termines_depuis_jours), r.ageDays, 0..3650, deletes = true) { v -> upd { x -> x.copy(ageDays = v) } }
        OrgNumber(appText(R.string.bt_btautomationscreen_quand_espace_libre), r.minFreeMiB.toInt(), 0..10_000_000, deletes = true) { v -> upd { x -> x.copy(minFreeMiB = v.toLong()) } }
        OrgSwitch(appText(R.string.bt_btautomationscreen_supprimer_aussi_fichiers), appText(R.string.bt_btautomationscreen_sans_cela_seul), r.withFiles) { v -> upd { x -> x.copy(withFiles = v) } }
        OrgTextList(appText(R.string.bt_btautomationscreen_categories_jamais_retirees), r.keepCategories.toList(), emptyList(), { it.isNotBlank() }) { v -> upd { x -> x.copy(keepCategories = v.toSet()) } }
        OrgSwitch(
            appText(R.string.bt_btautomationscreen_retirer_aussi_torrents),
            appText(R.string.bt_btautomationscreen_coupe_defaut_leur),
            r.includePrivate,
        ) { v -> upd { x -> x.copy(includePrivate = v) } }
        val previewScope = rememberCoroutineScope()
        val drafts = LocalDrafts.current
        TextButton({
            drafts.saveAll()
            previewScope.launch { preview = withContext(Dispatchers.IO) { vm.engines.torrent.autoRemovePreview(vm.btSettings().automation.autoRemove) } }
        }, Modifier.padding(horizontal = 8.dp)) { Text(appText(R.string.bt_btautomationscreen_apercu_serait_retire)) }
        preview?.let { list ->
            if (list.isEmpty()) OrgNote(appText(R.string.bt_btautomationscreen_rien_serait_retire)) else list.forEach { (name, why) -> OrgNote(appText(R.string.em_libelle_valeur, name, why)) }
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
        OrgTitle(appText(R.string.bt_btautomationscreen_trackers))
        OrgNote(appText(R.string.bt_btautomationscreen_liste_personnelle_ajoutee))
        OrgTextList(appText(R.string.bt_btautomationscreen_adresse_tracker), a.userTrackers, emptyList(), { Trackers.valid(it.trim()) }) { v -> set { it.copy(userTrackers = v) } }
        OrgSwitch(
            appText(R.string.bt_btautomationscreen_retirer_trackers_morts),
            appText(R.string.bt_btautomationscreen_selon_catalogue_jour),
            a.pruneDeadTrackers,
        ) { v -> set { it.copy(pruneDeadTrackers = v) } }
        OrgSwitch(appText(R.string.bt_btautomationscreen_avertir_quand_torrent), appText(R.string.bt_btautomationscreen_message_tracker_unregistered), a.supersededWarnings) { v -> set { it.copy(supersededWarnings = v) } }
        TrackerRulesPart(vm, a, set)
        OrgTitle(appText(R.string.bt_btautomationscreen_remplacer_tracker_partout))
        OrgNote(appText(R.string.bt_btautomationscreen_adresse_entiere_seulement))
        OutlinedTextField(from, { from = it }, Modifier.padding(horizontal = 16.dp), singleLine = true, label = { Text(appText(R.string.bt_btautomationscreen_ancienne_adresse_hote)) })
        OutlinedTextField(to, { to = it }, Modifier.padding(horizontal = 16.dp), singleLine = true, label = { Text(appText(R.string.bt_btautomationscreen_nouvelle_adresse_hote)) })
        Row(Modifier.padding(horizontal = 8.dp)) {
            TextButton({
                scope.launch { result = appText(R.string.bt_btautomationscreen_torrent_seraient_changes, withContext(Dispatchers.IO) { vm.engines.torrent.replaceTracker(from, to, dryRun = true) }) }
            }, enabled = from.isNotBlank() && to.isNotBlank()) { Text(appText(R.string.bt_btautomationscreen_apercu)) }
            Button({
                scope.launch { result = appText(R.string.bt_btautomationscreen_torrent_changes, withContext(Dispatchers.IO) { vm.engines.torrent.replaceTracker(from, to) }) }
            }, enabled = from.isNotBlank() && to.isNotBlank()) { Text(appText(R.string.bt_btautomationscreen_remplacer)) }
        }
        if (result.isNotEmpty()) OrgNote(result)
    }
}
