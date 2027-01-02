package fr.lillite.partage.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.TransferInfo
import fr.lillite.partage.ed2k.Ed2kState
import fr.lillite.partage.ed2k.Reachability
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.launch

private val SUB_TABS = listOf("Transferts", "Partagés", "Envois", "Serveurs", "Kad", "Clients", "Statistiques")

/** OA-20, OA-62: the two sub-tabs of pages, the same in every network tab (OA-6). */
internal val EMULE_PAGE_TABS = listOf("Outils", "Réglages")

/** Lot L3: a sub-tab's name (French, its id) in the app's language. */
internal fun emuleTabLabel(name: String): String = when (name) {
    "Transferts" -> appText(R.string.em_emulescreen_transferts)
    "Partagés" -> appText(R.string.em_emulescreen_partages)
    "Envois" -> appText(R.string.em_emulescreen_envois)
    "Serveurs" -> appText(R.string.em_emulescreen_serveurs)
    "Clients" -> appText(R.string.em_emulescreen_clients)
    "Statistiques" -> appText(R.string.em_emulescreen_statistiques)
    "Outils" -> appText(R.string.em_emulescreen_outils)
    "Réglages" -> appText(R.string.em_emulescreen_reglages)
    else -> name
}

/** The eMule tab: a status banner always visible, then seven sub-tabs (IRC when on), Outils and Réglages. */
@Composable
fun EmuleScreen(vm: MainViewModel, modifier: Modifier) {
    val state by vm.ed2kState.collectAsState()
    val settings by vm.settings.collectAsState()
    val link by vm.link.collectAsState()
    // kept by name: the optional IRC sub-tab does not shift Outils and Réglages (OA-20)
    var shownName by rememberSaveable { mutableStateOf(SUB_TABS.first()) }
    var diagnostic by remember { mutableStateOf(false) }

    Column(modifier.fillMaxSize()) {
        val mobileOff = settings.ed2k && !settings.emule.runsOnMobile() && link == fr.lillite.partage.Link.MOBILE
        val status by vm.ed2kStatus.collectAsState()
        // EM-12, EM-17: the banner says the health check's sentence and opens « État d'eMule »
        val portTest by vm.portTest.collectAsState()
        // read off the main thread: the check looks at the download folder and the IP filter
        val health by produceState<fr.lillite.partage.ed2k.HealthSummary?>(null, state, settings, link, status, portTest) {
            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { fr.lillite.partage.ed2k.EmuleHealth.summary(vm.emuleHealthInput()) }.getOrNull()
            }
        }
        StatusBanner(state, enabled = settings.ed2k, mobileOff = mobileOff, paused = status.details.firstOrNull().takeIf { !state.running && status.headline.endsWith("en pause") },
            allowMobile = { vm.allowEmuleOnMobile() }, health = health) { diagnostic = true }
        // OA-20, OA-62: Outils and Réglages last, after the content sub-tabs (IRC when it is on)
        val tabs = (if (settings.emule.ircEnabled) SUB_TABS + "IRC" else SUB_TABS) + EMULE_PAGE_TABS
        val tab = tabs.indexOf(shownName).takeIf { it >= 0 } ?: 0
        // a page asked for Outils or Réglages brings its sub-tab first (the sub-tab opens the page)
        val asked by vm.networkPage.collectAsState()
        LaunchedEffect(asked) {
            asked?.takeIf { it.tab == fr.lillite.partage.Tabs.EMULE }?.let { r -> if (r.sub in tabs) shownName = r.sub }
        }
        SubTabHistory(vm, fr.lillite.partage.Tabs.EMULE, tabs[tab]) { name -> if (name in tabs) shownName = name }
        PrimaryScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp) {
            tabs.forEachIndexed { i, name -> Tab(tab == i, { shownName = name }, text = { Text(emuleTabLabel(name)) }) }
        }
        Box(Modifier.weight(1f)) {
            // each sub-tab comes back where it was left (KeptPages)
            KeptPages(tabs[tab]) { shown ->
                when (shown) {
                    "Transferts" -> Ed2kDownloadsTab(vm)
                    "Partagés" -> EmuleSharedTab(vm)
                    "Envois" -> EmuleUploadsTab(vm)
                    "Serveurs" -> EmuleServersTab(vm, state)
                    "Kad" -> EmuleKadTab(vm, state)
                    "Clients" -> EmuleClientsTab(vm, state)
                    "IRC" -> EmuleIrcTab(vm)
                    "Outils" -> NetworkPageHost(vm, fr.lillite.partage.Tabs.EMULE, "Outils") { _, _ -> EmuleToolsTab(vm) }
                    "Réglages" -> NetworkPageHost(vm, fr.lillite.partage.Tabs.EMULE, "Réglages") { _, _ -> EmuleSettingsScreen(vm) }
                    else -> StatsTab(vm, state)
                }
            }
        }
    }

    if (diagnostic) EmuleHealthScreen(vm) { diagnostic = false }
}

