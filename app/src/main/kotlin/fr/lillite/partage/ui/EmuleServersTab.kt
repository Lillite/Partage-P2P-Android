package fr.lillite.partage.ui

import fr.lillite.partage.core.readUpTo
import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.core.Format
import fr.lillite.partage.ed2k.Ed2kState
import fr.lillite.partage.ed2k.ServerEntry
import fr.lillite.partage.ed2k.ServerLink
import fr.lillite.partage.ed2k.ServerPriority
import fr.lillite.partage.ed2k.SafetyVerdict
import fr.lillite.partage.ed2k.ServerSafety
import fr.lillite.partage.ed2k.ServerTrust
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

private enum class ServerSort(val label: String) { USERS("Utilisateurs"), FILES("Fichiers"), PING("Ping"), NAME("Nom"), PRIORITY("Priorité") }

/** eMule's server window: links in use, the whole list with every figure, and its upkeep. */
@Composable
fun EmuleServersTab(vm: MainViewModel, state: Ed2kState) {
    val servers by vm.ed2kServers.collectAsState()
    val prefs by vm.settings.collectAsState()
    val e = prefs.emule
    var sort by rememberSaveable { mutableStateOf(ServerSort.USERS) }
    var filter by rememberSaveable { mutableStateOf("") }
    var selected by remember { mutableStateOf<ServerEntry?>(null) }
    var adding by remember { mutableStateOf(false) }
    var showMessages by rememberSaveable { mutableStateOf(false) }
    // SV-20, SV-23: the table's sort and the trust filter.
    var column by rememberSaveable { mutableStateOf(ServerColumn.USERS) }
    var descending by rememberSaveable { mutableStateOf(true) }
    var trust by rememberSaveable { mutableStateOf(TrustFilter.ALL) }
    val tableScroll = rememberScrollState()
    // SV-1: every server's level, off the main thread (the IP filter is asked for each address).
    val computed by produceState(emptyMap<String, SafetyVerdict>(), servers, e.filterServers) {
        value = withContext(Dispatchers.Default) { runCatching { vm.ed2kServerSafety() }.getOrDefault(emptyMap()) }
    }
    // until then, the same levels without the IP filter (one pass, file counts indexed)
    val quick = remember(servers) { ServerTrust.safetyOfAll(servers) }
    val verdict: (ServerEntry) -> SafetyVerdict = { s -> computed[s.id] ?: quick[s.id] ?: ServerTrust.safety(s, servers) }
    val ctx = LocalContext.current
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        val bytes = runCatching { ctx.contentResolver.openInputStream(uri)?.use { it.readUpTo(1 shl 20) } }.getOrNull()
        if (bytes != null) vm.importServerMet(bytes) else vm.copyMessage("Fichier illisible")
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        runCatching { ctx.contentResolver.openOutputStream(uri)?.use { it.write(vm.exportServerMet()) } }
            .fold({ vm.copyMessage("server.met exporté") }, { vm.copyMessage("Export impossible : ${it.message}") })
    }

    val inUse = buildMap {
        state.server?.let { put(it.server.id, "principal") }
        state.secondary.forEach { put(it.server.id, "secondaire") }
        state.connecting?.let { put(it.id, "connexion…") }
    }
    val shown = servers
        .filter { filter.isBlank() || it.name.contains(filter, true) || it.id.contains(filter, true) || it.description.contains(filter, true) }
        // SV-23, SV-24: trust filter; less safe servers hidden on request (never one in use).
        .filter { s -> verdict(s).level.let { l -> (trust.level == null || l == trust.level) && (e.showRiskyServers || l != ServerSafety.RISKY || s.id in inUse) } }
        .sortedWith(
            when (sort) {
                ServerSort.USERS -> compareByDescending { it.users }
                ServerSort.FILES -> compareByDescending { it.files }
                ServerSort.PING -> compareBy { if (it.pingMs > 0) it.pingMs else Long.MAX_VALUE }
                ServerSort.NAME -> compareBy { it.name.lowercase() }
                ServerSort.PRIORITY -> compareBy<ServerEntry> { fr.lillite.partage.ed2k.ServerList.prioRank(it.priority) }.thenByDescending { it.users }
            },
        )

    val tableRows = if (!e.serversTable) emptyList() else ServerTableModel.arrange(
        shown.map { ServerRow(it, verdict(it), inUse[it.id]) },
        ServerTableModel.Query(sort = column, descending = descending),
    )

    LazyColumn(Modifier.fillMaxSize().testTag("liste-serveurs")) {
        item {
            Card(Modifier.fillMaxWidth().padding(12.dp)) {
                Column(Modifier.padding(12.dp)) {
                    val p = state.server
                    when {
                        !state.running -> Text("eMule n'est pas démarré")
                        !e.servers -> Text("Serveurs désactivés : Kad seul (Réglages › eMule)")
                        p == null -> Text(state.connecting?.let { "Connexion à ${it.name}…" } ?: "Aucun serveur connecté")
                        else -> LinkLine("Principal", p)
                    }
                    state.secondary.forEach { LinkLine("Secondaire", it) }
                    // SV-17: a less safe server in use is always said, in red, with its reason.
                    (listOfNotNull(p) + state.secondary).map { it.server.id }.distinct()
                        .mapNotNull { id -> servers.firstOrNull { it.id == id } }
                        .filter { verdict(it).level == ServerSafety.RISKY }
                        .forEach { s ->
                            Text(
                                "Connecté à un serveur moins sûr : ${s.name} (${verdict(s).reason ?: "raison inconnue"}). À tes risques et périls.",
                                Modifier.padding(top = 4.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    if (state.running && e.servers) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (p != null || state.connecting != null) TextButton({ vm.disconnectEd2kServers() }) { Text("Se déconnecter") }
                            else {
                                // never a less safe or unchecked server on its own (SV-11)
                                val first = (if (e.serversTable) tableRows.map { it.entry } else shown)
                                    .firstOrNull { ServerTrust.quarantine(it, servers) == null && verdict(it).level != ServerSafety.RISKY }
                                TextButton({ first?.let { vm.connectEd2k(it) } }, enabled = first != null) { Text("Se connecter") }
                            }
                            if (e.showServerMessages && state.messages.isNotEmpty()) TextButton({ showMessages = true }) { Text("Messages (${state.messages.size})") }
                        }
                    }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip({ vm.updateServerList() }, label = { Text("Mettre à jour") })
                AssistChip({ adding = true }, label = { Text("Ajouter") })
                AssistChip({ importer.launch("*/*") }, label = { Text("Importer server.met") })
                AssistChip({ exporter.launch("server.met") }, label = { Text("Exporter") })
                // SV-18, SV-24
                FilterChip(e.serversTable, { vm.updateEmule { it.copy(serversTable = !it.serversTable) } }, label = { Text("Tableau") })
                FilterChip(e.showRiskyServers, { vm.updateEmule { it.copy(showRiskyServers = !it.showRiskyServers) } }, label = { Text("Moins sûrs visibles") })
            }
            val alive = servers.count { it.lastSeen > 0 && it.fails == 0 }
            val riskyAll = servers.count { verdict(it).level == ServerSafety.RISKY }
            val waiting = servers.count { verdict(it).level != ServerSafety.RISKY && ServerTrust.quarantine(it, servers) != null }
            Text(
                "${servers.size} serveurs · $alive répondent" +
                    (if (waiting > 0) " · $waiting en quarantaine" else "") +
                    (if (riskyAll > 0) " · $riskyAll moins sûrs" else "") +
                    (if (e.lastListUpdate > 0) " · liste mise à jour le " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(e.lastListUpdate)) else "") +
                    (if (e.globalSearch) " · recherche globale active" else ""),
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedTextField(filter, { filter = it }, Modifier.fillMaxWidth().padding(horizontal = 12.dp), singleLine = true, placeholder = { Text("Filtrer (nom, adresse, description)") })
            // SV-23: by trust level.
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TrustFilter.entries.forEach { t -> FilterChip(trust == t, { trust = t }, label = { Text(t.label) }) }
            }
            // The list's sorts; the table sorts by its headers (every column, SV-20).
            if (!e.serversTable) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ServerSort.entries.forEach { s -> FilterChip(sort == s, { sort = s }, label = { Text(s.label) }) }
                }
            }
            val riskyShown = shown.count { verdict(it).level == ServerSafety.RISKY }
            if (riskyShown > 0) RiskyServersWarning(riskyShown)
        }
        if (e.serversTable) {
            serverTable(
                tableRows, tableScroll, ServerTableModel.Query(sort = column, descending = descending),
                flag = { vm.flag(it) },
                date = { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it * 1000)) },
                onSort = { c -> if (c == column) descending = !descending else { column = c; descending = ServerTableModel.defaultDescending(c) } },
                onOpen = { selected = it.entry },
            )
        } else {
            items(shown, key = { it.id }) { s ->
                ServerRow(s, vm.flag(s.host), inUse[s.id], wifiFav = s.id in e.wifiFavorites, mobileFav = s.id in e.mobileFavorites, ServerTrust.quarantine(s, servers), verdict(s)) { selected = s }
                HorizontalDivider()
            }
        }
    }

    selected?.let { s0 ->
        val s = servers.firstOrNull { it.id == s0.id } ?: s0
        ServerDialog(vm, s, inUse[s.id], s.id in e.wifiFavorites, s.id in e.mobileFavorites, ctx, ServerTrust.quarantine(s, servers), verdict(s), e.protectSharesOnRisky) { selected = null }
    }
    if (adding) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text("Ajouter un serveur") },
            text = {
                Column {
                    Text("Adresse:port, ou lien ed2k://|server|…|/ ; plusieurs liens ou lignes collés d'un coup sont tous ajoutés ; un lien ed2k://|serverlist|…|/ ajoute toute une liste.", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().padding(top = 8.dp), maxLines = 6, placeholder = { Text("176.123.5.89:4725") })
                }
            },
            confirmButton = {
                TextButton({
                    if (text.contains("|serverlist|", true)) vm.download(text.trim(), "liste de serveurs") else vm.addServer(text)
                    adding = false
                }, enabled = text.isNotBlank()) { Text("Ajouter") }
            },
            dismissButton = { TextButton({ adding = false }) { Text("Annuler") } },
        )
    }
    if (showMessages) {
        AlertDialog(
            onDismissRequest = { showMessages = false },
            title = { Text("Messages des serveurs") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { state.messages.reversed().forEach { Text(it, Modifier.padding(bottom = 6.dp)) } } },
            confirmButton = { TextButton({ showMessages = false }) { Text("Fermer") } },
        )
    }
}

