package fr.lillite.partage.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.lillite.partage.FeedModel
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.core.feed.DecisionEntry
import fr.lillite.partage.core.feed.FeedItem
import fr.lillite.partage.core.feed.FeedNetwork
import fr.lillite.partage.core.feed.FluxRule
import fr.lillite.partage.core.feed.HdrWish
import fr.lillite.partage.core.feed.QualityProfile
import fr.lillite.partage.core.feed.QuotaPeriod
import fr.lillite.partage.core.feed.RuleAction
import fr.lillite.partage.core.feed.RuleDecision
import fr.lillite.partage.i18n.appText
import java.text.DateFormat
import java.util.Date

/*
 * Sub-tab « Règles » of the Flux (lot 3, FX-18 to FX-23): the rules of the Flux, the quality
 * profiles and the decision log. The rules of « Flux RSS et règles » (Flux, lot 3b OA) keep working beside them.
 */

private val RESOLUTIONS = listOf("2160p", "1080p", "720p", "576p", "480p")
private val SOURCES = listOf("Remux", "BluRay", "WEB-DL", "WEBRip", "WEB", "HDTV", "DVDRip", "DVD", "CAM")
private val CODECS = listOf("AV1", "x265", "x264", "XviD")
private val LANGUAGES = listOf("MULTi", "TRUEFRENCH", "VFF", "VFQ", "VFI", "FRENCH", "VOSTFR", "ENGLISH", "GERMAN", "SPANISH", "ITALIAN", "JAPANESE")
private const val GB = 1_000_000_000L

@Composable
internal fun FeedRulesTab(vm: MainViewModel, model: FeedModel, manageRss: () -> Unit) {
    val rules by model.rules.collectAsState()
    var page by remember { mutableStateOf<String?>(null) }
    val draft by model.ruleDraft.collectAsState()
    val shown = if (draft != null) "regle" else page.orEmpty()
    // OA-93: the list comes back where it was left
    KeptPages(shown, forget = { it.isNotEmpty() }) { now ->
        when (now) {
            "regle" -> draft?.let { r ->
                Column(Modifier.fillMaxSize()) {
                    FullPage(if (r.id == 0L) appText(R.string.flux_rss_nouvelle_regle) else appText(R.string.flux_regles_regle, r.name), { model.editRule(null) }) { RuleEditor(vm, model, r) }
                }
            }

            "journal" -> Column(Modifier.fillMaxSize()) { FullPage(appText(R.string.flux_regles_journal_decisions), { page = null }) { DecisionLog(model) } }

            "profils" -> Column(Modifier.fillMaxSize()) { FullPage(appText(R.string.flux_regles_profils_qualite), { page = null }) { Profiles(model) } }

            else -> RulesList(model, rules, manageRss) { page = it }
        }
    }
}

@Composable
private fun RulesList(model: FeedModel, rules: fr.lillite.partage.core.feed.RuleSettings, manageRss: () -> Unit, openPage: (String) -> Unit) {
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    appText(R.string.flux_regles_regle_regarde_tout),
                    style = MaterialTheme.typography.bodySmall,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ model.editRule(FluxRule(0, "")) }) { Icon(Icons.Default.Add, null); Text(appText(R.string.flux_regles_nouvelle_regle)) }
                    OutlinedButton({ openPage("profils") }) { Text(appText(R.string.flux_regles_profils_qualite)) }
                    OutlinedButton({ openPage("journal") }) { Text(appText(R.string.flux_regles_journal_decisions)) }
                    OutlinedButton(manageRss) { Text(appText(R.string.flux_regles_regles_flux_rss)) }
                }
                if (rules.rules.isEmpty()) Text(appText(R.string.flux_regles_aucune_regle_flux), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        items(rules.rules, key = { it.id }) { r ->
            Row(Modifier.fillMaxWidth().clickable { model.editRule(r) }.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(r.name.ifBlank { appText(R.string.flux_regles_sans_nom) }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(summary(r), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Switch(r.enabled, { model.setRuleEnabled(r.id, it) }, Modifier.named(r.name.ifBlank { appText(R.string.flux_regles_sans_nom) }))
                IconButton({ model.removeRule(r.id) }) { Icon(Icons.Default.Delete, appText(R.string.flux_regles_supprimer_regle)) }
            }
        }
    }
}

private fun summary(r: FluxRule): String = listOfNotNull(
    r.action.label,
    r.accept.takeIf { it.isNotBlank() }?.let { appText(R.string.flux_regles_mots, it) },
    r.resolutions.takeIf { it.isNotEmpty() }?.joinToString("/"),
    r.releaseSources.takeIf { it.isNotEmpty() }?.joinToString("/"),
    r.profile?.let { appText(R.string.flux_regles_profil, it) },
    if (r.quota > 0) "${r.quota} ${r.quotaPeriod.label}" else null,
    if (r.skipDuplicates) appText(R.string.flux_regles_sans_doublon) else null,
).joinToString(" · ")

private fun words(s: String): List<String> = s.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }

