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
import fr.lillite.partage.R
import fr.lillite.partage.core.Format
import fr.lillite.partage.ed2k.SafetyVerdict
import fr.lillite.partage.ed2k.ServerSafety
import fr.lillite.partage.i18n.appText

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
            .semantics { contentDescription = appText(R.string.em_emuleserverstable_confiance_cd, level.label) },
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
            Text(appText(R.string.em_emuleserverstable_moins_surs_affiches, count), fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onErrorContainer)
            Text(appText(R.string.em_emuleserverstable_avertissement), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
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
                    columnTitle(c) + mark,
                    Modifier.width(c.width.dp).clickable(onClickLabel = appText(R.string.em_emuleserverstable_trier_par, columnTitle(c))) { onSort(c) }.padding(horizontal = 8.dp, vertical = 10.dp),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (c == sort) FontWeight.Bold else FontWeight.SemiBold,
                    maxLines = 2,
                )
            }
        }
    }
    itemsByKey(rows, key = { "t-" + it.entry.id }) { r ->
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
            totalsLine(ServerTableModel.totals(rows)),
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
    val raw = ServerTableModel.cell(c, r, if (c == ServerColumn.NAME) flag(r.entry.host) else "", date)
    val text = if (c in WORD_COLUMNS) cellText(raw) else raw
    Text(
        text,
        m.semantics { contentDescription = appText(R.string.em_emuleserverstable_cellule_cd, columnTitle(c), text) },
        style = MaterialTheme.typography.bodySmall,
        fontWeight = if (c == ServerColumn.NAME && r.use != null) FontWeight.SemiBold else FontWeight.Normal,
        color = if (c == ServerColumn.USE && r.use != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        maxLines = if (c == ServerColumn.NAME || c == ServerColumn.ORIGIN || c == ServerColumn.VERSION) 2 else 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** What the risk warning confirms: a connection now, automatic use, or a permanent connection. */
enum class RiskyAction(@androidx.annotation.StringRes private val buttonRes: Int) {
    CONNECT(R.string.em_emuleserverstable_bouton_connecter), FORCE(R.string.em_emuleserverstable_bouton_forcer),

    /** SV-34: always logged in. */
    ALWAYS(R.string.em_emuleserverstable_bouton_toujours),
    ;

    val button: String get() = appText(buttonRes)
}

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
        title = { Text(appText(R.string.em_emuleserverstable_titre, name)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                verdict.reason?.let { Text(appText(R.string.em_emuleserverstable_pourquoi, it), style = MaterialTheme.typography.bodyMedium) }
                verdict.source?.let { Text(appText(R.string.em_emuleserverstable_source, it), style = MaterialTheme.typography.bodySmall) }
                Text(appText(R.string.em_emuleserverstable_risques), style = MaterialTheme.typography.bodyMedium)
                Text(
                    if (action == RiskyAction.CONNECT) appText(R.string.em_emuleserverstable_cette_fois)
                    else appText(R.string.em_emuleserverstable_comme_autres),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    // a server the user chooses for good gets the shares, as their other servers (SV-15)
                    if (action != RiskyAction.CONNECT) appText(R.string.em_emuleserverstable_partages_choisi)
                    else if (protectShares) appText(R.string.em_emuleserverstable_partages_proteges)
                    else appText(R.string.em_emuleserverstable_partages_publies),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (protectShares && action == RiskyAction.CONNECT) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                )
                Text(appText(R.string.em_emuleserverstable_a_tes_risques), fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.error)
                Row(
                    Modifier.fillMaxWidth().checkRow(understood) { understood = it }.testTag("case-risques-compris"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(understood, null, RowControl)
                    Text(appText(R.string.em_emuleserverstable_compris))
                }
            }
        },
        confirmButton = { TextButton({ onConfirm(); onDismiss() }, enabled = understood) { Text(action.button, color = if (understood) MaterialTheme.colorScheme.error else Color.Unspecified) } },
        dismissButton = { TextButton(onDismiss) { Text(appText(R.string.em_emuleserverstable_annuler)) } },
    )
}

/** SV-19, lot L3: the column titles in the app's language (ServerColumn keeps its French titles for the JVM tests of the table). */
private val COLUMN_TITLES: Map<ServerColumn, Int> = mapOf(
    ServerColumn.TRUST to R.string.em_emuleserverstable_col_trust,
    ServerColumn.NAME to R.string.em_emuleserverstable_col_name,
    ServerColumn.ADDRESS to R.string.em_emuleserverstable_col_address,
    ServerColumn.USERS to R.string.em_emuleserverstable_col_users,
    ServerColumn.MAX_USERS to R.string.em_emuleserverstable_col_max_users,
    ServerColumn.LOW_ID to R.string.em_emuleserverstable_col_low_id,
    ServerColumn.FILES to R.string.em_emuleserverstable_col_files,
    ServerColumn.FILES_PER_USER to R.string.em_emuleserverstable_col_files_per_user,
    ServerColumn.LIMITS to R.string.em_emuleserverstable_col_limits,
    ServerColumn.PING to R.string.em_emuleserverstable_col_ping,
    ServerColumn.VERSION to R.string.em_emuleserverstable_col_version,
    ServerColumn.OBFUSCATION to R.string.em_emuleserverstable_col_obfuscation,
    ServerColumn.LARGE_FILES to R.string.em_emuleserverstable_col_large_files,
    ServerColumn.IPV6 to R.string.em_emuleserverstable_col_ipv6,
    ServerColumn.PRIORITY to R.string.em_emuleserverstable_col_priority,
    ServerColumn.STATIC to R.string.em_emuleserverstable_col_static,
    ServerColumn.ORIGIN to R.string.em_emuleserverstable_col_origin,
    ServerColumn.FAILS to R.string.em_emuleserverstable_col_fails,
    ServerColumn.LAST_SEEN to R.string.em_emuleserverstable_col_last_seen,
    ServerColumn.LINK to R.string.em_emuleserverstable_col_link,
    ServerColumn.USE to R.string.em_emuleserverstable_col_use,
)

private fun columnTitle(c: ServerColumn): String = appText(COLUMN_TITLES.getValue(c))

/** The columns whose cells are words of the app (never a name chosen by a server). */
private val WORD_COLUMNS = setOf(ServerColumn.OBFUSCATION, ServerColumn.LARGE_FILES, ServerColumn.IPV6, ServerColumn.STATIC, ServerColumn.LAST_SEEN, ServerColumn.USE)

/** Lot L3: the words of the cells (yes, never, the link in use…) in the app's language; figures, names and addresses as they are. */
private fun cellText(text: String): String = when (text) {
    "oui" -> appText(R.string.em_emuleserverstable_mot_oui)
    "non" -> appText(R.string.em_emuleserverstable_mot_non)
    "seule" -> appText(R.string.em_emuleserverstable_mot_seule)
    "jamais" -> appText(R.string.em_emuleserverstable_mot_jamais)
    "forcé" -> appText(R.string.em_emuleserverstable_mot_force)
    "principal" -> appText(R.string.em_emuleserverstable_mot_principal)
    "secondaire" -> appText(R.string.em_emuleserverstable_mot_secondaire)
    "connexion…" -> appText(R.string.em_emuleserverstable_mot_connexion)
    "au repos" -> appText(R.string.em_emuleserverstable_mot_repos)
    else -> text
}

/** SV-22: the totals line in the app's language. */
private fun totalsLine(t: ServerTotals): String = appText(
    R.string.em_emuleserverstable_totaux,
    t.servers, Format.count(t.users), Format.count(t.files), t.safe, t.checking, t.risky,
)