@Composable
private fun LinkLine(kind: String, l: ServerLink) {
    Text("$kind : ${l.server.name}", fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Text(
        "${l.server.id} · " + (if (l.highId) "ID haute" else "ID basse (${l.clientId.toLong() and 0xFFFFFFFFL})") +
            " · ${Format.count(l.users.toLong())} utilisateurs · ${Format.count(l.files.toLong())} fichiers",
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun ServerRow(s: ServerEntry, flag: String, use: String?, wifiFav: Boolean, mobileFav: Boolean, quarantine: String?, safety: SafetyVerdict, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (s.static) Icon(Icons.Default.Star, "Statique", Modifier.padding(end = 4.dp), tint = MaterialTheme.colorScheme.primary)
                // SV-26: the level beside the name
                SafetyBadge(safety.level, Modifier.padding(end = 6.dp))
                Text(flag + s.name, fontWeight = if (use != null) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(
                listOfNotNull(
                    s.id,
                    if (s.users > 0) "${Format.count(s.users)} util." else null,
                    if (s.files > 0) "${Format.count(s.files)} fichiers" else null,
                    if (s.pingMs > 0) "${s.pingMs} ms" else null,
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                listOfNotNull(
                    "priorité ${s.priority.label}",
                    if (s.fails > 0) "${s.fails} échec(s)" else if (s.lastSeen > 0) "répond" else "jamais vérifié",
                    if (s.supportsObfuscation) "obfuscation" else null,
                    if (s.udpFlags and ServerEntry.UDP_FLAG_LARGEFILES != 0L) "fichiers > 4 Gio" else null,
                    if (wifiFav) "favori Wi-Fi" else null,
                    if (mobileFav) "favori mobile" else null,
                    if (s.forced) "utilisé malgré la quarantaine" else null,
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (quarantine != null) Text("Non utilisé : $quarantine", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            else if (safety.level == ServerSafety.RISKY) Text("Moins sûr : ${safety.reason}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            if (safety.signals.isNotEmpty()) {
                Text("Prudence : " + safety.signals.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = safetyColor(ServerSafety.CHECKING))
            }
        }
        if (use != null) Text(use, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun ServerDialog(
    vm: MainViewModel, s: ServerEntry, use: String?, wifiFav: Boolean, mobileFav: Boolean, ctx: android.content.Context, quarantine: String?,
    safety: SafetyVerdict, protectShares: Boolean, close: () -> Unit,
) {
    var confirmRemove by remember { mutableStateOf(false) }
    // SV-12, SV-14: the warning, before a connection or before automatic use.
    var risky by remember { mutableStateOf<RiskyAction?>(null) }
    val isRisky = safety.level == ServerSafety.RISKY
    AlertDialog(
        onDismissRequest = close,
        title = { Text(s.name) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                // SV-27: level, reason, source and signals
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Confiance : ", style = MaterialTheme.typography.bodyMedium)
                    SafetyBadge(safety.level)
                }
                safety.reason?.let { Text("Raison : $it", style = MaterialTheme.typography.bodySmall, color = if (isRisky) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface) }
                safety.source?.let { Text("Source : $it", style = MaterialTheme.typography.bodySmall) }
                safety.signals.forEach { Text("Prudence : $it", style = MaterialTheme.typography.bodySmall, color = safetyColor(ServerSafety.CHECKING)) }
                if (isRisky) Text(ServerTableModel.RISKS, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall)
                if (s.description.isNotEmpty() && s.description != safety.reason) Text(s.description, style = MaterialTheme.typography.bodySmall)
                Text(
                    listOfNotNull(
                        "Adresse : ${s.id} (UDP ${s.port + 4})",
                        "Utilisateurs : ${Format.count(s.users)}" + (if (s.maxUsers > 0) " / ${Format.count(s.maxUsers)}" else "") +
                            (if (s.lowIdUsers > 0) " (dont ${Format.count(s.lowIdUsers)} ID basses)" else ""),
                        "Fichiers : ${Format.count(s.files)}",
                        if (s.softFiles > 0 || s.hardFiles > 0) "Limites de fichiers partagés : ${s.softFiles} (douce) / ${s.hardFiles} (dure)" else null,
                        if (s.version.isNotEmpty()) "Version : ${s.version}" else null,
                        if (s.pingMs > 0) "Ping : ${s.pingMs} ms" else null,
                        "Origine : ${s.origin.label}",
                        quarantine?.let { "Non utilisé pour l'instant : $it" },
                        "Échecs de suite : ${s.fails}",
                        if (s.lastSeen > 0) "Dernière réponse : " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(s.lastSeen * 1000)) else null,
                    ).joinToString("\n"),
                    Modifier.padding(vertical = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (use != "principal") {
                    if (isRisky) TextButton({ risky = RiskyAction.CONNECT }) { Text("Se connecter à mes risques et périls", color = MaterialTheme.colorScheme.error) }
                    else TextButton({ vm.connectEd2k(s); close() }) { Text("Se connecter (serveur principal)") }
                }
                // SV-16: users and files now, whatever the level
                TextButton({ vm.askServerStatus(s.id); vm.copyMessage("Statut demandé à ${s.name}") }) { Text("Actualiser le statut") }
                val chosen = s.origin == fr.lillite.partage.ed2k.ServerOrigin.USER || s.static
                if (isRisky && chosen) {
                    Text("Tu l'as choisi : il est utilisé comme tes autres serveurs.", style = MaterialTheme.typography.bodySmall)
                } else if (isRisky && !s.forced) {
                    TextButton({ risky = RiskyAction.FORCE }) { Text(RiskyAction.FORCE.button, color = MaterialTheme.colorScheme.error) }
                } else if (isRisky) {
                    TextButton({ vm.setServerForced(s.id, false) }) { Text("Ne plus l'utiliser automatiquement") }
                } else if (quarantine != null && !s.forced) {
                    Text(
                        "Les serveurs appris d'un autre serveur, d'un lien ou d'une liste secondaire attendent d'avoir répondu deux fois, d'indexer des fichiers et de ne pas emprunter le nom d'un autre serveur : de faux serveurs espions ont existé sur eD2k.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    TextButton({ vm.setServerForced(s.id, true) }) { Text("L'utiliser quand même") }
                } else if (s.forced) {
                    TextButton({ vm.setServerForced(s.id, false) }) { Text("Remettre en quarantaine") }
                }
                Text("Priorité", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ServerPriority.entries.forEach { p -> FilterChip(s.priority == p, { vm.setServerPriority(s.id, p) }, label = { Text(p.label) }) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(s.static, { vm.setServerStatic(s.id, !s.static) }, label = { Text("Statique") })
                    FilterChip(wifiFav, { vm.setNetworkFavorite(s.id, mobile = false, on = !wifiFav) }, label = { Text("Favori Wi-Fi") })
                    FilterChip(mobileFav, { vm.setNetworkFavorite(s.id, mobile = true, on = !mobileFav) }, label = { Text("Favori mobile") })
                }
                TextButton({
                    ctx.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText("ed2k", "ed2k://|server|${s.host}|${s.port}|/"))
                    vm.copyMessage("Lien du serveur copié")
                }) { Text("Copier le lien ed2k") }
                TextButton({ vm.blockServer(s); close() }) { Text("Bloquer ce serveur") }
                TextButton({ confirmRemove = true }) { Text("Retirer de la liste") }
            }
        },
        confirmButton = { TextButton(close) { Text("Fermer") } },
    )
    risky?.let { a ->
        RiskyServerDialog(s.name, safety, a, protectShares, onConfirm = {
            when (a) {
                RiskyAction.CONNECT -> { vm.connectEd2k(s); close() }
                RiskyAction.FORCE -> vm.setServerForced(s.id, true)
            }
        }, onDismiss = { risky = null })
    }
    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Retirer ${s.name} ?") },
            text = { Text("Il pourra revenir par une mise à jour de la liste ; pour l'écarter pour de bon, bloque-le.") },
            confirmButton = { TextButton({ vm.removeServer(s.id); confirmRemove = false; close() }) { Text("Retirer") } },
            dismissButton = { TextButton({ confirmRemove = false }) { Text("Annuler") } },
        )
    }
}
