package fr.lillite.partage.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.ed2k.Ed2kState
import fr.lillite.partage.ed2k.KadDetails
import kotlinx.coroutines.delay

/**
 * The Kad sub-tab (ED-15): state of the firewall tests and buddy, contacts and their graph,
 * the routing table's buckets, searches, publication, protections, manual bootstrap.
 * Refreshed every 2 s while shown.
 */
@Composable
fun EmuleKadTab(vm: MainViewModel, state: Ed2kState) {
    val details by vm.kadDetails.collectAsState()
    LaunchedEffect(Unit) {
        while (true) {
            vm.refreshKad()
            delay(2_000)
        }
    }
    val nodesPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.importNodes(it) } }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val d = details
        if (d == null || state.kad == null) {
            Text("Kad est désactivé ou pas encore démarré.", style = MaterialTheme.typography.bodyMedium)
        } else {
            StatusCard(d, onRecheck = vm::recheckKadFirewall)
            ContactsCard(d)
            BucketsCard(d)
            SearchesCard(d)
            PublishCard(d)
            ProtectionCard(d)
        }
        BootstrapCard(onJoin = vm::kadBootstrap, onImport = { nodesPicker.launch(arrayOf("*/*")) })
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleSmall)
            content()
        }
    }
}

@Composable
private fun Line(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun StatusCard(d: KadDetails, onRecheck: () -> Unit) {
    val tcp = when {
        d.tcpFirewalled == false -> "ouvert"
        d.firewallChecking -> "test en cours…"
        d.tcpFirewalled == true -> "derrière un pare-feu"
        else -> "pas encore testé"
    }
    Section(if (d.tcpFirewalled == false) "Kad ouvert" else if (d.buddy.ourBuddy != null) "Kad derrière un pare-feu, joignable par buddy" else "Kad derrière un pare-feu") {
        Line("Port TCP (vu par Kad)", tcp)
        Line("Port UDP ${d.udpPort}", if (d.udpOpen) "ouvert" else "non confirmé")
        Line("Adresse vue par Kad", d.externalAddress ?: "inconnue")
        Line("Mon buddy", d.buddy.ourBuddy ?: if (d.tcpFirewalled == false) "inutile (port ouvert)" else "recherche…")
        Line("Client que je rappelle", d.buddy.servedClient ?: "aucun")
        if (d.buddy.callbacksRelayed + d.buddy.callbacksReceived > 0) {
            Line("Rappels relayés / reçus", "${d.buddy.callbacksRelayed} / ${d.buddy.callbacksReceived}")
        }
        Line("ID Kad", d.kadId)
        TextButton(onRecheck, enabled = !d.firewallChecking) { Text("Refaire le test de pare-feu") }
    }
}

@Composable
private fun ContactsCard(d: KadDetails) {
    Section("Contacts : ${d.contacts} actifs, ${d.replacements} en réserve") {
        val h = d.history
        if (h.size < 2) {
            Text("Le graphique se remplit à raison d'un point par minute.", style = MaterialTheme.typography.bodySmall)
        } else {
            val max = h.max().coerceAtLeast(1)
            val min = h.min()
            Text(
                "Dernières ${formatSpan(h.size)} : de $min à $max contacts",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ContactsGraph(h, max)
        }
    }
}

private fun formatSpan(minutes: Int) = if (minutes < 120) "$minutes min" else "${minutes / 60} h"

/** One series: no legend; the min/max line above gives the values in text. */
@Composable
private fun ContactsGraph(points: List<Int>, max: Int) {
    val line = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant
    Canvas(
        Modifier.fillMaxWidth().height(96.dp).padding(top = 4.dp)
            .semantics { contentDescription = "Contacts Kad : ${points.last()} maintenant, $max au plus" },
    ) {
        val w = size.width
        val hgt = size.height
        drawLine(grid, Offset(0f, hgt), Offset(w, hgt), strokeWidth = 1.dp.toPx())
        drawLine(grid, Offset(0f, 0f), Offset(w, 0f), strokeWidth = 1.dp.toPx())
        val step = w / (points.size - 1)
        val path = Path()
        points.forEachIndexed { i, v ->
            val x = i * step
            val y = hgt - (v.toFloat() / max) * hgt
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, line, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
private fun BucketsCard(d: KadDetails) {
    Section("Répartition dans la table (${d.buckets.size} tranches)") {
        Text(
            "De la tranche la plus éloignée de ton ID (à gauche) à la plus proche. Plein : contacts actifs ; clair : réserve.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val live = MaterialTheme.colorScheme.primary
        val spare = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
        val top = d.buckets.maxOfOrNull { it.live + it.replacements }?.coerceAtLeast(1) ?: 1
        Canvas(
            Modifier.fillMaxWidth().height(72.dp).padding(top = 4.dp)
                .semantics { contentDescription = "Table Kad : " + d.buckets.joinToString { "${it.live}+${it.replacements}" } },
        ) {
            val n = d.buckets.size.coerceAtLeast(1)
            val gap = 2.dp.toPx()
            val bw = ((size.width - gap * (n - 1)) / n).coerceAtLeast(1f)
            val r = CornerRadius(minOf(4.dp.toPx(), bw / 2))
            d.buckets.forEachIndexed { i, b ->
                val x = i * (bw + gap)
                val hl = size.height * b.live / top
                val hr = size.height * b.replacements / top
                if (hl > 0) drawRoundRect(live, Offset(x, size.height - hl), Size(bw, hl), r)
                if (hr > 0) drawRoundRect(spare, Offset(x, size.height - hl - gap - hr), Size(bw, hr), r)
            }
        }
        Text(
            d.buckets.joinToString("  ") { "${it.live}+${it.replacements}" },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SearchesCard(d: KadDetails) {
    Section("Recherches") {
        if (d.searches.isEmpty()) Text("Aucune recherche en cours ni récente.", style = MaterialTheme.typography.bodySmall)
        val now = System.currentTimeMillis()
        d.searches.take(25).forEach { s ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(s.kind, Modifier.width(96.dp), style = MaterialTheme.typography.bodySmall, fontWeight = if (s.running) FontWeight.SemiBold else FontWeight.Normal)
                Text(s.key, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.width(8.dp))
                Text(
                    if (s.running) "${s.answers} nœuds · ${(now - s.startedAt) / 1000} s" else "${s.answers} rép. · il y a ${ago(now - s.startedAt)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun ago(ms: Long): String = when {
    ms < 60_000 -> "${ms / 1000} s"
    ms < 3_600_000 -> "${ms / 60_000} min"
    else -> "${ms / 3_600_000} h"
}

@Composable
private fun PublishCard(d: KadDetails) {
    val p = d.publish
    Section("Publication de mes fichiers") {
        Line("Mots-clés publiés", "${p.keywordsPublished} / ${p.keywords}")
        Line("Sources publiées", "${p.sourcesPublished} / ${p.sources}")
        Line("Notes publiées", "${p.notesPublished} / ${p.notes}")
        if (p.running > 0) Line("En cours", "${p.running}")
        if (p.sources > 0 && p.sourcesPublished == 0 && d.tcpFirewalled != false && d.buddy.ourBuddy == null) {
            Text(
                "Tes sources ne sont pas publiées : derrière un pare-feu sans buddy, personne ne pourrait te joindre.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        val now = System.currentTimeMillis()
        p.recent.take(8).forEach { e ->
            Text(
                "${kindLabel(e.kind.name)} « ${e.key} » : stocké sur ${e.stored}/${e.asked} nœud(s), il y a ${ago(now - e.at)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Line("Je stocke pour les autres", "${d.stored.first} fichiers · ${d.stored.second} sources · ${d.stored.third} notes")
    }
}

private fun kindLabel(k: String) = when (k) {
    "KEYWORD" -> "Mot-clé"
    "SOURCE" -> "Source"
    else -> "Notes"
}

@Composable
private fun ProtectionCard(d: KadDetails) {
    Section("Protections") {
        Line("Requêtes ignorées (trop nombreuses ou filtrées)", "${d.droppedRequests}")
        Line("Adresses bannies (inondation)", "${d.bannedIps}")
        Line("Contacts refusés (filtre IP, adresse invalide)", "${d.refusedContacts}")
    }
}

@Composable
private fun BootstrapCard(onJoin: (String) -> Unit, onImport: () -> Unit) {
    var text by remember { mutableStateOf("") }
    Section("Amorçage manuel") {
        Text(
            "IP:port d'un contact Kad, lien ed2k://|nodeslist|…|/ ou adresse d'un nodes.dat. Le dernier nodes.dat importé sert aussi aux prochains démarrages.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Contact ou lien") })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ onJoin(text); text = "" }, enabled = text.isNotBlank()) { Text("Rejoindre") }
            OutlinedButton(onImport) { Text("Importer un nodes.dat") }
        }
    }
}
