package fr.lillite.partage.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.bittorrent.BtAddPreset
import fr.lillite.partage.bittorrent.BtOrganizeSettings
import fr.lillite.partage.bittorrent.BtRule
import fr.lillite.partage.bittorrent.EndAction
import fr.lillite.partage.bittorrent.StopCondition

/* Categories, rules and presets of the « Organisation » page (LC-3, LC-9, LC-13). */

/** A chosen folder with a « Retirer » button beside it. */
@Composable
internal fun RemovableFolder(vm: MainViewModel, label: String, path: String, onChange: (String) -> Unit, onRemove: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        FolderField(vm, label, path, onChange, Modifier.weight(1f))
        TextButton(onRemove) { Text("Retirer") }
    }
}

@Composable
internal fun CategoriesPart(vm: MainViewModel, o: BtOrganizeSettings, set: ((BtOrganizeSettings) -> BtOrganizeSettings) -> Unit) {
    var name by remember { mutableStateOf("") }
    Column(Modifier.padding(horizontal = 16.dp)) {
        OrgTitle("Dossiers des catégories (LC-3)")
        OrgNote("Un torrent d'une catégorie se télécharge dans son dossier. « Films/HD » est une sous-catégorie de « Films » : sans dossier à elle, elle prend un sous-dossier « HD » de celui de « Films ».")
        o.categoryFolders.toSortedMap().forEach { (cat, path) ->
            RemovableFolder(vm, cat, path, { v -> set { it.copy(categoryFolders = it.categoryFolders + (cat to v)) } }) {
                set { it.copy(categoryFolders = it.categoryFolders - cat) }
            }
        }
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Nouvelle catégorie") })
        if (name.isNotBlank()) FolderField(vm, "Dossier de « ${name.trim()} »", "", { v ->
            if (v.isNotBlank()) { set { it.copy(categoryFolders = it.categoryFolders + (name.trim() to v)) }; name = "" }
        })
        OrgSwitch("Changer de catégorie déplace les fichiers", null, o.moveOnCategoryChange) { v -> set { it.copy(moveOnCategoryChange = v) } }
    }
}

@Composable
internal fun RulesPart(vm: MainViewModel, o: BtOrganizeSettings, set: ((BtOrganizeSettings) -> BtOrganizeSettings) -> Unit) {
    var editing by remember { mutableStateOf<Int?>(null) }
    Column {
        OrgTitle("Règles d'ajout (LC-9)")
        OrgNote("Appliquées à chaque ajout, dans l'ordre : la dernière qui s'applique l'emporte. Une règle n'ajoute jamais de source.")
        o.rules.forEachIndexed { i, r ->
            OrgSwitch(r.name.ifBlank { "Règle ${i + 1}" }, ruleSummary(r), r.enabled) { v -> set { it.copy(rules = it.rules.mapIndexed { j, x -> if (j == i) x.copy(enabled = v) else x }) } }
            Row(Modifier.padding(start = 16.dp)) {
                TextButton({ editing = i }) { Text("Modifier") }
                TextButton({ set { it.copy(rules = it.rules.filterIndexed { j, _ -> j != i }) } }) { Text("Supprimer") }
            }
        }
        TextButton({ editing = -1 }, Modifier.padding(start = 8.dp)) { Text("Ajouter une règle") }
    }
    editing?.let { i ->
        RuleDialog(vm, o.rules.getOrNull(i) ?: BtRule(""), { editing = null }) { r ->
            set { it.copy(rules = if (i in it.rules.indices) it.rules.mapIndexed { j, x -> if (j == i) r else x } else it.rules + r) }
            editing = null
        }
    }
}

private fun ruleSummary(r: BtRule): String = buildList {
    if (r.trackerContains.isNotBlank()) add("tracker « ${r.trackerContains} »")
    if (r.nameContains.isNotBlank()) add("nom « ${r.nameContains} »")
    if (r.tag.isNotBlank()) add("étiquette « ${r.tag} »")
    if (r.category.isNotBlank()) add("catégorie « ${r.category} »")
}.joinToString(", ").ifBlank { "aucune condition : jamais appliquée" }

