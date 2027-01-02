package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.AllDone
import fr.lillite.partage.bittorrent.BtOrganizeSettings
import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.bittorrent.EndAction
import fr.lillite.partage.bittorrent.ExcludePatterns
import fr.lillite.partage.bittorrent.StopCondition
import fr.lillite.partage.core.Format
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.launch
import java.io.File

/**
 * Réglages › BitTorrent › Organisation (lot 3a, LC-23): folders, exclusions, suffix, copies of
 * the .torrent, watched folders, categories, rules, presets and end actions, on one page.
 */
@Composable
fun OrganizeScreen(vm: MainViewModel, bt: BtSettings) {
    val o = bt.organize
    val set: ((BtOrganizeSettings) -> BtOrganizeSettings) -> Unit = { f -> vm.updateBt { it.copy(organize = f(it.organize)) } }
    ForgetTypedAddresses()
    LazyColumn(Modifier.fillMaxSize().testTag("organisation")) {
        item { FoldersPart(vm, o, set) }
        item { HorizontalDivider(); FilesPart(o, set) }
        item { HorizontalDivider(); AddPart(o, set) }
        item { HorizontalDivider(); EndPart(o, set) }
        item { HorizontalDivider(); WatchPart(vm, o, set) }
        item { HorizontalDivider(); CategoriesPart(vm, o, set) }
        item { HorizontalDivider(); RulesPart(vm, o, set) }
        item { HorizontalDivider(); PresetsPart(vm, o, set) }
    }
}

@Composable
private fun FoldersPart(vm: MainViewModel, o: BtOrganizeSettings, set: ((BtOrganizeSettings) -> BtOrganizeSettings) -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp)) {
        OrgTitle(appText(R.string.ui_organizescreen_dossiers))
        FolderField(vm, appText(R.string.ui_organizescreen_dossier_telechargements_cours), o.incompleteFolder, { v -> set { it.copy(incompleteFolder = v) } }, emptyLabel = appText(R.string.ui_organizescreen_directement_dossier_final))
        OrgNote(appText(R.string.ui_organizescreen_torrent_telecharge_rejoint))
        FolderField(vm, appText(R.string.ui_organizescreen_copie_chaque_torrent), o.copyTorrentOnAdd, { v -> set { it.copy(copyTorrentOnAdd = v) } }, emptyLabel = appText(R.string.ui_organizescreen_aucune_copie))
        FolderField(vm, appText(R.string.ui_organizescreen_copie_torrent_telechargements), o.copyTorrentOnFinish, { v -> set { it.copy(copyTorrentOnFinish = v) } }, emptyLabel = appText(R.string.ui_organizescreen_aucune_copie))
        WriteTest(vm, listOf(vm.btFolderPath(), o.incompleteFolder).filter { it.isNotBlank() }.distinct())
    }
}

/** LC-18: write speed of the download folders, with a word when the internal memory is much faster. */
@Composable
internal fun WriteTest(vm: MainViewModel, folders: List<String>) {
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<List<String>>(emptyList()) }
    Button({
        running = true
        scope.launch {
            result = folders.map { path ->
                val (r, advice) = vm.writeSpeed(File(path))
                val speed = if (r.error != null) appText(R.string.ui_organizescreen_echec, r.error) else Format.rate(r.bytesPerSecond)
                appText(R.string.em_libelle_valeur, path, speed) + (advice?.let { "\n$it" } ?: "")
            }
            running = false
        }
    }, Modifier.padding(vertical = 8.dp), enabled = !running) { Text(if (running) appText(R.string.ui_organizescreen_mesure_cours) else appText(R.string.ui_organizescreen_mesurer_vitesse_ecriture)) }
    result.forEach { Text(it, Modifier.padding(vertical = 2.dp)) }
}

