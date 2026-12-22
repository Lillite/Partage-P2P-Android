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
import fr.lillite.partage.core.feed.DecisionEntry
import fr.lillite.partage.core.feed.FeedItem
import fr.lillite.partage.core.feed.FeedNetwork
import fr.lillite.partage.core.feed.FluxRule
import fr.lillite.partage.core.feed.HdrWish
import fr.lillite.partage.core.feed.QualityProfile
import fr.lillite.partage.core.feed.QuotaPeriod
import fr.lillite.partage.core.feed.RuleAction
import fr.lillite.partage.core.feed.RuleDecision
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
    draft?.let { r ->
        Column(Modifier.fillMaxSize()) { FullPage(if (r.id == 0L) "Nouvelle règle" else "Règle « ${r.name} »", { model.editRule(null) }) { RuleEditor(vm, model, r) } }
        return
    }
    when (page) {
        "journal" -> { Column(Modifier.fillMaxSize()) { FullPage("Journal des décisions", { page = null }) { DecisionLog(model) } }; return }
        "profils" -> { Column(Modifier.fillMaxSize()) { FullPage("Profils de qualité", { page = null }) { Profiles(model) } }; return }
    }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Une règle regarde tout ce que tes flux apportent et décide seule : télécharger, télécharger en pause, te prévenir ou mettre en favori. Un flux privé ne télécharge jamais tout seul, sauf si tu l'as permis pour ce flux : la règle te prévient alors seulement.",
                    style = MaterialTheme.typography.bodySmall,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ model.editRule(FluxRule(0, "")) }) { Icon(Icons.Default.Add, null); Text(" Nouvelle règle") }
                    OutlinedButton({ page = "profils" }) { Text("Profils de qualité") }
                    OutlinedButton({ page = "journal" }) { Text("Journal des décisions") }
                    OutlinedButton(manageRss) { Text("Règles des flux RSS") }
                }
                if (rules.rules.isEmpty()) Text("Aucune règle du Flux pour l'instant.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        items(rules.rules, key = { it.id }) { r ->
            Row(Modifier.fillMaxWidth().clickable { model.editRule(r) }.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(r.name.ifBlank { "Sans nom" }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(summary(r), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Switch(r.enabled, { model.setRuleEnabled(r.id, it) })
                IconButton({ model.removeRule(r.id) }) { Icon(Icons.Default.Delete, "Supprimer la règle") }
            }
        }
    }
}

