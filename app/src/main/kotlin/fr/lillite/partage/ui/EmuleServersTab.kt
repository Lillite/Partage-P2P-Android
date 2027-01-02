package fr.lillite.partage.ui

import fr.lillite.partage.R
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
import fr.lillite.partage.ed2k.ServerLinkChoice
import fr.lillite.partage.ed2k.ServerPriority
import fr.lillite.partage.ed2k.ServerRest
import fr.lillite.partage.ed2k.SafetyVerdict
import fr.lillite.partage.ed2k.ServerSafety
import fr.lillite.partage.ed2k.ServerTrust
import androidx.compose.runtime.produceState
import fr.lillite.partage.files.openToReplace
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

private enum class ServerSort(@androidx.annotation.StringRes private val labelRes: Int) {
    USERS(R.string.em_emuleserverstab_utilisateurs), FILES(R.string.em_emuleserverstab_fichiers), PING(R.string.em_emuleserverstab_ping), NAME(R.string.em_emuledownloads_nom), PRIORITY(R.string.em_emuledownloads_priorite);

    /** Lot L3: read in the app's language when shown. */
    val label: String get() = appText(labelRes)
}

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
    var allAlways by remember { mutableStateOf(false) }
    var allAuto by remember { mutableStateOf(false) }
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
        if (bytes != null) vm.importServerMet(bytes) else vm.copyMessage(appText(R.string.em_emuleserverstab_fichier_illisible))
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        runCatching { ctx.contentResolver.openToReplace(uri)?.use { it.write(vm.exportServerMet()) } ?: error(appText(R.string.zf_mvm_ecriture_impossible)) }
            .fold({ vm.copyMessage(appText(R.string.em_emuleserverstab_server_met_exporte)) }, { vm.copyMessage(appText(R.string.em_emuleserverstab_export_impossible, it.message)) })
    }

    val inUse = buildMap {
        state.server?.let { put(it.server.id, "principal") }
        state.secondary.forEach { put(it.server.id, "secondaire") }
        state.connecting?.let { put(it.id, "connexion…") }
    }
    // SV-38: the servers left alone, by id
    val resting = state.restingServers.associateBy { it.id }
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
        shown.map { ServerRow(it, verdict(it), inUse[it.id], it.id in resting) },
        ServerTableModel.Query(sort = column, descending = descending),
    )

    LazyColumn(Modifier.fillMaxSize().testTag("liste-serveurs")) {
        item {
            Card(Modifier.fillMaxWidth().padding(12.dp)) {
                Column(Modifier.padding(12.dp)) {
                    val p = state.server
                    when {
                        !state.running -> Text(appText(R.string.em_emuleserverstab_emule_demarre))
                        !e.servers -> Text(appText(R.string.em_emuleserverstab_serveurs_desactives_kad))
                        p == null -> Text(state.connecting?.let { appText(R.string.em_emuleserverstab_connexion2, it.name) } ?: appText(R.string.em_emuleserverstab_aucun_serveur_connecte))
                        else -> LinkLine(appText(R.string.em_emuleserverstab_principal), p)
                    }
                    state.secondary.forEach { LinkLine(appText(R.string.em_emuleserverstab_secondaire), it) }
                    // SV-17: a less safe server in use is always said, in red, with its reason.
                    (listOfNotNull(p) + state.secondary).map { it.server.id }.distinct()
                        .mapNotNull { id -> servers.firstOrNull { it.id == id } }
                        .filter { verdict(it).level == ServerSafety.RISKY }
                        .forEach { s ->
                            Text(
                                appText(R.string.em_emuleserverstab_connecte_serveur_moins, s.name, verdict(s).reason ?: appText(R.string.em_emuleserverstab_raison_inconnue)),
                                Modifier.padding(top = 4.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    if (state.running && e.servers) RestingServers(state.restingServers.filter { it.id !in inUse }, servers) { vm.retryServer(it) }
                    if (state.running && e.servers) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (p != null || state.connecting != null) TextButton({ vm.disconnectEd2kServers() }) { Text(appText(R.string.em_emuleserverstab_deconnecter)) }
                            else {
                                // never a less safe or unchecked server on its own (SV-11)
                                val first = (if (e.serversTable) tableRows.map { it.entry } else shown)
                                    .firstOrNull { it.link != ServerLinkChoice.NEVER && it.id !in resting && ServerTrust.quarantine(it, servers) == null && verdict(it).level != ServerSafety.RISKY }
                                TextButton({ first?.let { vm.connectEd2k(it) } }, enabled = first != null) { Text(appText(R.string.em_emuleserverstab_connecter)) }
                            }
                            if (e.showServerMessages && state.messages.isNotEmpty()) TextButton({ showMessages = true }) { Text(appText(R.string.em_emuleserverstab_messages, state.messages.size)) }
                        }
                    }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip({ vm.updateServerList() }, label = { Text(appText(R.string.em_emuleserverstab_mettre_jour)) })
                AssistChip({ adding = true }, label = { Text(appText(R.string.em_emuledownloads_ajouter)) })
                AssistChip({ importer.launch("*/*") }, label = { Text(appText(R.string.em_emuleserverstab_importer_server_met)) })
                // SV-40
                AssistChip({ allAlways = true }, label = { Text(appText(R.string.em_emuleserverstab_tous_toujours)) })
                if (servers.any { it.link != ServerLinkChoice.AUTO }) AssistChip({ allAuto = true }, label = { Text(appText(R.string.em_emuleserverstab_tous_automatique)) })
                AssistChip({ exporter.launch("server.met") }, label = { Text(appText(R.string.em_emuleserverstab_exporter)) })
                // SV-18, SV-24
                FilterChip(e.serversTable, { vm.updateEmule { it.copy(serversTable = !it.serversTable) } }, label = { Text(appText(R.string.em_emuleserverstab_tableau)) })
                FilterChip(e.showRiskyServers, { vm.updateEmule { it.copy(showRiskyServers = !it.showRiskyServers) } }, label = { Text(appText(R.string.em_emuleserverstab_moins_surs_visibles)) })
            }
            val alive = servers.count { it.lastSeen > 0 && it.fails == 0 }
            val riskyAll = servers.count { verdict(it).level == ServerSafety.RISKY }
            val waiting = servers.count { verdict(it).level != ServerSafety.RISKY && ServerTrust.quarantine(it, servers) != null }
            Text(
                appText(R.string.em_emuleserverstab_serveurs_repondent, servers.size, alive) +
                    (if (waiting > 0) appText(R.string.em_emuleserverstab_quarantaine, waiting) else "") +
                    (if (riskyAll > 0) appText(R.string.em_emuleserverstab_moins_surs, riskyAll) else "") +
                    (if (e.lastListUpdate > 0) appText(R.string.em_emuleserverstab_liste_mise_jour) + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(e.lastListUpdate)) else "") +
                    (if (e.globalSearch) appText(R.string.em_emuleserverstab_recherche_globale_active) else ""),
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedTextField(filter, { filter = it }, Modifier.fillMaxWidth().padding(horizontal = 12.dp), singleLine = true, placeholder = { Text(appText(R.string.em_emuleserverstab_filtrer_nom_adresse)) })
            // SV-23: by trust level.
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TrustFilter.entries.forEach { t -> FilterChip(trust == t, { trust = t }, label = { Text(trustLabel(t)) }) }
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
            itemsByKey(shown, key = { it.id }) { s ->
                ServerRow(s, vm.flag(s.host), inUse[s.id], wifiFav = s.id in e.wifiFavorites, mobileFav = s.id in e.mobileFavorites, ServerTrust.quarantine(s, servers), verdict(s), resting[s.id]) { selected = s }
                HorizontalDivider()
            }
        }
    }

    selected?.let { s0 ->
        val s = servers.firstOrNull { it.id == s0.id } ?: s0
        ServerDialog(vm, s, inUse[s.id], s.id in e.wifiFavorites, s.id in e.mobileFavorites, ctx, ServerTrust.quarantine(s, servers), verdict(s), e.protectSharesOnRisky, resting[s.id]) { selected = null }
    }
    if (adding) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text(appText(R.string.em_emuleserverstab_ajouter_serveur)) },
            text = {
                Column {
                    Text(appText(R.string.em_emuleserverstab_adresse_port_lien), style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().padding(top = 8.dp), maxLines = 6, placeholder = { Text("176.123.5.89:4725") })
                }
            },
            confirmButton = {
                TextButton({
                    if (text.contains("|serverlist|", true)) vm.download(text.trim(), appText(R.string.em_emuleserverstab_liste_serveurs)) else vm.addServer(text)
                    adding = false
                }, enabled = text.isNotBlank()) { Text(appText(R.string.em_emuledownloads_ajouter)) }
            },
            dismissButton = { TextButton({ adding = false }) { Text(appText(R.string.em_emuledownloads_annuler)) } },
        )
    }
    if (allAuto) {
        AlertDialog(
            onDismissRequest = { allAuto = false },
            title = { Text(appText(R.string.em_emuleserverstab_tous_automatique)) },
            text = { Text(appText(R.string.em_emuleserverstab_tous_automatique_aide)) },
            confirmButton = { TextButton({ vm.setAllServerLinks(false); allAuto = false }) { Text(appText(R.string.em_emuleserverstab_confirmer_automatique)) } },
            dismissButton = { TextButton({ allAuto = false }) { Text(appText(R.string.em_emuledownloads_annuler)) } },
        )
    }
    if (allAlways) {
        AlertDialog(
            onDismissRequest = { allAlways = false },
            title = { Text(appText(R.string.em_emuleserverstab_tous_toujours)) },
            text = { Text(appText(R.string.em_emuleserverstab_tous_toujours_aide)) },
            confirmButton = { TextButton({ vm.setAllServerLinks(true); allAlways = false }) { Text(appText(R.string.em_emuleserverstab_confirmer_tous)) } },
            dismissButton = { TextButton({ allAlways = false }) { Text(appText(R.string.em_emuledownloads_annuler)) } },
        )
    }
    if (showMessages) {
        AlertDialog(
            onDismissRequest = { showMessages = false },
            title = { Text(appText(R.string.em_emuleserverstab_messages_serveurs)) },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { state.messages.reversed().forEach { Text(it, Modifier.padding(bottom = 6.dp)) } } },
            confirmButton = { TextButton({ showMessages = false }) { Text(appText(R.string.em_emuledownloads_fermer)) } },
        )
    }
}

