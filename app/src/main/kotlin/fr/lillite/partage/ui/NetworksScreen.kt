package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import fr.lillite.partage.Indexer
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.bittorrent.Encryption
import fr.lillite.partage.core.EngineStatus

@Composable
fun NetworksScreen(vm: MainViewModel, modifier: Modifier) {
    val settings by vm.settings.collectAsState()
    val bt by vm.torrentStatus.collectAsState()
    val ed2k by vm.ed2kStatus.collectAsState()
    val link by vm.link.collectAsState()
    var addIndexer by remember { mutableStateOf(false) }
    var servers by remember { mutableStateOf(false) }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) {
        // RX-1: every network and each of its parts, with its state and a test, on its own page
        OutlinedButton({ vm.openSettings("allnetworks") }, Modifier.fillMaxWidth().padding(bottom = 6.dp)) { Text("Tous les réseaux : activer, voir l'état, vérifier") }
        Text("Connexion actuelle : " + when (link) {
            fr.lillite.partage.Link.WIFI -> "Wi-Fi ou réseau illimité"
            fr.lillite.partage.Link.MOBILE -> "données mobiles"
            fr.lillite.partage.Link.NONE -> "aucune"
        }, style = MaterialTheme.typography.bodyMedium)

        val localOk by vm.localNetwork.collectAsState()
        if (!localOk) {
            val ctx = androidx.compose.ui.platform.LocalContext.current
            Card(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Text("Accès au réseau local refusé", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
                    Text(
                        "Sans lui, Android 17 bloque l'ouverture automatique du port sur ta box (UPnP, NAT-PMP), les pairs sur le même Wi-Fi, " +
                            "la découverte locale et l'interface web. Internet fonctionne quand même, mais avec moins de pairs.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row {
                        TextButton({ (ctx as? fr.lillite.partage.MainActivity)?.askLocalNetwork() }) { Text("Autoriser") }
                        TextButton({
                            runCatching {
                                ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + ctx.packageName)))
                            }
                        }) { Text("Réglages de l'appli") }
                    }
                }
            }
        }
        StatusCard("BitTorrent", bt)
        StatusCard("eMule (eD2k + Kad)", ed2k)
        OutlinedButton({ servers = true }, Modifier.padding(vertical = 4.dp)) { Text("Choisir un serveur eD2k") }

        Section("Réseaux")
        Toggle("BitTorrent", settings.bittorrent) { v -> vm.update { it.copy(bittorrent = v) } }
        Toggle("eMule : serveurs eD2k", settings.ed2k) { v -> vm.update { it.copy(ed2k = v) } }
        Toggle("eMule : Kad (sans serveur)", settings.kad) { v -> vm.update { it.copy(kad = v) } }
        Text("Les changements de réseaux s'appliquent au prochain démarrage du service.", style = MaterialTheme.typography.bodySmall)

        Section("Connexion")
        Toggle("Wi-Fi uniquement (met en pause sur données mobiles)", settings.wifiOnly) { v -> vm.update { it.copy(wifiOnly = v) } }
        Toggle("Connexion instable : un téléchargement à la fois, moins de connexions", settings.poorLink) { v -> vm.update { it.copy(poorLink = v) } }
        Toggle("Ouvrir le pare-feu IPv6 de la box (UPnP, PCP) : ${vm.engines.ipv6Firewall.status}", settings.ipv6Firewall) { v ->
            vm.update { it.copy(ipv6Firewall = v) }
            vm.background { vm.engines.syncIpv6Firewall() }
        }

        Section("Sécurité")
        val bt = vm.btSettings()
        Toggle("Chiffrement BitTorrent obligatoire (moins de pairs)", bt.encryption == Encryption.REQUIRED) { v ->
            vm.updateBt { it.copy(encryption = if (v) Encryption.REQUIRED else Encryption.PREFERRED) }
        }
        Toggle("Mode anonyme BitTorrent (masque le client et la version)", bt.anonymousMode) { v -> vm.updateBt { it.copy(anonymousMode = v) } }
        Text(
            "Sur BitTorrent et eD2k, votre adresse IP est visible des pairs. Utilisez un VPN si vous voulez la masquer.",
            style = MaterialTheme.typography.bodySmall,
        )

        Section("Sources de recherche")
        Toggle("Internet Archive", settings.internetArchive) { v -> vm.update { it.copy(internetArchive = v) } }
        Toggle("PeerTube (Sepia Search)", settings.peertube) { v -> vm.update { it.copy(peertube = v) } }
        Text(
            "Les vidéos PeerTube se téléchargent par leur torrent, avec le serveur de la vidéo comme source permanente. " +
                "Pour chercher aussi sur un serveur PeerTube précis, ajoutez-le comme source ci-dessous.",
            style = MaterialTheme.typography.bodySmall,
        )
        val publics = vm.engines.publicSources().map { it.name }
        Toggle("Toutes les sources publiques (${publics.count { it !in settings.disabledSources }}/${publics.size})", publics.none { it in settings.disabledSources }) { v ->
            vm.update { it.copy(disabledSources = if (v) it.disabledSources - publics.toSet() else it.disabledSources + publics) }
        }
        Text(
            "Les moteurs DHT (BTDigg, BT4G, Bitsearch, TorrentKitty, FileMood, DaMagNet…) trouvent aussi ce qu'aucun site ne publie. " +
                "Les sites sans interface officielle sont lus comme des pages : si l'un change, il peut échouer sans gêner les autres.",
            style = MaterialTheme.typography.bodySmall,
        )
        vm.engines.publicSources().forEach { src ->
            Toggle(src.name, src.name !in settings.disabledSources) { v ->
                vm.update { it.copy(disabledSources = if (v) it.disabledSources - src.name else it.disabledSources + src.name) }
            }
        }
        settings.indexers.forEachIndexed { i, idx ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(idx.name + when (idx.kind) { "rss" -> " (RSS)"; "page" -> " (page web)"; "bitmagnet" -> " (bitmagnet)"; "peertube" -> " (PeerTube)"; else -> "" }, Modifier.weight(1f))
                Switch(idx.enabled, { v -> vm.update { s -> s.copy(indexers = s.indexers.toMutableList().also { it[i] = idx.copy(enabled = v) }) } })
                IconButton({ vm.update { s -> s.copy(indexers = s.indexers.filterIndexed { j, _ -> j != i }) } }) { Icon(Icons.Default.Delete, "Supprimer") }
            }
        }
        OutlinedButton({ addIndexer = true }) { Text("Ajouter un indexeur Torznab (Jackett, Prowlarr…), un flux RSS, un serveur PeerTube ou un site") }
    }

    if (addIndexer) {
        var name by remember { mutableStateOf("") }
        var url by remember { mutableStateOf("") }
        var key by remember { mutableStateOf("") }
        var kind by remember { mutableStateOf("torznab") }
        val templated = kind == "rss" || kind == "page"
        val valid = name.isNotBlank() && fr.lillite.partage.core.LocalHosts.allowedUrl(url) && (!templated || url.contains("{q}"))
        AlertDialog(
            onDismissRequest = { addIndexer = false },
            title = { Text("Nouvelle source") },
            text = {
                Column {
                    listOf(
                        "torznab" to "API Torznab", "bitmagnet" to "Serveur bitmagnet (chez toi)",
                        "rss" to "Flux RSS de recherche", "page" to "Page de résultats avec liens magnet",
                        "peertube" to "Serveur PeerTube",
                    ).forEach { (k, label) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(kind == k, { kind = k })
                            Text(label)
                        }
                    }
                    OutlinedTextField(name, { name = it }, label = { Text("Nom") }, singleLine = true)
                    OutlinedTextField(url, { url = it.trim() }, label = { Text(when {
                        templated -> "Adresse avec {q} à la place des mots" + (if (kind == "page") " ({p} : page)" else "")
                        kind == "bitmagnet" -> "Adresse du serveur bitmagnet (http://192.168.x.x:3333…)"
                        kind == "peertube" -> "Adresse du serveur PeerTube (https://…)"
                        else -> "Adresse de l'API Torznab (https://… ou http:// en réseau local)"
                    }) }, singleLine = true)
                    if (kind == "bitmagnet") Text(
                        "bitmagnet indexe le DHT en continu sur un PC ou un NAS : l'appli l'interroge comme un moteur de plus.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (url.isNotEmpty() && !fr.lillite.partage.core.LocalHosts.allowedUrl(url)) Text(
                        "Adresse en https:// obligatoire sur Internet ; http:// seulement pour un appareil de ton réseau (192.168.x.x, 10.x.x.x, nom.local…) ou un site I2P (nom.i2p, passé par le routeur I2P).",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                    )
                    if (kind == "torznab") OutlinedTextField(key, { key = it.trim() }, label = { Text("Clé API") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                    if (kind == "torznab") Text(
                        "Où trouver la clé : Jackett l'affiche en haut de son tableau de bord (« API Key ») ; " +
                            "Prowlarr dans Settings › General › Security › API Key. L'adresse Torznab d'un indexeur se copie avec son bouton « Copy Torznab Feed » (Jackett).",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
            confirmButton = {
                TextButton({ vm.update { it.copy(indexers = it.indexers + Indexer(name.trim(), url, key, kind = kind)) }; addIndexer = false }, enabled = valid) { Text("Ajouter") }
            },
            dismissButton = { TextButton({ addIndexer = false }) { Text("Annuler") } },
        )
    }

    if (servers) {
        AlertDialog(
            onDismissRequest = { servers = false },
            title = { Text("Serveurs eD2k") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    vm.engines.ed2kServers.candidates().forEach { s ->
                        TextButton({ vm.connectEd2k(s); servers = false }, Modifier.fillMaxWidth()) {
                            Text("${s.name} · ${s.host}:${s.port}" + if (s.lastSeen > 0 && s.fails == 0) "" else " (non vérifié)")
                        }
                    }
                }
            },
            confirmButton = { TextButton({ servers = false }) { Text("Fermer") } },
        )
    }
}

@Composable
private fun StatusCard(title: String, status: EngineStatus) {
    Card(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(status.headline)
            status.details.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun Section(title: String) {
    HorizontalDivider(Modifier.padding(top = 12.dp))
    Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(vertical = 8.dp))
}

@Composable
private fun Toggle(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        HelpButton(label)
        Switch(value, onChange)
    }
}
