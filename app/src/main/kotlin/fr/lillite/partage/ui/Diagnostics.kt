@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.core.Journal
import fr.lillite.partage.i18n.appText
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What each anomaly means, in simple words, and what the user can do (JR-46). */
private fun advice(kind: String): String = when (kind) {
    "débit nul" -> appText(R.string.diag_diagnostics_sources_sont_connectees)
    "état figé" -> appText(R.string.diag_diagnostics_transfert_reste_bloque)
    "boucle de reconnexion" -> appText(R.string.diag_diagnostics_appli_reconnecte_sans)
    "erreurs répétées" -> appText(R.string.diag_diagnostics_meme_erreur_revient)
    "parties corrompues" -> appText(R.string.diag_diagnostics_morceaux_recus_sont)
    "DHT vide", "Kad vide" -> appText(R.string.diag_diagnostics_appli_trouve_personne)
    "VPN coupé" -> appText(R.string.diag_diagnostics_ton_vpn_arrete)
    "file disque saturée", "erreurs disque", "espace qui baisse vite" -> appText(R.string.diag_diagnostics_stockage_suit_remplit)
    "téléphone chaud" -> appText(R.string.diag_diagnostics_telephone_chauffe_android)
    "mémoire qui monte", "mémoire presque pleine" -> appText(R.string.diag_diagnostics_appli_utilise_plus)
    "écran figé" -> appText(R.string.diag_diagnostics_ecran_repondu_pendant)
    "lenteur", "démarrage lent" -> appText(R.string.diag_diagnostics_operation_pris_beaucoup)
    "arrière-plan restreint" -> appText(R.string.diag_diagnostics_android_empeche_appli)
    "service sans transfert" -> appText(R.string.diag_diagnostics_reseaux_tournent_sans)
    else -> appText(R.string.diag_diagnostics_comportement_inhabituel_note)
}

/** Lot L3: the names of the anomalies in the app's language; an anomaly keeps its French name (journal, [advice]). */
private val KIND_LABELS: Map<String, Int> = mapOf(
    "débit nul" to R.string.diag_anomalie_debit_nul,
    "état figé" to R.string.diag_anomalie_etat_fige,
    "boucle de reconnexion" to R.string.diag_anomalie_boucle_reconnexion,
    "erreurs répétées" to R.string.diag_anomalie_erreurs_repetees,
    "parties corrompues" to R.string.diag_anomalie_parties_corrompues,
    "DHT vide" to R.string.diag_anomalie_dht_vide,
    "Kad vide" to R.string.diag_anomalie_kad_vide,
    "VPN coupé" to R.string.diag_anomalie_vpn_coupe,
    "file disque saturée" to R.string.diag_anomalie_file_disque,
    "erreurs disque" to R.string.diag_anomalie_erreurs_disque,
    "espace qui baisse vite" to R.string.diag_anomalie_espace_baisse,
    "téléphone chaud" to R.string.diag_anomalie_telephone_chaud,
    "mémoire qui monte" to R.string.diag_anomalie_memoire_monte,
    "mémoire presque pleine" to R.string.diag_anomalie_memoire_pleine,
    "écran figé" to R.string.diag_anomalie_ecran_fige,
    "lenteur" to R.string.diag_anomalie_lenteur,
    "démarrage lent" to R.string.diag_anomalie_demarrage_lent,
    "arrière-plan restreint" to R.string.diag_anomalie_arriere_plan,
    "service sans transfert" to R.string.diag_anomalie_service_sans_transfert,
    "arrêt par le téléphone" to R.string.diag_anomalie_arret_telephone,
    "réglages non enregistrés" to R.string.diag_anomalie_reglages_non_enregistres,
    "secret illisible" to R.string.diag_anomalie_secret_illisible,
    "secret non scellé" to R.string.diag_anomalie_secret_non_scelle,
)

private fun kindLabel(kind: String): String = KIND_LABELS[kind]?.let { appText(it) } ?: kind