/** SV-38: the servers the app leaves alone, why, and until when; the list opens on request (it can be long). */
@Composable
private fun RestingServers(rests: List<ServerRest>, servers: List<ServerEntry>, retry: (String) -> Unit) {
    if (rests.isEmpty()) return
    var open by rememberSaveable { mutableStateOf(false) }
    TextButton({ open = !open }, Modifier.testTag("serveurs-au-repos")) { Text(appText(R.string.em_emuleserverstab_au_repos, rests.size)) }
    if (!open) return
    Text(appText(R.string.em_emuleserverstab_au_repos_aide), style = MaterialTheme.typography.bodySmall)
    rests.forEach { r ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(servers.firstOrNull { it.id == r.id }?.name ?: r.id, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(restText(r), style = MaterialTheme.typography.bodySmall)
            }
            TextButton({ retry(r.id) }) { Text(appText(R.string.em_emuleserverstab_reessayer)) }
        }
    }
}

/** SV-38: why a server is left alone, in its own words when it gave some, and when it is tried again. */
private fun restText(r: ServerRest): String {
    val why = appText(R.string.em_emuleserverstab_repos_raison, r.kind.label) + if (r.said.isEmpty()) "" else appText(R.string.em_emuleserverstab_repos_dit, r.said)
    val next = if (r.stopped) appText(R.string.em_emuleserverstab_repos_arret)
    else appText(R.string.em_emuleserverstab_repos_prochain, DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(r.until)))
    return "$why $next"
}