@Composable
private fun <T> Chips(title: String, all: List<T>, chosen: Set<T>, label: (T) -> String = { it.toString() }, change: (Set<T>) -> Unit) {
    Text(title, style = MaterialTheme.typography.labelMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        all.forEach { v -> FilterChip(v in chosen, { change(if (v in chosen) chosen - v else chosen + v) }, { Text(label(v)) }) }
    }
}

@Composable
private fun NumberField(label: String, value: String, change: (String) -> Unit, modifier: Modifier = Modifier) =
    OutlinedTextField(value, { v -> change(v.filter { it.isDigit() || it == '.' || it == ',' }.take(9)) }, modifier, singleLine = true, label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))

private fun gb(bytes: Long): String = if (bytes <= 0) "" else (bytes.toDouble() / GB).let { if (it % 1.0 == 0.0) it.toLong().toString() else "%.1f".format(it) }
private fun bytes(gb: String): Long = gb.replace(',', '.').toDoubleOrNull()?.let { (it * GB).toLong() } ?: 0

/** FX-18 to FX-22: every condition, the action, and the live preview (FX-21) under it. */
@Composable
private fun RuleEditor(vm: MainViewModel, model: FeedModel, start: FluxRule) {
    var r by remember(start) { mutableStateOf(start) }
    var reject by remember(start) { mutableStateOf(start.reject.joinToString(", ")) }
    var require by remember(start) { mutableStateOf(start.require.joinToString(", ")) }
    var groups by remember(start) { mutableStateOf(start.groups.joinToString(", ")) }
    var rejectGroups by remember(start) { mutableStateOf(start.rejectGroups.joinToString(", ")) }
    var minSize by remember(start) { mutableStateOf(gb(start.minSize)) }
    var maxSize by remember(start) { mutableStateOf(gb(start.maxSize)) }
    var preview by remember { mutableStateOf<List<Pair<FeedItem, RuleDecision>>?>(null) }
    val every by model.sources.collectAsState()
    // RS-148: a rule reads a file when it first comes, before later servers: the servers are filters of the list only
    val sources = remember(every) { every.filter { it.parent == null } }
    val categories by model.categories.collectAsState()
    val settings by model.rules.collectAsState()
    fun current() = r.copy(
        reject = words(reject), require = words(require), groups = words(groups).toSet(), rejectGroups = words(rejectGroups).toSet(),
        minSize = bytes(minSize), maxSize = bytes(maxSize),
    )
    val built = current()
    LaunchedEffect(built) { model.previewRule(built) { preview = it } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(r.name, { r = r.copy(name = it) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(appText(R.string.flux_regles_nom_regle)) })
        Text(appText(R.string.flux_regles_accepter), style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(r.accept, { r = r.copy(accept = it) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(appText(R.string.flux_regles_mots_titre)) },
            supportingText = { Text(appText(R.string.flux_regles_comme_recherche_flux)) })
        OutlinedTextField(require, { require = it }, Modifier.fillMaxWidth(), label = { Text(appText(R.string.flux_regles_exiger_tous_separes)) })
        OutlinedTextField(reject, { reject = it }, Modifier.fillMaxWidth(), label = { Text(appText(R.string.flux_regles_refuser_seul_suffit)) })
        Chips(appText(R.string.flux_regles_reseaux_aucun_choisi), FeedNetwork.entries, r.networks, { it.label }) { r = r.copy(networks = it) }
        if (sources.isNotEmpty()) Chips(appText(R.string.flux_regles_flux_aucun_choisi), sources.map { it.id }, r.sources, { id -> sources.firstOrNull { it.id == id }?.name ?: id }) { r = r.copy(sources = it) }
        if (categories.isNotEmpty()) Chips(appText(R.string.flux_regles_categories), categories, r.categories) { r = r.copy(categories = it) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberField(appText(R.string.flux_regles_taille_min), minSize, { minSize = it }, Modifier.weight(1f))
            NumberField(appText(R.string.flux_regles_taille_max), maxSize, { maxSize = it }, Modifier.weight(1f))
        }
        Chips(appText(R.string.flux_regles_resolution), RESOLUTIONS, r.resolutions) { r = r.copy(resolutions = it) }
        Chips(appText(R.string.flux_regles_source), SOURCES, r.releaseSources) { r = r.copy(releaseSources = it) }
        Chips(appText(R.string.flux_regles_codec), CODECS, r.codecs) { r = r.copy(codecs = it) }
        Text(appText(R.string.flux_regles_hdr), style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            HdrWish.entries.forEach { h -> FilterChip(r.hdr == h, { r = r.copy(hdr = h) }, { Text(h.label) }) }
        }
        Chips(appText(R.string.flux_regles_langue_moins), LANGUAGES, r.languages) { r = r.copy(languages = it) }
        OutlinedTextField(groups, { groups = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(appText(R.string.flux_regles_equipes_acceptees_seulement)) })
        OutlinedTextField(rejectGroups, { rejectGroups = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(appText(R.string.flux_regles_equipes_refusees_virgules)) })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberField(appText(R.string.flux_regles_annee_min), if (r.minYear > 0) r.minYear.toString() else "", { r = r.copy(minYear = it.toIntOrNull() ?: 0) }, Modifier.weight(1f))
            NumberField(appText(R.string.flux_regles_annee_max), if (r.maxYear > 0) r.maxYear.toString() else "", { r = r.copy(maxYear = it.toIntOrNull() ?: 0) }, Modifier.weight(1f))
            NumberField(appText(R.string.flux_regles_age_max), if (r.maxAgeHours > 0) r.maxAgeHours.toString() else "", { r = r.copy(maxAgeHours = it.toIntOrNull() ?: 0) }, Modifier.weight(1f))
        }

        HorizontalDivider()
        Text(appText(R.string.flux_regles_qualite_quotas_doublons), style = MaterialTheme.typography.titleSmall)
        Text(appText(R.string.flux_regles_profil_qualite), style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(r.profile == null, { r = r.copy(profile = null) }, { Text(appText(R.string.flux_regles_aucun)) })
            settings.profiles.forEach { p -> FilterChip(r.profile == p.name, { r = r.copy(profile = p.name) }, { Text(p.name) }) }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberField(appText(R.string.flux_regles_quota_sans_limite), if (r.quota > 0) r.quota.toString() else "", { r = r.copy(quota = it.toIntOrNull() ?: 0) }, Modifier.weight(1f))
            QuotaPeriod.entries.forEach { q -> FilterChip(r.quotaPeriod == q, { r = r.copy(quotaPeriod = q) }, { Text(q.label) }) }
        }
        Row(Modifier.switchRow(r.skipDuplicates) { r = r.copy(skipDuplicates = it) }, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(appText(R.string.flux_regles_pas_de_doublon))
                Text(appText(R.string.flux_regles_ne_reprend_pas_episode), style = MaterialTheme.typography.labelSmall)
            }
            Switch(r.skipDuplicates, null, RowControl)
        }

        HorizontalDivider()
        Text(appText(R.string.flux_regles_action), style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            RuleAction.entries.forEach { a -> FilterChip(r.action == a, { r = r.copy(action = a) }, { Text(a.label) }) }
        }
        if (r.action == RuleAction.DOWNLOAD || r.action == RuleAction.DOWNLOAD_PAUSED) {
            if (built.accept.isBlank() && built.require.isEmpty() && built.sources.isEmpty() && built.categories.isEmpty() &&
                built.groups.isEmpty() && built.resolutions.isEmpty() && built.profile == null
            ) Text(
                appText(R.string.flux_regles_sans_mots_flux),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary,
            )
            Text(
                appText(R.string.flux_regles_nouveautes_vues_dht),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FolderField(vm, appText(R.string.flux_rss_dossier), r.folder, { r = r.copy(folder = it) }, emptyLabel = appText(R.string.flux_rss_dossier_defaut), defaultPath = vm.defaultSavePath())
            OutlinedTextField(r.category, { r = r.copy(category = it) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(appText(R.string.flux_regles_categorie_torrent_facultatif)) })
        }
        Row(Modifier.switchRow(r.enabled) { r = r.copy(enabled = it) }, verticalAlignment = Alignment.CenterVertically) {
            Text(appText(R.string.flux_regles_regle_active), Modifier.weight(1f))
            Switch(r.enabled, null, RowControl)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ model.saveRule(current().copy(name = r.name.ifBlank { r.accept.ifBlank { appText(R.string.flux_rss_regle) } })); model.editRule(null) }) { Text(appText(R.string.flux_rss_enregistrer)) }
            OutlinedButton({ model.editRule(null) }) { Text(appText(R.string.flux_rss_annuler)) }
        }

        // FX-21: what it would do with what already arrived
        HorizontalDivider()
        val p = preview
        val taken = p?.count { it.second.take } ?: 0
        Text(
            if (p == null) appText(R.string.flux_regles_apercu_lecture) else appText(R.string.flux_regles_apercu_deja_arrive, taken, p.size - taken) + if (p.size >= 200) appText(R.string.flux_regles_premiers) else "",
            style = MaterialTheme.typography.titleSmall,
        )
        p?.take(100)?.forEach { (item, d) ->
            Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                Text(item.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                Text(
                    (if (d.take) appText(R.string.flux_regles_pris) else if (d.waitUntil > 0) appText(R.string.flux_regles_attente) else appText(R.string.flux_regles_refuse)) + d.reasons.joinToString(" ; "),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (d.take) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** FX-19: reusable quality profiles. */
@Composable
private fun Profiles(model: FeedModel) {
    val settings by model.rules.collectAsState()
    var editing by remember { mutableStateOf<QualityProfile?>(null) }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    appText(R.string.flux_regles_profil_dit_quelles),
                    style = MaterialTheme.typography.bodySmall,
                )
                Button({ editing = QualityProfile("") }) { Icon(Icons.Default.Add, null); Text(appText(R.string.flux_regles_nouveau_profil)) }
            }
        }
        itemsByKey(settings.profiles, key = { it.name }) { p ->
            Row(Modifier.fillMaxWidth().clickable { editing = p }.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(p.name)
                    Text(
                        listOfNotNull(
                            p.resolutions.joinToString(" > ").ifEmpty { appText(R.string.flux_regles_toutes_resolutions) },
                            p.sources.takeIf { it.isNotEmpty() }?.joinToString(" > "),
                            p.cutoff?.let { appText(R.string.flux_regles_plafond, it) } ?: appText(R.string.flux_regles_sans_mise_niveau),
                            if (p.properRepack) appText(R.string.flux_regles_proper_repack) else null,
                            if (p.waitHours > 0) appText(R.string.flux_regles_attente2, p.waitHours) else null,
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                IconButton({ model.removeProfile(p.name) }) { Icon(Icons.Default.Delete, appText(R.string.flux_regles_supprimer_profil)) }
            }
        }
    }
    editing?.let { start -> ProfileDialog(start, { model.saveProfile(it); editing = null }) { editing = null } }
}

@Composable
private fun ProfileDialog(start: QualityProfile, save: (QualityProfile) -> Unit, close: () -> Unit) {
    var p by remember(start) { mutableStateOf(start) }
    fun <T> moved(list: List<T>, i: Int, by: Int): List<T> = list.toMutableList().apply { val to = i + by; if (to in indices) add(to, removeAt(i)) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(if (start.name.isEmpty()) appText(R.string.flux_regles_nouveau_profil2) else appText(R.string.flux_regles_profil2, start.name)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(p.name, { p = p.copy(name = it) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(appText(R.string.flux_rss_nom)) }, enabled = start.name.isEmpty())
                Text(appText(R.string.flux_regles_resolutions_voulues_meilleure), style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    RESOLUTIONS.forEach { v -> FilterChip(v in p.resolutions, { p = p.copy(resolutions = if (v in p.resolutions) p.resolutions - v else (p.resolutions + v).sortedBy { RESOLUTIONS.indexOf(it) }) }, { Text(v) }) }
                }
                Text(appText(R.string.flux_regles_sources_voulues_meilleure), style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SOURCES.forEach { v -> FilterChip(v in p.sources, { p = p.copy(sources = if (v in p.sources) p.sources - v else p.sources + v) }, { Text(v) }) }
                }
                p.sources.forEachIndexed { i, s ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${i + 1}. $s", Modifier.weight(1f))
                        IconButton({ p = p.copy(sources = moved(p.sources, i, -1)) }, enabled = i > 0) { Icon(Icons.Default.KeyboardArrowUp, appText(R.string.flux_regles_monter)) }
                        IconButton({ p = p.copy(sources = moved(p.sources, i, 1)) }, enabled = i < p.sources.size - 1) { Icon(Icons.Default.KeyboardArrowDown, appText(R.string.flux_regles_descendre)) }
                    }
                }
                Text(appText(R.string.flux_regles_plafond_mise_niveau), style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(p.cutoff == null, { p = p.copy(cutoff = null) }, { Text(appText(R.string.flux_regles_garder_premiere)) })
                    p.resolutions.forEach { v -> FilterChip(p.cutoff == v, { p = p.copy(cutoff = v) }, { Text(v) }) }
                }
                Row(Modifier.switchRow(p.properRepack) { p = p.copy(properRepack = it) }, verticalAlignment = Alignment.CenterVertically) {
                    Text(appText(R.string.flux_regles_remplacer_proper_repack), Modifier.weight(1f))
                    Switch(p.properRepack, null, RowControl)
                }
                OutlinedTextField(if (p.waitHours > 0) p.waitHours.toString() else "", { v -> p = p.copy(waitHours = v.filter { it.isDigit() }.take(3).toIntOrNull() ?: 0) },
                    Modifier.fillMaxWidth(), singleLine = true, label = { Text(appText(R.string.flux_regles_attendre_meilleure_version)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            }
        },
        confirmButton = { TextButton({ save(p.copy(name = p.name.trim())) }, enabled = p.name.isNotBlank()) { Text(appText(R.string.flux_rss_enregistrer)) } },
        dismissButton = { TextButton(close) { Text(appText(R.string.flux_rss_annuler)) } },
    )
}

/** FX-23: every decision, newest first, with its reasons. */
@Composable
private fun DecisionLog(model: FeedModel) {
    val journal by model.journal.collectAsState()
    val rules by model.rules.collectAsState()
    var rule by remember { mutableStateOf<Long?>(null) }
    var onlyTaken by remember { mutableStateOf(false) }
    val shown = journal.filter { (rule == null || it.ruleId == rule) && (!onlyTaken || it.taken) }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(rule == null, { rule = null }, { Text(appText(R.string.flux_regles_toutes_regles)) })
                    rules.rules.forEach { r -> FilterChip(rule == r.id, { rule = r.id }, { Text(r.name) }) }
                    FilterChip(onlyTaken, { onlyTaken = !onlyTaken }, { Text(appText(R.string.flux_regles_pris_seulement)) })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(appText(R.string.flux_regles_decision_dernieres_gardees, shown.size), Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
                    TextButton({ model.clearJournal() }) { Text(appText(R.string.flux_regles_effacer_journal), color = MaterialTheme.colorScheme.error) }
                }
            }
        }
        items(shown.take(500)) { e -> DecisionRow(e) }
    }
}

@Composable
private fun DecisionRow(e: DecisionEntry) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(
            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(e.at)) + " · " + e.ruleName + " · " +
                when { e.taken -> e.action?.label ?: appText(R.string.flux_regles_pris2); e.waiting -> appText(R.string.flux_regles_attente_meilleure_version); else -> appText(R.string.flux_regles_refuse2) },
            style = MaterialTheme.typography.labelSmall,
            color = if (e.taken) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(e.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        Text(e.reasons.joinToString(" ; "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
