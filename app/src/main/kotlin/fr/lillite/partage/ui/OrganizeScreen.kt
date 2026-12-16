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
import fr.lillite.partage.bittorrent.AllDone
import fr.lillite.partage.bittorrent.BtOrganizeSettings
import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.bittorrent.EndAction
import fr.lillite.partage.bittorrent.ExcludePatterns
import fr.lillite.partage.bittorrent.StopCondition
import fr.lillite.partage.core.Format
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
        OrgTitle("Dossiers")
        FolderField(vm, "Dossier des téléchargements en cours (LC-2)", o.incompleteFolder, { v -> set { it.copy(incompleteFolder = v) } }, emptyLabel = "Directement dans le dossier final")
        OrgNote("Un torrent qui s'y télécharge rejoint son dossier final une fois complet. Un torrent dont les fichiers existent déjà garde leur place.")
        FolderField(vm, "Copie de chaque .torrent ajouté (LC-6)", o.copyTorrentOnAdd, { v -> set { it.copy(copyTorrentOnAdd = v) } }, emptyLabel = "Aucune copie")
        FolderField(vm, "Copie du .torrent des téléchargements terminés (LC-6)", o.copyTorrentOnFinish, { v -> set { it.copy(copyTorrentOnFinish = v) } }, emptyLabel = "Aucune copie")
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
                val speed = if (r.error != null) "échec (${r.error})" else Format.rate(r.bytesPerSecond)
                "$path : $speed" + (advice?.let { "\n$it" } ?: "")
            }
            running = false
        }
    }, Modifier.padding(vertical = 8.dp), enabled = !running) { Text(if (running) "Mesure en cours…" else "Mesurer la vitesse d'écriture (LC-18)") }
    result.forEach { Text(it, Modifier.padding(vertical = 2.dp)) }
}

@Composable
private fun FilesPart(o: BtOrganizeSettings, set: ((BtOrganizeSettings) -> BtOrganizeSettings) -> Unit) {
    Column {
        OrgTitle("Fichiers")
        OrgNote("Fichiers à ne pas télécharger (LC-4) : « *.exe », « *sample* », « Extras/ »… Une étoile remplace n'importe quel texte.")
        OrgTextList("Motif", o.excludePatterns, ExcludePatterns.SUGGESTED, { ExcludePatterns.regexOf(it) != null }) { v -> set { it.copy(excludePatterns = v) } }
        OrgSwitch("Suffixe « .!pp » pendant le téléchargement (LC-5)", "Chaque fichier reprend son nom dès qu'il est complet.", o.partSuffix) { v -> set { it.copy(partSuffix = v) } }
        OrgSwitch("Annoncer les fichiers à la galerie et à la musique (LC-7)", null, o.mediaScan) { v -> set { it.copy(mediaScan = v) } }
        OrgSwitch("Prévenir des faux probables à l'ajout (LC-12)", "Exécutable dans une vidéo, archive à mot de passe, taille incohérente…", o.fakeWarnings) { v -> set { it.copy(fakeWarnings = v) } }
    }
}

@Composable
private fun AddPart(o: BtOrganizeSettings, set: ((BtOrganizeSettings) -> BtOrganizeSettings) -> Unit) {
    Column {
        OrgTitle("Ajout")
        OrgChoice("Arrêt automatique (LC-11)", StopCondition.entries, o.stopCondition, { it.label }) { v -> set { it.copy(stopCondition = v) } }
        OrgSwitch(
            "Lien « xs= » des magnets (LC-14)",
            "Récupère le .torrent indiqué (HTTPS seulement) s'il s'agit bien du même torrent. Jamais ailleurs que chez son tracker pour un torrent privé.",
            o.magnetExactSource,
        ) { v -> set { it.copy(magnetExactSource = v) } }
        OrgSwitch("Liens « as= » des magnets en sources web (LC-14)", "Jamais pour un torrent privé.", o.magnetWebSeeds) { v -> set { it.copy(magnetWebSeeds = v) } }
    }
}

@Composable
private fun EndPart(o: BtOrganizeSettings, set: ((BtOrganizeSettings) -> BtOrganizeSettings) -> Unit) {
    Column {
        OrgTitle("Fin des téléchargements")
        OrgChoice("Action à la fin d'un téléchargement (LC-8)", EndAction.entries, o.finishAction, { it.label }) { v -> set { it.copy(finishAction = v) } }
        OrgChoice("Quand tout est terminé (LC-10)", AllDone.Mode.entries, o.allDone, { it.label }) { v -> set { it.copy(allDone = v) } }
        OrgSwitch("Attendre aussi la fin des partages (LC-10)", null, o.allDoneIncludesSeeding) { v -> set { it.copy(allDoneIncludesSeeding = v) } }
        OrgChoice("Action à une limite de partage (LC-20)", EndAction.entries - EndAction.NOTHING, o.limitAction, { it.label }) { v -> set { it.copy(limitAction = v) } }
        OrgNumber("Limite : minutes sans envoi (0 = jamais) (LC-20)", o.inactiveSeedMinutes, 0..525_600) { v -> set { it.copy(inactiveSeedMinutes = v) } }
        OrgNote("Le ratio et la durée de partage généraux se règlent dans Réglages › BitTorrent › File d'attente ; ceux d'un torrent dans son détail.")
    }
}

@Composable
private fun WatchPart(vm: MainViewModel, o: BtOrganizeSettings, set: ((BtOrganizeSettings) -> BtOrganizeSettings) -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp)) {
        OrgTitle("Dossiers surveillés (LC-1)")
        OrgNote("Chaque fichier .torrent ou .magnet déposé dans ces dossiers est ajouté, avec les règles ci-dessous.")
        o.watchFolders.forEachIndexed { i, path ->
            RemovableFolder(vm, "Dossier surveillé ${i + 1}", path, { v -> set { it.copy(watchFolders = it.watchFolders.map { p -> if (p == path) v else p }.distinct()) } }) {
                set { it.copy(watchFolders = it.watchFolders - path) }
            }
        }
        FolderField(vm, "Ajouter un dossier surveillé", "", { v -> if (v.isNotBlank()) set { it.copy(watchFolders = (it.watchFolders + v).distinct()) } })
        OrgSwitch("Supprimer le fichier une fois ajouté", "Sinon il est renommé « .added ».", o.watchDelete) { v -> set { it.copy(watchDelete = v) } }
        OrgNumber("Secondes entre deux regards", o.watchSeconds, 15..3600) { v -> set { it.copy(watchSeconds = v) } }
    }
}