@Composable
private fun FilesPart(o: BtOrganizeSettings, set: ((BtOrganizeSettings) -> BtOrganizeSettings) -> Unit) {
    Column {
        OrgTitle(appText(R.string.ui_organizescreen_fichiers))
        OrgNote(appText(R.string.ui_organizescreen_fichiers_telecharger_exe))
        OrgTextList(appText(R.string.ui_organizescreen_motif), o.excludePatterns, ExcludePatterns.SUGGESTED, { ExcludePatterns.regexOf(it) != null }) { v -> set { it.copy(excludePatterns = v) } }
        OrgSwitch(appText(R.string.ui_organizescreen_suffixe_pendant_telechargement), appText(R.string.ui_organizescreen_chaque_fichier_reprend), o.partSuffix) { v -> set { it.copy(partSuffix = v) } }
        OrgSwitch(appText(R.string.ui_organizescreen_annoncer_fichiers_galerie), null, o.mediaScan) { v -> set { it.copy(mediaScan = v) } }
        OrgSwitch(appText(R.string.ui_organizescreen_prevenir_faux_probables), appText(R.string.ui_organizescreen_executable_video_archive), o.fakeWarnings) { v -> set { it.copy(fakeWarnings = v) } }
    }
}

@Composable
private fun AddPart(o: BtOrganizeSettings, set: ((BtOrganizeSettings) -> BtOrganizeSettings) -> Unit) {
    Column {
        OrgTitle(appText(R.string.ui_organizescreen_ajout))
        OrgChoice(appText(R.string.ui_organizescreen_arret_automatique), StopCondition.entries, o.stopCondition, { it.label }) { v -> set { it.copy(stopCondition = v) } }
        OrgSwitch(
            appText(R.string.ui_organizescreen_lien_magnets),
            appText(R.string.ui_organizescreen_recupere_torrent_indique),
            o.magnetExactSource,
        ) { v -> set { it.copy(magnetExactSource = v) } }
        OrgSwitch(appText(R.string.ui_organizescreen_liens_magnets_sources), appText(R.string.ui_organizescreen_jamais_torrent_prive), o.magnetWebSeeds) { v -> set { it.copy(magnetWebSeeds = v) } }
    }
}

@Composable
private fun EndPart(o: BtOrganizeSettings, set: ((BtOrganizeSettings) -> BtOrganizeSettings) -> Unit) {
    Column {
        OrgTitle(appText(R.string.ui_organizescreen_fin_telechargements))
        OrgChoice(appText(R.string.ui_organizescreen_action_fin_telechargement), EndAction.entries, o.finishAction, { it.label }) { v -> set { it.copy(finishAction = v) } }
        OrgChoice(appText(R.string.ui_organizescreen_quand_tout_termine), AllDone.Mode.entries, o.allDone, { it.label }) { v -> set { it.copy(allDone = v) } }
        OrgSwitch(appText(R.string.ui_organizescreen_attendre_aussi_fin), null, o.allDoneIncludesSeeding) { v -> set { it.copy(allDoneIncludesSeeding = v) } }
        OrgChoice(appText(R.string.ui_organizescreen_action_limite_partage), EndAction.entries - EndAction.NOTHING, o.limitAction, { it.label }) { v -> set { it.copy(limitAction = v) } }
        OrgNumber(appText(R.string.ui_organizescreen_limite_minutes_sans), o.inactiveSeedMinutes, 0..525_600) { v -> set { it.copy(inactiveSeedMinutes = v) } }
        OrgNote(appText(R.string.ui_organizescreen_ratio_duree_partage))
    }
}

@Composable
private fun WatchPart(vm: MainViewModel, o: BtOrganizeSettings, set: ((BtOrganizeSettings) -> BtOrganizeSettings) -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp)) {
        OrgTitle(appText(R.string.ui_organizescreen_dossiers_surveilles))
        OrgNote(appText(R.string.ui_organizescreen_chaque_fichier_torrent))
        o.watchFolders.forEachIndexed { i, path ->
            RemovableFolder(vm, appText(R.string.ui_organizescreen_dossier_surveille, i + 1), path, { v -> set { it.copy(watchFolders = it.watchFolders.map { p -> if (p == path) v else p }.distinct()) } }) {
                set { it.copy(watchFolders = it.watchFolders - path) }
            }
        }
        FolderField(vm, appText(R.string.ui_organizescreen_ajouter_dossier_surveille), "", { v -> if (v.isNotBlank()) set { it.copy(watchFolders = (it.watchFolders + v).distinct()) } })
        OrgSwitch(appText(R.string.ui_organizescreen_supprimer_fichier_fois), appText(R.string.ui_organizescreen_sinon_renomme_added), o.watchDelete) { v -> set { it.copy(watchDelete = v) } }
        OrgNumber(appText(R.string.ui_organizescreen_secondes_entre_deux), o.watchSeconds, 15..3600) { v -> set { it.copy(watchSeconds = v) } }
    }
}