@Composable
private fun LinkLine(kind: String, l: ServerLink) {
    Text(appText(R.string.em_libelle_valeur, kind, l.server.name), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Text(
        "${l.server.id} · " + (if (l.highId) appText(R.string.em_emuleserverstab_haute) else appText(R.string.em_emuleserverstab_basse, l.clientId.toLong() and 0xFFFFFFFFL)) +
            appText(R.string.em_emuleserverstab_utilisateurs_fichiers, Format.count(l.users.toLong()), Format.count(l.files.toLong())),
        style = MaterialTheme.typography.bodySmall,
    )
}

/** SV-23: the trust chip in the app's language (TrustFilter keeps its French label for the JVM tests of the table). */
private fun trustLabel(t: TrustFilter): String = when (t) {
    TrustFilter.ALL -> appText(R.string.em_emuleserverstab_confiance_tous)
    TrustFilter.SAFE -> appText(R.string.em_emuleserverstab_confiance_surs)
    TrustFilter.CHECKING -> appText(R.string.em_emuleserverstab_confiance_verification)
    TrustFilter.RISKY -> appText(R.string.em_emuleserverstab_confiance_moins_surs)
}

/** The link in use, in the app's language: "principal", "secondaire" and "connexion…" are the ids the dialog compares (lot L3). */
private fun serverUseLabel(use: String): String = when (use) {
    "principal" -> appText(R.string.em_emuleserverstab_lien_principal)
    "secondaire" -> appText(R.string.em_emuleserverstab_lien_secondaire)
    "connexion…" -> appText(R.string.em_emuleserverstab_connexion)
    else -> use
}

@Composable
private fun ServerRow(s: ServerEntry, flag: String, use: String?, wifiFav: Boolean, mobileFav: Boolean, quarantine: String?, safety: SafetyVerdict, rest: ServerRest?, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (s.static) Icon(Icons.Default.Star, appText(R.string.em_emuleserverstab_statique), Modifier.padding(end = 4.dp), tint = MaterialTheme.colorScheme.primary)
                // SV-26: the level beside the name
                SafetyBadge(safety.level, Modifier.padding(end = 6.dp))
                Text(flag + s.name, fontWeight = if (use != null) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(
                listOfNotNull(
                    s.id,
                    if (s.users > 0) appText(R.string.em_emuleserverstab_util, Format.count(s.users)) else null,
                    if (s.files > 0) appText(R.string.em_emuleserverstab_fichiers2, Format.count(s.files)) else null,
                    if (s.pingMs > 0) "${s.pingMs} ms" else null,
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                listOfNotNull(
                    appText(R.string.em_emuleserverstab_priorite, s.priority.label),
                    if (s.fails > 0) appText(R.string.em_emuleserverstab_echec, s.fails) else if (s.lastSeen > 0) appText(R.string.em_emuleserverstab_repond) else appText(R.string.em_emuleserverstab_jamais_verifie),
                    if (s.supportsObfuscation) "obfuscation" else null,
                    if (s.udpFlags and ServerEntry.UDP_FLAG_LARGEFILES != 0L) appText(R.string.em_emuleserverstab_fichiers_gio) else null,
                    if (wifiFav) appText(R.string.em_emuleserverstab_favori) else null,
                    if (mobileFav) appText(R.string.em_emuleserverstab_favori_mobile) else null,
                    if (s.forced) appText(R.string.em_emuleserverstab_utilise_malgre_quarantaine) else null,
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (s.link != ServerLinkChoice.AUTO) Text(appText(R.string.em_emuleserverstab_choix_connexion, s.link.label), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            if (rest != null && use == null) Text(restText(rest), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            if (quarantine != null) Text(appText(R.string.em_emuleserverstab_non_utilise, quarantine), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            else if (safety.level == ServerSafety.RISKY) Text(appText(R.string.em_emuleserverstab_moins, safety.reason), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            if (safety.signals.isNotEmpty()) {
                Text(appText(R.string.em_emuleserverstab_prudence) + safety.signals.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = safetyColor(ServerSafety.CHECKING))
            }
        }
        if (use != null) Text(serverUseLabel(use), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun ServerDialog(
    vm: MainViewModel, s: ServerEntry, use: String?, wifiFav: Boolean, mobileFav: Boolean, ctx: android.content.Context, quarantine: String?,
    safety: SafetyVerdict, protectShares: Boolean, rest: ServerRest?, close: () -> Unit,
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
                    Text(appText(R.string.em_emuleserverstab_confiance), style = MaterialTheme.typography.bodyMedium)
                    SafetyBadge(safety.level)
                }
                safety.reason?.let { Text(appText(R.string.em_emuleserverstab_raison, it), style = MaterialTheme.typography.bodySmall, color = if (isRisky) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface) }
                safety.source?.let { Text(appText(R.string.em_emuleserverstab_source, it), style = MaterialTheme.typography.bodySmall) }
                safety.signals.forEach { Text(appText(R.string.em_emuleserverstab_prudence2, it), style = MaterialTheme.typography.bodySmall, color = safetyColor(ServerSafety.CHECKING)) }
                if (isRisky) Text(appText(R.string.em_emuleserverstable_risques), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall)
                if (s.description.isNotEmpty() && s.description != safety.reason) Text(s.description, style = MaterialTheme.typography.bodySmall)
                Text(
                    listOfNotNull(
                        appText(R.string.em_emuleserverstab_adresse_udp, s.id, s.port + 4),
                        appText(R.string.em_emuleserverstab_utilisateurs2, Format.count(s.users)) + (if (s.maxUsers > 0) " / ${Format.count(s.maxUsers)}" else "") +
                            (if (s.lowIdUsers > 0) appText(R.string.em_emuleserverstab_dont_basses, Format.count(s.lowIdUsers)) else ""),
                        appText(R.string.em_emuleserverstab_fichiers3, Format.count(s.files)),
                        if (s.softFiles > 0 || s.hardFiles > 0) appText(R.string.em_emuleserverstab_limites_fichiers_partages, s.softFiles, s.hardFiles) else null,
                        if (s.version.isNotEmpty()) appText(R.string.em_emuleserverstab_version, s.version) else null,
                        if (s.pingMs > 0) appText(R.string.em_emuleserverstab_ping2, s.pingMs) else null,
                        appText(R.string.em_emuleserverstab_origine, s.origin.label),
                        quarantine?.let { appText(R.string.em_emuleserverstab_non_utilise_instant, it) },
                        appText(R.string.em_emuleserverstab_echecs_suite, s.fails),
                        if (s.lastSeen > 0) appText(R.string.em_emuleserverstab_derniere_reponse) + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(s.lastSeen * 1000)) else null,
                    ).joinToString("\n"),
                    Modifier.padding(vertical = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (use != "principal") {
                    if (isRisky) TextButton({ risky = RiskyAction.CONNECT }) { Text(appText(R.string.em_emuleserverstab_connecter_mes_risques), color = MaterialTheme.colorScheme.error) }
                    else TextButton({ vm.connectEd2k(s); close() }) { Text(appText(R.string.em_emuleserverstab_connecter_serveur_principal)) }
                }
                // SV-30 to SV-34: the login to this server, whatever the number of the settings
                Text(appText(R.string.em_emuleserverstab_connexion_choix), style = MaterialTheme.typography.labelLarge)
                Row(Modifier.horizontalScroll(rememberScrollState()).testTag("choix-connexion-serveur"), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ServerLinkChoice.entries.forEach { c ->
                        FilterChip(s.link == c, { if (c == ServerLinkChoice.ALWAYS && isRisky && !s.forced) risky = RiskyAction.ALWAYS else vm.setServerLink(s.id, c) }, label = { Text(c.label) })
                    }
                }
                Text(appText(R.string.em_emuleserverstab_connexion_choix_aide), style = MaterialTheme.typography.bodySmall)
                // SV-38: left alone, with the reason the server gave
                if (rest != null && use == null) {
                    Text(restText(rest), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    TextButton({ vm.retryServer(s.id) }) { Text(appText(R.string.em_emuleserverstab_reessayer)) }
                }
                // SV-16: users and files now, whatever the level
                TextButton({ vm.askServerStatus(s.id); vm.copyMessage(appText(R.string.em_emuleserverstab_statut_demande, s.name)) }) { Text(appText(R.string.em_emuleserverstab_actualiser_statut)) }
                val chosen = s.origin == fr.lillite.partage.ed2k.ServerOrigin.USER || s.static
                if (isRisky && chosen) {
                    Text(appText(R.string.em_emuleserverstab_choisi_utilise_comme), style = MaterialTheme.typography.bodySmall)
                } else if (isRisky && !s.forced) {
                    TextButton({ risky = RiskyAction.FORCE }) { Text(RiskyAction.FORCE.button, color = MaterialTheme.colorScheme.error) }
                } else if (isRisky) {
                    TextButton({ vm.setServerForced(s.id, false) }) { Text(appText(R.string.em_emuleserverstab_plus_utiliser_automatiquement)) }
                } else if (quarantine != null && !s.forced) {
                    Text(
                        appText(R.string.em_emuleserverstab_serveurs_appris_autre),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    TextButton({ vm.setServerForced(s.id, true) }) { Text(appText(R.string.em_emuleserverstab_utiliser_quand_meme)) }
                } else if (s.forced) {
                    TextButton({ vm.setServerForced(s.id, false) }) { Text(appText(R.string.em_emuleserverstab_remettre_quarantaine)) }
                }
                Text(appText(R.string.em_emuledownloads_priorite), style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ServerPriority.entries.forEach { p -> FilterChip(s.priority == p, { vm.setServerPriority(s.id, p) }, label = { Text(p.label) }) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(s.static, { vm.setServerStatic(s.id, !s.static) }, label = { Text(appText(R.string.em_emuleserverstab_statique)) })
                    FilterChip(wifiFav, { vm.setNetworkFavorite(s.id, mobile = false, on = !wifiFav) }, label = { Text(appText(R.string.em_emuleserverstab_favori2)) })
                    FilterChip(mobileFav, { vm.setNetworkFavorite(s.id, mobile = true, on = !mobileFav) }, label = { Text(appText(R.string.em_emuleserverstab_favori_mobile2)) })
                }
                TextButton({
                    ctx.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText("ed2k", "ed2k://|server|${s.host}|${s.port}|/"))
                    vm.copyMessage(appText(R.string.em_emuleserverstab_lien_serveur_copie))
                }) { Text(appText(R.string.em_emulesharingtabs_copier_lien2)) }
                TextButton({ vm.blockServer(s); close() }) { Text(appText(R.string.em_emuleserverstab_bloquer_serveur)) }
                TextButton({ confirmRemove = true }) { Text(appText(R.string.em_emuleserverstab_retirer_liste)) }
            }
        },
        confirmButton = { TextButton(close) { Text(appText(R.string.em_emuledownloads_fermer)) } },
    )
    risky?.let { a ->
        RiskyServerDialog(s.name, safety, a, protectShares, onConfirm = {
            when (a) {
                RiskyAction.CONNECT -> { vm.connectEd2k(s); close() }
                RiskyAction.FORCE -> vm.setServerForced(s.id, true)
                RiskyAction.ALWAYS -> vm.setServerLink(s.id, ServerLinkChoice.ALWAYS, accepted = true)
            }
        }, onDismiss = { risky = null })
    }
    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text(appText(R.string.em_emuleserverstab_retirer, s.name)) },
            text = { Text(appText(R.string.em_emuleserverstab_pourra_revenir_mise)) },
            confirmButton = { TextButton({ vm.removeServer(s.id); confirmRemove = false; close() }) { Text(appText(R.string.em_emuledownloads_retirer)) } },
            dismissButton = { TextButton({ confirmRemove = false }) { Text(appText(R.string.em_emuledownloads_annuler)) } },
        )
    }
}