@Composable
private fun RuleDialog(vm: MainViewModel, start: BtRule, close: () -> Unit, save: (BtRule) -> Unit) {
    var r by remember { mutableStateOf(start) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Règle") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(r.name, { r = r.copy(name = it) }, singleLine = true, label = { Text("Nom") })
                Text("Si…", Modifier.padding(top = 8.dp))
                OutlinedTextField(r.trackerContains, { r = r.copy(trackerContains = it) }, singleLine = true, label = { Text("Un tracker contient") })
                OutlinedTextField(r.nameContains, { r = r.copy(nameContains = it) }, singleLine = true, label = { Text("Le nom contient") })
                OutlinedTextField(r.tag, { r = r.copy(tag = it) }, singleLine = true, label = { Text("Étiquette") })
                OutlinedTextField(r.category, { r = r.copy(category = it) }, singleLine = true, label = { Text("Catégorie") })
                Text("Alors…", Modifier.padding(top = 8.dp))
                OutlinedTextField(r.setCategory, { r = r.copy(setCategory = it) }, singleLine = true, label = { Text("Mettre dans la catégorie") })
                OutlinedTextField(r.addTags.joinToString(", "), { t -> r = r.copy(addTags = t.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()) }, singleLine = true, label = { Text("Ajouter les étiquettes (virgules)") })
                FolderField(vm, "Dossier", r.folder, { r = r.copy(folder = it) }, emptyLabel = "Dossier habituel")
                OutlinedTextField(r.downloadLimitKib.toString(), { t -> r = r.copy(downloadLimitKib = t.filter(Char::isDigit).take(7).toIntOrNull() ?: 0) }, singleLine = true, label = { Text("Limite de réception (Kio/s, 0 = aucune)") })
                OutlinedTextField(r.uploadLimitKib.toString(), { t -> r = r.copy(uploadLimitKib = t.filter(Char::isDigit).take(7).toIntOrNull() ?: 0) }, singleLine = true, label = { Text("Limite d'envoi (Kio/s, 0 = aucune)") })
                OrgChoice("À la fin", listOf<EndAction?>(null) + EndAction.entries, r.endAction, { it?.label ?: "Réglage général" }) { r = r.copy(endAction = it) }
            }
        },
        confirmButton = { TextButton({ save(r) }) { Text("Enregistrer") } },
        dismissButton = { TextButton(close) { Text("Annuler") } },
    )
}

@Composable
internal fun PresetsPart(vm: MainViewModel, o: BtOrganizeSettings, set: ((BtOrganizeSettings) -> BtOrganizeSettings) -> Unit) {
    var editing by remember { mutableStateOf<Int?>(null) }
    Column {
        OrgTitle("Préréglages d'ajout (LC-13)")
        OrgNote("Proposés sur l'écran d'ajout d'un torrent : un appui remplit dossier, catégorie, étiquettes, limites et arrêt.")
        o.presets.forEachIndexed { i, p ->
            Row(Modifier.fillMaxWidth().clickable { editing = i }.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(p.name.ifBlank { "Préréglage ${i + 1}" }, Modifier.weight(1f))
                TextButton({ set { it.copy(presets = it.presets.filterIndexed { j, _ -> j != i }) } }) { Text("Supprimer") }
            }
        }
        TextButton({ editing = -1 }, Modifier.padding(start = 8.dp)) { Text("Ajouter un préréglage") }
    }
    editing?.let { i ->
        PresetDialog(vm, o.presets.getOrNull(i) ?: BtAddPreset(""), { editing = null }) { p ->
            set { it.copy(presets = if (i in it.presets.indices) it.presets.mapIndexed { j, x -> if (j == i) p else x } else it.presets + p) }
            editing = null
        }
    }
}

@Composable
private fun PresetDialog(vm: MainViewModel, start: BtAddPreset, close: () -> Unit, save: (BtAddPreset) -> Unit) {
    var p by remember { mutableStateOf(start) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Préréglage") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(p.name, { p = p.copy(name = it) }, singleLine = true, label = { Text("Nom") })
                FolderField(vm, "Dossier", p.folder, { p = p.copy(folder = it) }, emptyLabel = "Dossier habituel")
                OutlinedTextField(p.category, { p = p.copy(category = it) }, singleLine = true, label = { Text("Catégorie") })
                OutlinedTextField(p.tags.joinToString(", "), { t -> p = p.copy(tags = t.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()) }, singleLine = true, label = { Text("Étiquettes (virgules)") })
                OrgSwitch("Dans l'ordre", null, p.sequential) { p = p.copy(sequential = it) }
                OrgSwitch("Ajouter en pause", null, p.startPaused) { p = p.copy(startPaused = it) }
                OutlinedTextField(p.downloadLimitKib.toString(), { t -> p = p.copy(downloadLimitKib = t.filter(Char::isDigit).take(7).toIntOrNull() ?: 0) }, singleLine = true, label = { Text("Limite de réception (Kio/s, 0 = aucune)") })
                OutlinedTextField(p.uploadLimitKib.toString(), { t -> p = p.copy(uploadLimitKib = t.filter(Char::isDigit).take(7).toIntOrNull() ?: 0) }, singleLine = true, label = { Text("Limite d'envoi (Kio/s, 0 = aucune)") })
                OrgChoice("Arrêt automatique", listOf<StopCondition?>(null) + StopCondition.entries, p.stopCondition, { it?.label ?: "Réglage général" }) { p = p.copy(stopCondition = it) }
                OrgChoice("À la fin", listOf<EndAction?>(null) + EndAction.entries, p.endAction, { it?.label ?: "Réglage général" }) { p = p.copy(endAction = it) }
            }
        },
        confirmButton = { TextButton({ save(p) }, enabled = p.name.isNotBlank()) { Text("Enregistrer") } },
        dismissButton = { TextButton(close) { Text("Annuler") } },
    )
}
