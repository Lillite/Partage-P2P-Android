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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.TransferInfo
import fr.lillite.partage.ed2k.Ed2kState
import fr.lillite.partage.ed2k.Reachability
import kotlinx.coroutines.launch

private val SUB_TABS = listOf("Transferts", "Partagés", "Envois", "Serveurs", "Kad", "Clients", "Statistiques")

/** OA-20, OA-62: the two sub-tabs of pages, the same in every network tab (OA-6). */
internal val EMULE_PAGE_TABS = listOf("Outils", "Réglages")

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
        PrimaryScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp) {
            tabs.forEachIndexed { i, name -> Tab(tab == i, { shownName = name }, text = { Text(name) }) }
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
        health != null && enabled && state.running -> healthColor(health.level) to health.text + " · Voir l'état"
        !enabled -> MaterialTheme.colorScheme.surfaceVariant to "eMule désactivé (Réglages › Tous les réseaux)"
        mobileOff && !state.running -> MaterialTheme.colorScheme.surfaceVariant to "eMule en pause : il est coupé en données mobiles pour ménager ton forfait"
        paused != null && !state.running -> MaterialTheme.colorScheme.surfaceVariant to "eMule en pause : $paused"
        else -> when (state.reachability) {
            Reachability.STOPPED -> MaterialTheme.colorScheme.surfaceVariant to "eMule arrêté"
            Reachability.OFFLINE -> MaterialTheme.colorScheme.surfaceVariant to "Connexion en cours…"
            Reachability.OPEN -> MaterialTheme.colorScheme.primaryContainer to "Joignable : ID haute et Kad ouvert"
            Reachability.PARTIAL -> MaterialTheme.colorScheme.tertiaryContainer to "Joignable en partie"
            Reachability.FIREWALLED -> MaterialTheme.colorScheme.errorContainer to "ID basse : moins de sources (appuyer pour les solutions)"
        }
    }
    Surface(color = bg, modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
            if (enabled && mobileOff && !state.running) {
                androidx.compose.material3.TextButton(allowMobile, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                    Text("Autoriser eMule en données mobiles")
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
        Text("Ports : TCP ${state.ports.tcp} · UDP ${state.ports.udp}" + (state.ports.kad?.let { " · Kad $it" } ?: ""))
        state.portMapping?.let { Text(it) }
        state.externalAddress?.let { Text("Adresse publique vue par la box : $it") }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Text("ID haute ou basse ?", fontWeight = FontWeight.SemiBold)
        Text(
            "Avec une ID haute, les autres clients peuvent te joindre directement : plus de sources et un meilleur rang dans les files. " +
                "Avec une ID basse, seuls les clients que tu contactes toi-même peuvent t'envoyer, et deux ID basses ne peuvent pas échanger.",
            style = MaterialTheme.typography.bodySmall,
        )
        Text("Solutions", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
        Text(
            "• En Wi-Fi à la maison : laisser l'appli ouvrir les ports (UPnP, NAT-PMP ou PCP activé sur la box), ou rediriger à la main les ports ci-dessus vers ce téléphone.\n" +
                "• En 4G/5G : les opérateurs partagent une même adresse entre des milliers de clients (CGNAT), aucun port ne peut s'ouvrir. " +
                "Seul un VPN avec redirection de port (Proton VPN par NAT-PMP, AirVPN par port fixe) donne une ID haute.\n" +
                "• Kad reste utilisable avec une ID basse grâce à un « buddy » (onglet Kad).",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

private enum class Period(val label: String) { HOUR("1 h"), DAY("24 h"), MONTH("30 j") }
private enum class Metric(val label: String) { RATES("Débits"), CONNECTIONS("Connexions"), SOURCES("Sources"), QUEUE("File d'attente") }
private val LOG_CATEGORIES = listOf("Tout" to "", "Serveurs" to "eMule serveur", "Kad" to "eMule Kad", "Clients" to "eMule client", "Sécurité" to "eMule sécurité")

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
        Text("En ce moment", fontWeight = FontWeight.SemiBold)
        Text("Réception ${Format.rate(state.downRate)} · envoi ${Format.rate(state.upRate)} · ${state.transfers} téléchargement(s)", style = MaterialTheme.typography.bodySmall)
        Text("Ports : TCP ${state.ports.tcp} · UDP ${state.ports.udp}" + (state.ports.kad?.let { " · Kad $it" } ?: ""), style = MaterialTheme.typography.bodySmall)
        val load = remember(tick) { runCatching { vm.appLoad() }.getOrNull() }
        load?.let { (mem, cpu) -> Text("Appli : $mem Mo de mémoire · processeur $cpu % d'un cœur", style = MaterialTheme.typography.bodySmall) }
        if (snap != null) {
            Totals("Cette session", snap.session, showSessions = false)
            Totals("Depuis toujours", snap.total, showSessions = true)
            Text(
                "La surcharge du protocole (octets hors données) n'est pas encore mesurée : les chiffres ci-dessus sont les données des fichiers.",
                Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Text("Graphique", Modifier.padding(top = 16.dp), fontWeight = FontWeight.SemiBold)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Period.entries.forEach { p -> FilterChip(period == p, { period = p }, label = { Text(p.label) }) }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Metric.entries.forEach { m -> FilterChip(metric == m, { metric = m }, label = { Text(m.label) }) }
            }
            val points = when (period) { Period.HOUR -> snap.hour; Period.DAY -> snap.day; Period.MONTH -> snap.month }
            val series: List<Pair<String, List<Long>>> = when (metric) {
                Metric.RATES -> listOf("Réception" to points.map { it.down }, "Envoi" to points.map { it.up })
                Metric.CONNECTIONS -> listOf("Connexions" to points.map { it.connections.toLong() })
                Metric.SOURCES -> listOf("Sources" to points.map { it.sources.toLong() })
                Metric.QUEUE -> listOf("Clients en file" to points.map { it.queue.toLong() })
            }
            LineChart(series, if (metric == Metric.RATES) { v -> Format.rate(v) } else { v -> v.toString() })
        }

        Text("Clients par logiciel", Modifier.padding(top = 16.dp), fontWeight = FontWeight.SemiBold)
        val sw = software
        if (sw == null) TextButton({ scope.launch { software = vm.clientSoftware(); traffic = vm.softwareTraffic() } }) { Text("Compter les sources et la file") }
        else if (sw.isEmpty()) Text("Aucun client pour l'instant.", style = MaterialTheme.typography.bodySmall)
        else {
            val total = sw.values.sum()
            sw.entries.take(20).forEach { (k, n) -> Text("$k : $n (${n * 100 / total.coerceAtLeast(1)} %)", style = MaterialTheme.typography.bodySmall) }
            TextButton({ scope.launch { software = vm.clientSoftware(); traffic = vm.softwareTraffic() } }) { Text("Actualiser") }
        }
        traffic?.takeIf { it.isNotEmpty() }?.let { list ->
            Text("Échanges par logiciel (clients rencontrés cette session)", Modifier.padding(top = 8.dp), fontWeight = FontWeight.SemiBold)
            list.take(20).forEach { t ->
                Text("${t.software} : ${t.clients} client(s) · envoyé ${Format.size(t.uploaded)} · reçu ${Format.size(t.downloaded)}", style = MaterialTheme.typography.bodySmall)
            }
        }

        Text("Journal eMule", Modifier.padding(top = 16.dp), fontWeight = FontWeight.SemiBold)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LOG_CATEGORIES.forEachIndexed { i, (label, _) -> FilterChip(logCat == i, { logCat = i }, label = { Text(label) }) }
        }
        val tag = LOG_CATEGORIES[logCat].second
        val lines = remember(tick, logCat) {
            vm.emuleLog().filter { l -> tag.isEmpty() || l.contains("] $tag:") || (tag == "eMule Kad" && l.contains("] eMule:") && l.contains("Kad")) }.takeLast(80).reversed()
        }
        if (lines.isEmpty()) Text("Rien dans cette catégorie depuis le démarrage.", style = MaterialTheme.typography.bodySmall)
        lines.forEach { Text(it.substringAfter("] "), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 1.dp)) }
        Text(
            "Le journal complet, toutes catégories, se partage depuis Réglages › Centre de santé › Journal, plantages et rapports.",
            Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Totals(title: String, t: fr.lillite.partage.ed2k.StatTotals, showSessions: Boolean) {
    Text(title, Modifier.padding(top = 12.dp), fontWeight = FontWeight.SemiBold)
    val ratio = if (t.downloaded > 0) "%.2f".format(t.uploaded.toDouble() / t.downloaded) else "–"
    Text("Reçu ${Format.size(t.downloaded)} · envoyé ${Format.size(t.uploaded)} · ratio $ratio", style = MaterialTheme.typography.bodySmall)
    Text("Pointes : ${Format.rate(t.peakDown)} en réception, ${Format.rate(t.peakUp)} en envoi", style = MaterialTheme.typography.bodySmall)
    Text(
        "Durée ${t.runtimeSec / 3600} h ${t.runtimeSec % 3600 / 60} min · ${t.finished} fichier(s) terminé(s)" + if (showSessions) " · ${t.sessions} session(s)" else "",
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
                Text("$name : " + format(v.lastOrNull() ?: 0), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
    if (n < 2) { Text("Pas encore assez de mesures pour tracer.", style = MaterialTheme.typography.bodySmall); return }
    Text("max " + format(max), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(140.dp).padding(vertical = 4.dp)) {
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
        Text("Arrive à l'$step du cahier des charges eMule.", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
    }
}