private fun summary(r: FluxRule): String = listOfNotNull(
    r.action.label,
    r.accept.takeIf { it.isNotBlank() }?.let { "mots : $it" },
    r.resolutions.takeIf { it.isNotEmpty() }?.joinToString("/"),
    r.releaseSources.takeIf { it.isNotEmpty() }?.joinToString("/"),
    r.profile?.let { "profil $it" },
    if (r.quota > 0) "${r.quota} ${r.quotaPeriod.label}" else null,
    if (r.skipDuplicates) "sans doublon" else null,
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
    val sources by model.sources.collectAsState()
    val categories by model.categories.collectAsState()
    val settings by model.rules.collectAsState()
    fun current() = r.copy(
        reject = words(reject), require = words(require), groups = words(groups).toSet(), rejectGroups = words(rejectGroups).toSet(),
        minSize = bytes(minSize), maxSize = bytes(maxSize),
    )
    val built = current()
    LaunchedEffect(built) { model.previewRule(built) { preview = it } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(r.name, { r = r.copy(name = it) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Nom de la règle") })
        Text("Accepter", style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(r.accept, { r = r.copy(accept = it) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Mots du titre") },
            supportingText = { Text("Comme la recherche du Flux : \"expression\", -mot exclu, joker * ou ?. Vide : tout ce qui arrive.") })
        OutlinedTextField(require, { require = it }, Modifier.fillMaxWidth(), label = { Text("Exiger (tous, séparés par des virgules)") })
        OutlinedTextField(reject, { reject = it }, Modifier.fillMaxWidth(), label = { Text("Refuser (un seul suffit, séparés par des virgules)") })
        Chips("Réseaux (aucun choisi : tous)", FeedNetwork.entries, r.networks, { it.label }) { r = r.copy(networks = it) }
        if (sources.isNotEmpty()) Chips("Flux (aucun choisi : tous)", sources.map { it.id }, r.sources, { id -> sources.firstOrNull { it.id == id }?.name ?: id }) { r = r.copy(sources = it) }
        if (categories.isNotEmpty()) Chips("Catégories", categories, r.categories) { r = r.copy(categories = it) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberField("Taille min (Go)", minSize, { minSize = it }, Modifier.weight(1f))
            NumberField("Taille max (Go)", maxSize, { maxSize = it }, Modifier.weight(1f))
        }
        Chips("Résolution", RESOLUTIONS, r.resolutions) { r = r.copy(resolutions = it) }
        Chips("Source", SOURCES, r.releaseSources) { r = r.copy(releaseSources = it) }
        Chips("Codec", CODECS, r.codecs) { r = r.copy(codecs = it) }
        Text("HDR", style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            HdrWish.entries.forEach { h -> FilterChip(r.hdr == h, { r = r.copy(hdr = h) }, { Text(h.label) }) }
        }
        Chips("Langue (au moins une)", LANGUAGES, r.languages) { r = r.copy(languages = it) }
        OutlinedTextField(groups, { groups = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Équipes acceptées seulement (virgules)") })
        OutlinedTextField(rejectGroups, { rejectGroups = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Équipes refusées (virgules)") })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberField("Année min", if (r.minYear > 0) r.minYear.toString() else "", { r = r.copy(minYear = it.toIntOrNull() ?: 0) }, Modifier.weight(1f))
            NumberField("Année max", if (r.maxYear > 0) r.maxYear.toString() else "", { r = r.copy(maxYear = it.toIntOrNull() ?: 0) }, Modifier.weight(1f))
            NumberField("Âge max (h)", if (r.maxAgeHours > 0) r.maxAgeHours.toString() else "", { r = r.copy(maxAgeHours = it.toIntOrNull() ?: 0) }, Modifier.weight(1f))
        }

        HorizontalDivider()
        Text("Qualité, quotas et doublons", style = MaterialTheme.typography.titleSmall)
        Text("Profil de qualité", style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(r.profile == null, { r = r.copy(profile = null) }, { Text("Aucun") })
            settings.profiles.forEach { p -> FilterChip(r.profile == p.name, { r = r.copy(profile = p.name) }, { Text(p.name) }) }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberField("Quota (0 : sans limite)", if (r.quota > 0) r.quota.toString() else "", { r = r.copy(quota = it.toIntOrNull() ?: 0) }, Modifier.weight(1f))
            QuotaPeriod.entries.forEach { q -> FilterChip(r.quotaPeriod == q, { r = r.copy(quotaPeriod = q) }, { Text(q.label) }) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Pas de doublon")
                Text("Ne reprend pas un épisode ou un film déjà pris, téléchargé ou en cours, même sur un autre réseau.", style = MaterialTheme.typography.labelSmall)
            }
            Switch(r.skipDuplicates, { r = r.copy(skipDuplicates = it) })
        }

        HorizontalDivider()
        Text("Action", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            RuleAction.entries.forEach { a -> FilterChip(r.action == a, { r = r.copy(action = a) }, { Text(a.label) }) }
        }
        if (r.action == RuleAction.DOWNLOAD || r.action == RuleAction.DOWNLOAD_PAUSED) {
            if (built.accept.isBlank() && built.require.isEmpty() && built.sources.isEmpty() && built.categories.isEmpty() &&
                built.groups.isEmpty() && built.resolutions.isEmpty() && built.profile == null
            ) Text(
                "Sans mots, flux, catégorie, équipe, résolution ni profil, cette règle prendrait tout : elle te préviendra seulement, rien ne se téléchargera.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary,
            )
            Text(
                "Les nouveautés vues par la DHT et Kad, et les flux privés non autorisés, ne se téléchargent jamais seuls : tu es prévenu à la place.",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FolderField(vm, "Dossier", r.folder, { r = r.copy(folder = it) }, emptyLabel = "Dossier par défaut", defaultPath = vm.defaultSavePath())
            OutlinedTextField(r.category, { r = r.copy(category = it) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Catégorie du torrent (facultatif)") })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Règle active", Modifier.weight(1f))
            Switch(r.enabled, { r = r.copy(enabled = it) })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ model.saveRule(current().copy(name = r.name.ifBlank { r.accept.ifBlank { "Règle" } })); model.editRule(null) }) { Text("Enregistrer") }
            OutlinedButton({ model.editRule(null) }) { Text("Annuler") }
        }

        // FX-21: what it would do with what already arrived
        HorizontalDivider()
        val p = preview
        val taken = p?.count { it.second.take } ?: 0
        Text(
            if (p == null) "Aperçu : lecture…" else "Aperçu sur ce qui est déjà arrivé : $taken pris, ${p.size - taken} refusé(s)" + if (p.size >= 200) " (200 premiers)" else "",
            style = MaterialTheme.typography.titleSmall,
        )
        p?.take(100)?.forEach { (item, d) ->
            Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                Text(item.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                Text(
                    (if (d.take) "Pris : " else if (d.waitUntil > 0) "En attente : " else "Refusé : ") + d.reasons.joinToString(" ; "),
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
                    "Un profil dit quelles qualités prendre, de la meilleure à la moins bonne. La règle remplace une version déjà prise par une meilleure tant que le plafond n'est pas atteint, remplace par une PROPER ou une REPACK de même qualité, et peut attendre quelques heures pour prendre la meilleure version arrivée.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Button({ editing = QualityProfile("") }) { Icon(Icons.Default.Add, null); Text(" Nouveau profil") }
            }
        }
        items(settings.profiles, key = { it.name }) { p ->
            Row(Modifier.fillMaxWidth().clickable { editing = p }.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(p.name)
                    Text(
                        listOfNotNull(
                            p.resolutions.joinToString(" > ").ifEmpty { "toutes résolutions" },
                            p.sources.takeIf { it.isNotEmpty() }?.joinToString(" > "),
                            p.cutoff?.let { "plafond $it" } ?: "sans mise à niveau",
                            if (p.properRepack) "PROPER/REPACK" else null,
                            if (p.waitHours > 0) "attente ${p.waitHours} h" else null,
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                IconButton({ model.removeProfile(p.name) }) { Icon(Icons.Default.Delete, "Supprimer le profil") }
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
        title = { Text(if (start.name.isEmpty()) "Nouveau profil" else "Profil « ${start.name} »") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(p.name, { p = p.copy(name = it) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Nom") }, enabled = start.name.isEmpty())
                Text("Résolutions voulues, la meilleure en haut", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    RESOLUTIONS.forEach { v -> FilterChip(v in p.resolutions, { p = p.copy(resolutions = if (v in p.resolutions) p.resolutions - v else (p.resolutions + v).sortedBy { RESOLUTIONS.indexOf(it) }) }, { Text(v) }) }
                }
                Text("Sources voulues, la meilleure en haut (aucune : toutes)", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SOURCES.forEach { v -> FilterChip(v in p.sources, { p = p.copy(sources = if (v in p.sources) p.sources - v else p.sources + v) }, { Text(v) }) }
                }
                p.sources.forEachIndexed { i, s ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${i + 1}. $s", Modifier.weight(1f))
                        IconButton({ p = p.copy(sources = moved(p.sources, i, -1)) }, enabled = i > 0) { Icon(Icons.Default.KeyboardArrowUp, "Monter") }
                        IconButton({ p = p.copy(sources = moved(p.sources, i, 1)) }, enabled = i < p.sources.size - 1) { Icon(Icons.Default.KeyboardArrowDown, "Descendre") }
                    }
                }
                Text("Plafond de mise à niveau", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(p.cutoff == null, { p = p.copy(cutoff = null) }, { Text("Garder la première") })
                    p.resolutions.forEach { v -> FilterChip(p.cutoff == v, { p = p.copy(cutoff = v) }, { Text(v) }) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Remplacer par PROPER / REPACK", Modifier.weight(1f))
                    Switch(p.properRepack, { p = p.copy(properRepack = it) })
                }
                OutlinedTextField(if (p.waitHours > 0) p.waitHours.toString() else "", { v -> p = p.copy(waitHours = v.filter { it.isDigit() }.take(3).toIntOrNull() ?: 0) },
                    Modifier.fillMaxWidth(), singleLine = true, label = { Text("Attendre une meilleure version (heures, 0 : non)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            }
        },
        confirmButton = { TextButton({ save(p.copy(name = p.name.trim())) }, enabled = p.name.isNotBlank()) { Text("Enregistrer") } },
        dismissButton = { TextButton(close) { Text("Annuler") } },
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
                    FilterChip(rule == null, { rule = null }, { Text("Toutes les règles") })
                    rules.rules.forEach { r -> FilterChip(rule == r.id, { rule = r.id }, { Text(r.name) }) }
                    FilterChip(onlyTaken, { onlyTaken = !onlyTaken }, { Text("Pris seulement") })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${shown.size} décision(s), les 5 000 dernières gardées", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
                    TextButton({ model.clearJournal() }) { Text("Effacer le journal", color = MaterialTheme.colorScheme.error) }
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
                when { e.taken -> e.action?.label ?: "Pris"; e.waiting -> "En attente d'une meilleure version"; else -> "Refusé" },
            style = MaterialTheme.typography.labelSmall,
            color = if (e.taken) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(e.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        Text(e.reasons.joinToString(" ; "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