@Composable
private fun StatusBanner(
    state: Ed2kState, enabled: Boolean, mobileOff: Boolean, paused: String?, allowMobile: () -> Unit,
    health: fr.lillite.partage.ed2k.HealthSummary? = null, onClick: () -> Unit,
) {
    val (bg, title) = when {
        // EM-17: the health check's sentence once eMule runs (the cases above it keep their own words)
        health != null && enabled && state.running -> healthColor(health.level) to health.text + appText(R.string.em_emulescreen_voir_etat)
        !enabled -> MaterialTheme.colorScheme.surfaceVariant to appText(R.string.em_emulescreen_emule_desactive_reglages)
        mobileOff && !state.running -> MaterialTheme.colorScheme.surfaceVariant to appText(R.string.em_emulescreen_emule_pause_coupe)
        paused != null && !state.running -> MaterialTheme.colorScheme.surfaceVariant to appText(R.string.em_emulescreen_emule_pause, paused)
        else -> when (state.reachability) {
            Reachability.STOPPED -> MaterialTheme.colorScheme.surfaceVariant to appText(R.string.em_emulescreen_emule_arrete)
            Reachability.OFFLINE -> MaterialTheme.colorScheme.surfaceVariant to appText(R.string.em_emulescreen_connexion_cours)
            Reachability.OPEN -> MaterialTheme.colorScheme.primaryContainer to appText(R.string.em_emulescreen_joignable_haute_kad)
            Reachability.PARTIAL -> MaterialTheme.colorScheme.tertiaryContainer to appText(R.string.em_emulescreen_joignable_partie)
            Reachability.FIREWALLED -> MaterialTheme.colorScheme.errorContainer to appText(R.string.em_emulescreen_basse_moins_sources)
        }
    }
    Surface(color = bg, modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
            if (enabled && mobileOff && !state.running) {
                androidx.compose.material3.TextButton(allowMobile, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                    Text(appText(R.string.em_emulescreen_autoriser_emule_donnees))
                }
            }
            if (enabled && state.running) {
                Text(state.serverLine(), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    state.kadLine() + " · ↓ " + Format.rate(state.downRate) + " · ↑ " + Format.rate(state.upRate),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

/**
 * Why the client is (or is not) reachable, and what fixes a low ID.
 * EM-15: the former « Connexion eMule » window, word for word, now « Détails techniques » of « État d'eMule ».
 */
@Composable
fun ConnectionDetails(state: Ed2kState) {
    Column {
        Text(state.serverLine())
        Text(state.kadLine())
        Text(appText(R.string.em_emulescreen_ports_tcp_udp, state.ports.tcp, state.ports.udp) + (state.ports.kad?.let { appText(R.string.em_emulescreen_kad2, it) } ?: ""))
        state.portMapping?.let { Text(it) }
        state.externalAddress?.let { Text(appText(R.string.em_emulescreen_adresse_publique_vue, it)) }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Text(appText(R.string.em_emulescreen_haute_basse), fontWeight = FontWeight.SemiBold)
        Text(
            appText(R.string.em_emulescreen_haute_autres_clients),
            style = MaterialTheme.typography.bodySmall,
        )
        Text(appText(R.string.em_emulescreen_solutions), fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
        Text(
            appText(R.string.em_emulescreen_maison_laisser_appli),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

private enum class Period(@androidx.annotation.StringRes private val labelRes: Int) {
    HOUR(R.string.em_emulescreen_periode_heure), DAY(R.string.em_emulescreen_periode_jour), MONTH(R.string.em_emulescreen_periode_mois),
    ;

    val label: String get() = appText(labelRes)
}
private enum class Metric(@androidx.annotation.StringRes private val labelRes: Int) {
    RATES(R.string.em_emulescreen_debits), CONNECTIONS(R.string.em_emulescreen_connexions), SOURCES(R.string.em_emulescreen_sources), QUEUE(R.string.em_emulescreen_file_attente);

    val label: String get() = appText(labelRes)
}

// lot L3: the label in the app's language, the tag of the journal in French (data)
private val LOG_CATEGORIES: List<Pair<String, String>>
    get() = listOf(
        appText(R.string.em_emulescreen_tout) to "", appText(R.string.em_emulescreen_serveurs) to "eMule serveur", appText(R.string.em_emulescreen_kad) to "eMule Kad",
        appText(R.string.em_emulescreen_clients) to "eMule client", appText(R.string.em_emulescreen_securite) to "eMule sécurité",
    )

/** Statistics (ED-69), graphs (ED-70) and the eMule log by category (ED-71). */
@Composable
private fun StatsTab(vm: MainViewModel, state: Ed2kState) {
    var tick by remember { mutableIntStateOf(0) }
    WhileVisible { while (true) { kotlinx.coroutines.delay(5_000); tick++ } }
    val snap = remember(tick) { runCatching { vm.ed2kStats() }.getOrNull() }
    var period by rememberSaveable { mutableStateOf(Period.HOUR) }
    var metric by rememberSaveable { mutableStateOf(Metric.RATES) }
    var software by remember { mutableStateOf<Map<String, Int>?>(null) }
    var traffic by remember { mutableStateOf<List<fr.lillite.partage.ed2k.SoftwareTraffic>?>(null) }
    var logCat by rememberSaveable { mutableIntStateOf(0) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text(appText(R.string.em_emulescreen_moment), fontWeight = FontWeight.SemiBold)
        Text(appText(R.string.em_emulescreen_reception_envoi_telechargement, Format.rate(state.downRate), Format.rate(state.upRate), state.transfers), style = MaterialTheme.typography.bodySmall)
        Text(appText(R.string.em_emulescreen_ports_tcp_udp, state.ports.tcp, state.ports.udp) + (state.ports.kad?.let { appText(R.string.em_emulescreen_kad2, it) } ?: ""), style = MaterialTheme.typography.bodySmall)
        val load = remember(tick) { runCatching { vm.appLoad() }.getOrNull() }
        load?.let { (mem, cpu) -> Text(appText(R.string.em_emulescreen_appli_memoire_processeur, mem, cpu), style = MaterialTheme.typography.bodySmall) }
        if (snap != null) {
            Totals(appText(R.string.em_emulescreen_cette_session), snap.session, showSessions = false)
            Totals(appText(R.string.em_emulescreen_depuis_toujours), snap.total, showSessions = true)
            Text(
                appText(R.string.em_emulescreen_surcharge_protocole_octets),
                Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Text(appText(R.string.em_emulescreen_graphique), Modifier.padding(top = 16.dp), fontWeight = FontWeight.SemiBold)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Period.entries.forEach { p -> FilterChip(period == p, { period = p }, label = { Text(p.label) }) }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Metric.entries.forEach { m -> FilterChip(metric == m, { metric = m }, label = { Text(m.label) }) }
            }
            val points = when (period) { Period.HOUR -> snap.hour; Period.DAY -> snap.day; Period.MONTH -> snap.month }
            val series: List<Pair<String, List<Long>>> = when (metric) {
                Metric.RATES -> listOf(appText(R.string.em_emulescreen_reception) to points.map { it.down }, appText(R.string.em_emulescreen_envoi) to points.map { it.up })
                Metric.CONNECTIONS -> listOf(appText(R.string.em_emulescreen_connexions) to points.map { it.connections.toLong() })
                Metric.SOURCES -> listOf(appText(R.string.em_emulescreen_sources) to points.map { it.sources.toLong() })
                Metric.QUEUE -> listOf(appText(R.string.em_emulescreen_clients_file) to points.map { it.queue.toLong() })
            }
            LineChart(series, if (metric == Metric.RATES) { v -> Format.rate(v) } else { v -> v.toString() })
        }

        Text(appText(R.string.em_emulescreen_clients_logiciel), Modifier.padding(top = 16.dp), fontWeight = FontWeight.SemiBold)
        val sw = software
        if (sw == null) TextButton({ scope.launch { software = vm.clientSoftware(); traffic = vm.softwareTraffic() } }) { Text(appText(R.string.em_emulescreen_compter_sources_file)) }
        else if (sw.isEmpty()) Text(appText(R.string.em_emulescreen_aucun_client_instant), style = MaterialTheme.typography.bodySmall)
        else {
            val total = sw.values.sum()
            sw.entries.take(20).forEach { (k, n) -> Text(appText(R.string.em_libelle_valeur_pourcent, k, n, n * 100 / total.coerceAtLeast(1)), style = MaterialTheme.typography.bodySmall) }
            TextButton({ scope.launch { software = vm.clientSoftware(); traffic = vm.softwareTraffic() } }) { Text(appText(R.string.em_emulescreen_actualiser)) }
        }
        traffic?.takeIf { it.isNotEmpty() }?.let { list ->
            Text(appText(R.string.em_emulescreen_echanges_logiciel_clients), Modifier.padding(top = 8.dp), fontWeight = FontWeight.SemiBold)
            list.take(20).forEach { t ->
                Text(appText(R.string.em_emulescreen_client_envoye_recu, t.software, t.clients, Format.size(t.uploaded), Format.size(t.downloaded)), style = MaterialTheme.typography.bodySmall)
            }
        }

        Text(appText(R.string.em_emulescreen_journal_emule), Modifier.padding(top = 16.dp), fontWeight = FontWeight.SemiBold)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LOG_CATEGORIES.forEachIndexed { i, (label, _) -> FilterChip(logCat == i, { logCat = i }, label = { Text(label) }) }
        }
        val tag = LOG_CATEGORIES[logCat].second
        val lines = remember(tick, logCat) {
            vm.emuleLog().filter { l -> tag.isEmpty() || l.contains("] $tag:") || (tag == "eMule Kad" && l.contains("] eMule:") && l.contains("Kad")) }.takeLast(80).reversed()
        }
        if (lines.isEmpty()) Text(appText(R.string.em_emulescreen_rien_cette_categorie), style = MaterialTheme.typography.bodySmall)
        lines.forEach { Text(it.substringAfter("] "), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 1.dp)) }
        Text(
            appText(R.string.em_emulescreen_journal_complet_toutes),
            Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Totals(title: String, t: fr.lillite.partage.ed2k.StatTotals, showSessions: Boolean) {
    Text(title, Modifier.padding(top = 12.dp), fontWeight = FontWeight.SemiBold)
    val ratio = if (t.downloaded > 0) "%.2f".format(t.uploaded.toDouble() / t.downloaded) else "–"
    Text(appText(R.string.em_emulescreen_recu_envoye_ratio, Format.size(t.downloaded), Format.size(t.uploaded), ratio), style = MaterialTheme.typography.bodySmall)
    Text(appText(R.string.em_emulescreen_pointes_reception_envoi, Format.rate(t.peakDown), Format.rate(t.peakUp)), style = MaterialTheme.typography.bodySmall)
    Text(
        appText(R.string.em_emulescreen_duree_min_fichier, t.runtimeSec / 3600, t.runtimeSec % 3600 / 60, t.finished) + if (showSessions) appText(R.string.em_emulescreen_session, t.sessions) else "",
        style = MaterialTheme.typography.bodySmall,
    )
}

/**
 * A small line chart: one or two series on one axis, 2 px lines, a recessive grid, the legend
 * above and the maximum on the axis.
 */
@Composable
private fun LineChart(series: List<Pair<String, List<Long>>>, format: (Long) -> String) {
    val colors = listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.tertiary)
    val grid = MaterialTheme.colorScheme.outlineVariant
    val max = series.flatMap { it.second }.maxOrNull()?.coerceAtLeast(1) ?: 1
    val n = series.maxOf { it.second.size }
    Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        series.forEachIndexed { i, (name, v) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.foundation.Canvas(Modifier.padding(end = 4.dp).size(10.dp)) { drawCircle(colors[i]) }
                Text(appText(R.string.em_libelle_valeur, name, format(v.lastOrNull() ?: 0)), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
    if (n < 2) { Text(appText(R.string.em_emulescreen_encore_assez_mesures), style = MaterialTheme.typography.bodySmall); return }
    Text(appText(R.string.em_emulescreen_max) + format(max), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    // AL-11: the curves in one sentence, as in the other charts
    val spoken = series.joinToString(". ") { (name, v) -> appText(R.string.ux_chartseries_dernier_maximum, name, format(v.lastOrNull() ?: 0), format(v.maxOrNull() ?: 0)) }
    androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(140.dp).padding(vertical = 4.dp).semantics { contentDescription = spoken }) {
        for (k in 0..4) {
            val y = size.height * k / 4
            drawLine(grid, androidx.compose.ui.geometry.Offset(0f, y), androidx.compose.ui.geometry.Offset(size.width, y), strokeWidth = 1f)
        }
        series.forEachIndexed { i, (_, values) ->
            val path = androidx.compose.ui.graphics.Path()
            values.forEachIndexed { j, v ->
                val x = size.width * j / (n - 1).coerceAtLeast(1)
                val y = size.height * (1f - v.toFloat() / max)
                if (j == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, colors[i], style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx()))
        }
    }
}

@Composable
private fun Upcoming(title: String, what: String, step: String) {
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text(title, fontWeight = FontWeight.SemiBold)
        Text(what, style = MaterialTheme.typography.bodyMedium)
        Text(appText(R.string.em_emulescreen_arrive_cahier_charges, step), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
    }
}
