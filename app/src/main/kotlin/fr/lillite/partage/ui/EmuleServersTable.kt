package fr.lillite.partage.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.lillite.partage.ed2k.SafetyVerdict
import fr.lillite.partage.ed2k.ServerSafety

/** SV-25: the colour of a level, always next to its word (never the colour alone), light and dark. */
@Composable
fun safetyColor(level: ServerSafety): Color {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    return when (level) {
        ServerSafety.SAFE -> if (dark) Color(0xFF81C784) else Color(0xFF2E7D32)
        ServerSafety.CHECKING -> if (dark) Color(0xFFFFB74D) else Color(0xFF8A5300)
        ServerSafety.RISKY -> MaterialTheme.colorScheme.error
    }
}

/** SV-25: the level as a small labelled badge. */
@Composable
fun SafetyBadge(level: ServerSafety, modifier: Modifier = Modifier) {
    val c = safetyColor(level)
    Text(
        level.label,
        modifier
            .background(c.copy(alpha = 0.14f), RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp)
            .semantics { contentDescription = "Confiance : ${level.label}" },
        color = c,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
    )
}

/** SV-24: the warning shown above the servers whenever less safe ones are listed. */
@Composable
fun RiskyServersWarning(count: Int) {
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).testTag("avertissement-moins-surs"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Column(Modifier.padding(12.dp)) {
            Text("$count serveur(s) moins sûr(s) affiché(s)", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onErrorContainer)
            Text(ServerTableModel.WARNING, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
        }
    }
}

/**
 * SV-18 to SV-22: the server table, as items of the screen's LazyColumn: a header that stays at the
 * top, one line per server, all sharing one horizontal scroll, then the totals line.
 */
@OptIn(ExperimentalFoundationApi::class)
@Suppress("LongParameterList") // the rows, their scroll and sort, two formatters and two actions
fun LazyListScope.serverTable(
    rows: List<ServerRow>,
    scroll: ScrollState,
    q: ServerTableModel.Query,
    flag: (String) -> String,
    date: (Long) -> String,
    onSort: (ServerColumn) -> Unit,
    onOpen: (ServerRow) -> Unit,
) {
    stickyHeader(key = "entete-tableau") {
        Row(
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).horizontalScroll(scroll).testTag("entete-tableau-serveurs"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ServerColumn.entries.forEach { c ->
                val sort = q.sort
                val mark = if (c == sort) (if (q.descending) " ▼" else " ▲") else ""
                Text(
                    c.title + mark,
                    Modifier.width(c.width.dp).clickable(onClickLabel = "Trier par ${c.title}") { onSort(c) }.padding(horizontal = 8.dp, vertical = 10.dp),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (c == sort) FontWeight.Bold else FontWeight.SemiBold,
                    maxLines = 2,
                )
            }
        }
    }
    items(rows, key = { "t-" + it.entry.id }) { r ->
        Row(
            Modifier.fillMaxWidth().clickable { onOpen(r) }.horizontalScroll(scroll),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ServerColumn.entries.forEach { c ->
                TableCell(c, r, flag, date)
            }
        }
        HorizontalDivider()
    }
    item(key = "totaux-tableau") {
        Text(
            ServerTableModel.totalsText(ServerTableModel.totals(rows)),
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).testTag("totaux-tableau-serveurs"),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun TableCell(c: ServerColumn, r: ServerRow, flag: (String) -> String, date: (Long) -> String) {
    val m = Modifier.width(c.width.dp).padding(horizontal = 8.dp, vertical = 8.dp)
    if (c == ServerColumn.TRUST) {
        Row(m) { SafetyBadge(r.safety.level) }
        return
    }
    val text = ServerTableModel.cell(c, r, if (c == ServerColumn.NAME) flag(r.entry.host) else "", date)
    Text(
        text,
        m.semantics { contentDescription = "${c.title} : $text" },
        style = MaterialTheme.typography.bodySmall,
        fontWeight = if (c == ServerColumn.NAME && r.use != null) FontWeight.SemiBold else FontWeight.Normal,
        color = if (c == ServerColumn.USE && r.use != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        maxLines = if (c == ServerColumn.NAME || c == ServerColumn.ORIGIN || c == ServerColumn.VERSION) 2 else 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** What the risk warning confirms: a connection now, or automatic use. */
enum class RiskyAction(val button: String) { CONNECT("Me connecter à mes risques et périls"), FORCE("L'utiliser automatiquement quand même") }

/**
 * SV-12, SV-14: the warning before using a less safe server; the action stays disabled until
 * the user ticks « J'ai compris les risques ».
 */
@Composable
fun RiskyServerDialog(name: String, verdict: SafetyVerdict, action: RiskyAction, protectShares: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    var understood by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("dialogue-serveur-moins-sur"),
        title = { Text("Serveur moins sûr : $name") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                verdict.reason?.let { Text("Pourquoi : $it", style = MaterialTheme.typography.bodyMedium) }
                verdict.source?.let { Text("Source : $it", style = MaterialTheme.typography.bodySmall) }
                Text(ServerTableModel.RISKS, style = MaterialTheme.typography.bodyMedium)
                Text(
                    if (action == RiskyAction.CONNECT) "La connexion vaut pour cette fois : après une coupure, l'appli revient à un serveur sûr."
                    else "Il sera utilisé comme les autres serveurs (connexions, recherche globale, sources), jusqu'à ce que tu l'arrêtes.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    if (protectShares) "Tes fichiers partagés ne lui seront pas publiés (Réglages › eMule › Serveurs)."
                    else "Attention : la publication de tes fichiers partagés sur les serveurs moins sûrs est activée dans les réglages.",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (protectShares) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                )
                Text("Tu t'y connectes à tes risques et périls.", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.error)
                Row(
                    Modifier.fillMaxWidth().clickable { understood = !understood }.testTag("case-risques-compris"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(understood, { understood = it })
                    Text("J'ai compris les risques")
                }
            }
        },
        confirmButton = { TextButton({ onConfirm(); onDismiss() }, enabled = understood) { Text(action.button, color = if (understood) MaterialTheme.colorScheme.error else Color.Unspecified) } },
        dismissButton = { TextButton(onDismiss) { Text("Annuler") } },
    )
}
