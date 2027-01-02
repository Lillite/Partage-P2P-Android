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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.BtAddPreset
import fr.lillite.partage.bittorrent.BtOrganizeSettings
import fr.lillite.partage.bittorrent.BtRule
import fr.lillite.partage.bittorrent.EndAction
import fr.lillite.partage.bittorrent.StopCondition
import fr.lillite.partage.i18n.appText

/* Categories, rules and presets of the « Organisation » page (LC-3, LC-9, LC-13). */

/** A chosen folder with a « Retirer » button beside it. */
@Composable
internal fun RemovableFolder(vm: MainViewModel, label: String, path: String, onChange: (String) -> Unit, onRemove: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        FolderField(vm, label, path, onChange, Modifier.weight(1f))
        TextButton(onRemove) { Text(appText(R.string.ui_searchextras_retirer)) }
    }
}

@Composable
internal fun CategoriesPart(vm: MainViewModel, o: BtOrganizeSettings, set: ((BtOrganizeSettings) -> BtOrganizeSettings) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    Column(Modifier.padding(horizontal = 16.dp)) {
        OrgTitle(appText(R.string.ui_organizelists_dossiers_categories))
        OrgNote(appText(R.string.ui_organizelists_torrent_categorie_telecharge))
        o.categoryFolders.toSortedMap().forEach { (cat, path) ->
            RemovableFolder(vm, cat, path, { v -> set { it.copy(categoryFolders = it.categoryFolders + (cat to v)) } }) {
                set { it.copy(categoryFolders = it.categoryFolders - cat) }
            }
        }
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(appText(R.string.ui_organizelists_nouvelle_categorie)) })
        if (name.isNotBlank()) FolderField(vm, appText(R.string.ui_organizelists_dossier, name.trim()), "", { v ->
            if (v.isNotBlank()) { set { it.copy(categoryFolders = it.categoryFolders + (name.trim() to v)) }; name = "" }
        })
        OrgSwitch(appText(R.string.ui_organizelists_changer_categorie_deplace), null, o.moveOnCategoryChange) { v -> set { it.copy(moveOnCategoryChange = v) } }
    }
}

@Composable
internal fun RulesPart(vm: MainViewModel, o: BtOrganizeSettings, set: ((BtOrganizeSettings) -> BtOrganizeSettings) -> Unit) {
    var editing by remember { mutableStateOf<Int?>(null) }
    Column {
        OrgTitle(appText(R.string.ui_organizelists_regles_ajout))
        OrgNote(appText(R.string.ui_organizelists_appliquees_chaque_ajout))
        o.rules.forEachIndexed { i, r ->
            OrgSwitch(r.name.ifBlank { appText(R.string.ui_organizelists_regle, i + 1) }, ruleSummary(r), r.enabled) { v -> set { it.copy(rules = it.rules.mapIndexed { j, x -> if (j == i) x.copy(enabled = v) else x }) } }
            Row(Modifier.padding(start = 16.dp)) {
                TextButton({ editing = i }) { Text(appText(R.string.ui_organizelists_modifier)) }
                TextButton({ set { it.copy(rules = it.rules.filterIndexed { j, _ -> j != i }) } }) { Text(appText(R.string.ui_organizelists_supprimer)) }
            }
        }
        TextButton({ editing = -1 }, Modifier.padding(start = 8.dp)) { Text(appText(R.string.ui_organizelists_ajouter_regle)) }
    }
    editing?.let { i ->
        RuleDialog(vm, o.rules.getOrNull(i) ?: BtRule(""), { editing = null }) { r ->
            set { it.copy(rules = if (i in it.rules.indices) it.rules.mapIndexed { j, x -> if (j == i) r else x } else it.rules + r) }
            editing = null
        }
    }
}

private fun ruleSummary(r: BtRule): String = buildList {
    if (r.trackerContains.isNotBlank()) add(appText(R.string.ui_organizelists_tracker, r.trackerContains))
    if (r.nameContains.isNotBlank()) add(appText(R.string.ui_organizelists_nom, r.nameContains))
    if (r.tag.isNotBlank()) add(appText(R.string.ui_organizelists_etiquette, r.tag))
    if (r.category.isNotBlank()) add(appText(R.string.ui_organizelists_categorie, r.category))
}.joinToString(", ").ifBlank { appText(R.string.ui_organizelists_aucune_condition_jamais) }

