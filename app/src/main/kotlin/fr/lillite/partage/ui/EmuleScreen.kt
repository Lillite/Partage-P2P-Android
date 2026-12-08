package fr.lillite.partage.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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

private val SUB_TABS = listOf("Transferts", "Partagés", "Envois", "Serveurs", "Kad", "Clients", "Statistiques")

/** The eMule tab: a status banner always visible, then seven sub-tabs. */
@Composable
fun EmuleScreen(vm: MainViewModel, modifier: Modifier) {
    val state by vm.ed2kState.collectAsState()
    val settings by vm.settings.collectAsState()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var diagnostic by remember { mutableStateOf(false) }

    Column(modifier.fillMaxSize()) {
        StatusBanner(state, enabled = settings.ed2k) { diagnostic = true }
        PrimaryScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp) {
            SUB_TABS.forEachIndexed { i, name -> Tab(tab == i, { tab = i }, text = { Text(name) }) }
        }
        Box(Modifier.weight(1f)) {
            when (tab) {
                0 -> Ed2kTransfers(vm)
                1 -> Upcoming(
                    "Fichiers partagés",
                    "Dossiers partagés, hachage MD4 et AICH en arrière-plan (en charge seulement, réglable), priorités, spread bars et PowerShare.",
                    "étape 3",
                )
                2 -> Upcoming(
                    "Envois et file d'attente",
                    "Envois en cours, file d'attente avec score et rang, crédits de chaque client, slots automatiques.",
                    "étape 3",
                )
                3 -> ServersTab(vm, state)
                4 -> KadTab(state)
                5 -> Upcoming(
                    "Clients",
                    "Amis et slot ami, messages avec filtre anti-spam, clients bannis, fichiers partagés d'un client, fiche complète de chaque client.",
                    "étape 8",
                )
                else -> StatsTab(state)
            }
        }
    }

    if (diagnostic) ConnectionDiagnostic(state) { diagnostic = false }
}

@Composable
private fun StatusBanner(state: Ed2kState, enabled: Boolean, onClick: () -> Unit) {
    val (bg, title) = when {
        !enabled -> MaterialTheme.colorScheme.surfaceVariant to "eMule désactivé (Réglages › Réseaux et sources)"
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

/** Why the client is (or is not) reachable, and what fixes a low ID. */
@Composable
private fun ConnectionDiagnostic(state: Ed2kState, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Connexion eMule") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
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
                        "• Kad reste utilisable avec une ID basse grâce à un « buddy » (étape 5).",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = { TextButton(onClose) { Text("Fermer") } },
    )
}

@Composable
private fun Ed2kTransfers(vm: MainViewModel) {
    val all by vm.transfers.collectAsState()
    val list = all.filter { it.network == NetworkId.ED2K || it.network == NetworkId.KAD }
    var deleting by remember { mutableStateOf<TransferInfo?>(null) }
    var adding by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize()) {
        if (list.isEmpty()) {
            Text(
                "Aucun téléchargement eMule. Cherche un fichier dans l'onglet Recherche (filtre eMule) ou ajoute un lien ed2k avec le bouton +.",
                Modifier.padding(16.dp),
            )
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(list, key = { it.network.name + it.id }) { t ->
                    TransferRow(t, vm) { deleting = t }
                    HorizontalDivider()
                }
            }
        }
        FloatingActionButton({ adding = true }, Modifier.align(Alignment.BottomEnd).padding(16.dp)) {
            Icon(Icons.Default.Add, "Ajouter un lien ed2k")
        }
    }

    if (adding) {
        var text by remember { mutableStateOf("") }
        val links = text.lines().map { it.trim() }.filter { it.startsWith("ed2k://", ignoreCase = true) }
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text("Ajouter des liens ed2k") },
            text = { OutlinedTextField(text, { text = it }, label = { Text("ed2k://|file|… (un par ligne)") }, minLines = 3) },
            confirmButton = {
                TextButton({ links.forEach { vm.download(it) }; adding = false }, enabled = links.isNotEmpty()) {
                    Text(if (links.size > 1) "Ajouter ${links.size} liens" else "Ajouter")
                }
            },
            dismissButton = { TextButton({ adding = false }) { Text("Annuler") } },
        )
    }

    deleting?.let { t ->
        var files by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Retirer ce téléchargement ?") },
            text = {
                Column {
                    Text(t.name)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(files, { files = it })
                        Text("Supprimer aussi le fichier (définitif)")
                    }
                }
            },
            confirmButton = { TextButton({ vm.remove(t, files); deleting = null }) { Text("Retirer") } },
            dismissButton = { TextButton({ deleting = null }) { Text("Annuler") } },
        )
    }
}