/**
 * Recent anomalies, explained, with hourly counters and measured durations (JR-45, 46), as the
 * part « Santé de l'appli » of « Journal, plantages et rapports » (JD-24): three items, the
 * anomalies between the first and the last.
 */
fun LazyListScope.healthContent(anomalies: List<Journal.Anomaly>, report: () -> Unit) {
    item(key = "health-top") {
        Column(Modifier.padding(16.dp)) {
            Text(
                appText(R.string.diag_diagnostics_appli_surveille_seule),
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(report) { Text(appText(R.string.diag_diagnostichub_signaler_bug)) }
                TextButton({ Journal.clearAnomalies() }, enabled = anomalies.isNotEmpty()) { Text(appText(R.string.diag_diagnostics_tout_effacer)) }
            }
        }
        HorizontalDivider()
        if (anomalies.isEmpty()) Text(appText(R.string.diag_diagnostics_aucune_anomalie_recente), Modifier.padding(16.dp))
    }
    items(anomalies.asReversed()) { a ->
        val fmt = remember { SimpleDateFormat("dd/MM HH:mm", Locale.FRANCE) }
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
            Column(Modifier.padding(12.dp)) {
                Text(kindLabel(a.kind).replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.titleSmall)
                Text(a.detail, style = MaterialTheme.typography.bodyMedium)
                Text(advice(a.kind), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    (if (a.count > 1) appText(R.string.diag_diagnostics_fois_premiere, a.count, fmt.format(Date(a.first))) else "") + appText(R.string.diag_diagnostics_derniere, fmt.format(Date(a.last))),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
    item(key = "health-bottom") {
        val counters = remember(anomalies) { Journal.counters() }
        val total = counters.values.flatMap { it.entries }.groupBy({ it.key }, { it.value }).mapValues { it.value.sum() }
        if (total.isNotEmpty()) {
            Text(appText(R.string.diag_diagnostics_dernieres), Modifier.padding(start = 16.dp, top = 16.dp), style = MaterialTheme.typography.labelLarge)
            total.entries.sortedByDescending { it.value }.forEach { (k, v) -> Text("$k : $v", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall) }
        }
        val spans = remember(anomalies) { Journal.spans() }
        if (spans.isNotEmpty()) {
            Text(appText(R.string.diag_diagnostics_durees_mesurees), Modifier.padding(start = 16.dp, top = 16.dp), style = MaterialTheme.typography.labelLarge)
            spans.forEach { s ->
                Text(appText(R.string.diag_diagnostics_fois_moyenne_max, s.name, s.count, if (s.count > 0) s.totalMs / s.count else 0, s.maxMs) + if (s.slow > 0) appText(R.string.diag_diagnostics_lentes, s.slow) else "",
                    Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** After a crash, at the next start: a discreet offer, never an automatic sending (JR-34). */
@Composable
fun CrashOfferDialog(vm: MainViewModel) {
    var shown by remember { mutableStateOf(vm.crashes.pendingReport()) }
    var report by remember { mutableStateOf(false) }
    if (shown) {
        AlertDialog(
            onDismissRequest = { shown = false; vm.crashes.reportHandled() },
            title = { Text(appText(R.string.diag_diagnostics_appli_arretee)) },
            text = { Text(appText(R.string.diag_diagnostics_derniere_fois_appli)) },
            confirmButton = { TextButton({ shown = false; report = true }) { Text(appText(R.string.diag_diagnostics_voir_rapport)) } },
            dismissButton = { TextButton({ shown = false; vm.crashes.reportHandled() }) { Text(appText(R.string.diag_diagnostics_non_merci)) } },
        )
    }
    // JD-26: the same « Créer le fichier » as the page, in a full-screen window, with the last crash joined.
    if (report) DiagnosticDialog(vm, remember { vm.crashes.list().firstOrNull() }) { report = false; vm.crashes.reportHandled() }
}

/** Detail of one category for a limited time (JR-5). */
@Composable
fun DetailLevelDialog(close: () -> Unit) {
    var cat by remember { mutableStateOf(Journal.Category.APP) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(appText(R.string.diag_diagnostics_journal_detail_temps)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(appText(R.string.diag_diagnostics_choisis_partie_appli), style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Journal.Category.entries.forEach { c -> FilterChip(cat == c, { cat = c }, { Text(c.label) }) }
                }
                val active = Journal.levels()
                if (active.isNotEmpty()) {
                    val fmt = SimpleDateFormat("HH:mm", Locale.FRANCE)
                    Text(appText(R.string.diag_diagnostics_cours) + active.entries.joinToString { appText(R.string.diag_diagnostics_jusqu, it.key.label, fmt.format(Date(it.value.second))) }, Modifier.padding(top = 8.dp))
                }
            }
        },
        confirmButton = {
            Row {
                listOf("15 min" to 15L, "1 h" to 60L, "6 h" to 360L).forEach { (l, m) ->
                    TextButton({ Journal.setLevel(cat, Journal.Level.TRACE, m * 60_000); Journal.action("détail ${cat.label} $l"); close() }) { Text(l) }
                }
            }
        },
        dismissButton = { TextButton({ Journal.clearLevel(cat); close() }) { Text(appText(R.string.rq_diagnostics_arreter)) } },
    )
}

/**
 * Filters of the log screen (JR-53): level, category, text, and a line touched shows all its
 * fields and the lines that share its transfer or correlation id.
 */
@Composable
fun JournalFilters(onChange: (List<Journal.Event>?) -> Unit) {
    var minLevel by remember { mutableStateOf<Journal.Level?>(null) }
    var cat by remember { mutableStateOf<Journal.Category?>(null) }
    var text by remember { mutableStateOf("") }
    var detail by remember { mutableStateOf(false) }
    val active = minLevel != null || cat != null || text.isNotBlank()
    LaunchedEffect(minLevel, cat, text) {
        while (true) {
            onChange(if (!active) null else Journal.ring().filter { e ->
                (minLevel == null || e.level.ordinal >= minLevel!!.ordinal) && (cat == null || e.category == cat) &&
                    (text.isBlank() || e.text().contains(text, ignoreCase = true))
            }.asReversed())
            kotlinx.coroutines.delay(2000)
        }
    }
    Column(Modifier.padding(horizontal = 16.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(null to "Tout", Journal.Level.INFO to "Infos", Journal.Level.WARN to "Avertissements", Journal.Level.ERROR to "Erreurs").forEach { (l, n) ->
                FilterChip(minLevel == l, { minLevel = l }, { Text(n) })
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(cat == null, { cat = null }, { Text(appText(R.string.diag_diagnostics_toutes_categories)) })
            Journal.Category.entries.forEach { c -> FilterChip(cat == c, { cat = if (cat == c) null else c }, { Text(c.label) }) }
        }
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(appText(R.string.diag_diagnostics_chercher_journal)) })
        TextButton({ detail = true }) { Text(appText(R.string.diag_diagnostics_journal_detail_temps2)) }
    }
    if (detail) DetailLevelDialog { detail = false }
}

@Composable
fun EventDetailDialog(e: Journal.Event, close: () -> Unit) {
    val keys = setOf("torrent", "id", "transfert", "pair", "serveur", "recherche", "span")
    val links = e.fields.filterKeys { it in keys }
    val related = remember(e) {
        if (links.isEmpty()) emptyList() else Journal.ring().filter { o -> o.seq != e.seq && links.any { (k, v) -> o.fields[k] == v } }.takeLast(100)
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("${e.category.label} · ${e.level.name.lowercase()}") },
        text = {
            SelectionContainer {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(e.text(), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    Text(appText(R.string.diag_diagnostics_session_ligne_depuis, e.session, e.seq, e.mono, e.thread), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelSmall)
                    if (related.isNotEmpty()) {
                        Text(appText(R.string.diag_diagnostics_lignes_liees), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelLarge)
                        related.forEach { Text(it.text(), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
        },
        confirmButton = { TextButton(close) { Text(appText(R.string.diag_diagnostichub_fermer)) } },
    )
}