@Composable
private fun RuleDialog(vm: MainViewModel, start: BtRule, close: () -> Unit, save: (BtRule) -> Unit) {
    var r by remember { mutableStateOf(start) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(appText(R.string.ui_organizelists_regle2)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(r.name, { r = r.copy(name = it) }, singleLine = true, label = { Text(appText(R.string.ui_organizelists_nom2)) })
                Text(appText(R.string.ui_organizelists_si), Modifier.padding(top = 8.dp))
                OutlinedTextField(r.trackerContains, { r = r.copy(trackerContains = it) }, singleLine = true, label = { Text(appText(R.string.ui_organizelists_tracker_contient)) })
                OutlinedTextField(r.nameContains, { r = r.copy(nameContains = it) }, singleLine = true, label = { Text(appText(R.string.ui_organizelists_nom_contient)) })
                OutlinedTextField(r.tag, { r = r.copy(tag = it) }, singleLine = true, label = { Text(appText(R.string.ui_organizelists_etiquette2)) })
                OutlinedTextField(r.category, { r = r.copy(category = it) }, singleLine = true, label = { Text(appText(R.string.ui_help_categorie)) })
                Text(appText(R.string.ui_organizelists_alors), Modifier.padding(top = 8.dp))
                OutlinedTextField(r.setCategory, { r = r.copy(setCategory = it) }, singleLine = true, label = { Text(appText(R.string.ui_organizelists_mettre_categorie)) })
                OutlinedTextField(r.addTags.joinToString(", "), { t -> r = r.copy(addTags = t.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()) }, singleLine = true,
                    label = { Text(appText(R.string.ui_organizelists_ajouter_etiquettes_virgules)) },
                )
                FolderField(vm, appText(R.string.ui_organizelists_dossier2), r.folder, { r = r.copy(folder = it) }, emptyLabel = appText(R.string.ui_organizelists_dossier_habituel))
                OutlinedTextField(r.downloadLimitKib.toString(), { t -> r = r.copy(downloadLimitKib = t.filter(Char::isDigit).take(7).toIntOrNull() ?: 0) }, singleLine = true, label = { Text(appText(R.string.ui_organizelists_limite_reception_kio)) })
                OutlinedTextField(r.uploadLimitKib.toString(), { t -> r = r.copy(uploadLimitKib = t.filter(Char::isDigit).take(7).toIntOrNull() ?: 0) }, singleLine = true, label = { Text(appText(R.string.ui_organizelists_limite_envoi_kio)) })
                OrgChoice(appText(R.string.ui_organizelists_fin), listOf<EndAction?>(null) + EndAction.entries, r.endAction, { it?.label ?: appText(R.string.ui_organizelists_reglage_general) }) { r = r.copy(endAction = it) }
            }
        },
        confirmButton = { TextButton({ save(r) }) { Text(appText(R.string.ui_searchextras_enregistrer)) } },
        dismissButton = { TextButton(close) { Text(appText(R.string.ui_searchextras_annuler)) } },
    )
}

@Composable
internal fun PresetsPart(vm: MainViewModel, o: BtOrganizeSettings, set: ((BtOrganizeSettings) -> BtOrganizeSettings) -> Unit) {
    var editing by remember { mutableStateOf<Int?>(null) }
    Column {
        OrgTitle(appText(R.string.ui_organizelists_prereglages_ajout))
        OrgNote(appText(R.string.ui_organizelists_proposes_ecran_ajout))
        o.presets.forEachIndexed { i, p ->
            Row(Modifier.fillMaxWidth().clickable { editing = i }.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(p.name.ifBlank { appText(R.string.ui_organizelists_prereglage, i + 1) }, Modifier.weight(1f))
                TextButton({ set { it.copy(presets = it.presets.filterIndexed { j, _ -> j != i }) } }) { Text(appText(R.string.ui_organizelists_supprimer)) }
            }
        }
        TextButton({ editing = -1 }, Modifier.padding(start = 8.dp)) { Text(appText(R.string.ui_organizelists_ajouter_prereglage)) }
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
        title = { Text(appText(R.string.ui_organizelists_prereglage2)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(p.name, { p = p.copy(name = it) }, singleLine = true, label = { Text(appText(R.string.ui_organizelists_nom2)) })
                FolderField(vm, appText(R.string.ui_organizelists_dossier2), p.folder, { p = p.copy(folder = it) }, emptyLabel = appText(R.string.ui_organizelists_dossier_habituel))
                OutlinedTextField(p.category, { p = p.copy(category = it) }, singleLine = true, label = { Text(appText(R.string.ui_help_categorie)) })
                OutlinedTextField(p.tags.joinToString(", "), { t -> p = p.copy(tags = t.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()) }, singleLine = true, label = { Text(appText(R.string.ui_organizelists_etiquettes_virgules)) })
                OrgSwitch(appText(R.string.ui_organizelists_ordre), null, p.sequential) { p = p.copy(sequential = it) }
                OrgSwitch(appText(R.string.ui_organizelists_ajouter_pause), null, p.startPaused) { p = p.copy(startPaused = it) }
                OutlinedTextField(p.downloadLimitKib.toString(), { t -> p = p.copy(downloadLimitKib = t.filter(Char::isDigit).take(7).toIntOrNull() ?: 0) }, singleLine = true, label = { Text(appText(R.string.ui_organizelists_limite_reception_kio)) })
                OutlinedTextField(p.uploadLimitKib.toString(), { t -> p = p.copy(uploadLimitKib = t.filter(Char::isDigit).take(7).toIntOrNull() ?: 0) }, singleLine = true, label = { Text(appText(R.string.ui_organizelists_limite_envoi_kio)) })
                val general = appText(R.string.ui_organizelists_reglage_general)
                OrgChoice(appText(R.string.ui_organizelists_arret_automatique), listOf<StopCondition?>(null) + StopCondition.entries, p.stopCondition, { it?.label ?: general }) { p = p.copy(stopCondition = it) }
                OrgChoice(appText(R.string.ui_organizelists_fin), listOf<EndAction?>(null) + EndAction.entries, p.endAction, { it?.label ?: appText(R.string.ui_organizelists_reglage_general) }) { p = p.copy(endAction = it) }
            }
        },
        confirmButton = { TextButton({ save(p) }, enabled = p.name.isNotBlank()) { Text(appText(R.string.ui_searchextras_enregistrer)) } },
        dismissButton = { TextButton(close) { Text(appText(R.string.ui_searchextras_annuler)) } },
    )
}