@Composable
private fun ServersTab(vm: MainViewModel, state: Ed2kState) {
    val servers = vm.engines.ed2kServers
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Card(Modifier.fillMaxWidth().padding(16.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Text("Serveur principal", style = MaterialTheme.typography.labelMedium)
                    val s = state.server
                    if (s == null) {
                        Text(state.connecting?.let { "Connexion à ${it.name}…" } ?: "Aucun serveur connecté")
                    } else {
                        Text("${s.server.name} · ${if (s.highId) "ID haute" else "ID basse"}", fontWeight = FontWeight.SemiBold)
                        Text("${s.server.host}:${s.server.port}", style = MaterialTheme.typography.bodySmall)
                        Text("${s.users} utilisateurs · ${s.files} fichiers", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        item {
            Text(
                "${servers.size} serveurs connus (liste vérifiée le 8 déc. 2026). Serveurs secondaires, recherche et sources sur tous les serveurs, mise à jour automatique : étape 2.",
                Modifier.padding(horizontal = 16.dp),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        items(servers, key = { it.id }) { srv ->
            val current = state.server?.server?.id == srv.id
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(srv.name, fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${srv.host}:${srv.port}" + if (srv.checked) "" else " · non vérifié", style = MaterialTheme.typography.bodySmall)
                }
                if (current) Text("connecté", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                else OutlinedButton({ vm.connectEd2k(srv) }) { Text("Connecter") }
            }
            HorizontalDivider()
        }
    }
}

@Composable
private fun KadTab(state: Ed2kState) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        val k = state.kad
        if (k == null) {
            Text("Kad est désactivé ou pas encore démarré.")
        } else {
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors()) {
                Column(Modifier.padding(12.dp)) {
                    Text(if (k.firewalled) "Kad derrière un pare-feu" else "Kad ouvert", fontWeight = FontWeight.SemiBold)
                    Text("${k.contacts} contacts", style = MaterialTheme.typography.bodySmall)
                    state.ports.kad?.let { Text("Port UDP Kad : $it", style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
        Text(
            "À venir (étape 5) : publication de tes fichiers, buddy pour l'ID basse, test de pare-feu, recherches en cours, graphique des contacts, amorçage manuel.",
            Modifier.padding(top = 12.dp),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun StatsTab(state: Ed2kState) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("Session", fontWeight = FontWeight.SemiBold)
        Text("Réception : ${Format.rate(state.downRate)} · envoi : ${Format.rate(state.upRate)}")
        Text("Téléchargements : ${state.transfers}")
        Text("Ports : TCP ${state.ports.tcp} · UDP ${state.ports.udp}" + (state.ports.kad?.let { " · Kad $it" } ?: ""))
        state.portMapping?.let { Text(it) }
        state.externalAddress?.let { Text("Adresse publique : $it") }
        Text(
            "À venir (étape 8) : arbre complet des statistiques d'eMule (session et cumul, surcharge, clients par logiciel), graphiques sur 1 h, 24 h et 30 jours.",
            Modifier.padding(top = 12.dp),
            style = MaterialTheme.typography.bodySmall,
        )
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
