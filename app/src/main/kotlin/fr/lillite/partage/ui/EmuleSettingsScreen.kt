package fr.lillite.partage.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.ed2k.ServerList
import kotlin.math.roundToInt

/** Réglages › eMule: connection, servers, sharing and upload (the other sections arrive with their steps). */
@Composable
fun EmuleSettingsScreen(vm: MainViewModel) {
    val prefs by vm.settings.collectAsState()
    val e = prefs.emule
    var editing by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let { vm.addShareFolder(it) } }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Heading("Connexion")
        Switch2(
            "eMule en données mobiles",
            "Coupé par défaut : en 4G/5G l'opérateur donne presque toujours une ID basse (CGNAT), et eMule consomme du forfait en continu",
            e.onMobile,
        ) { v -> vm.updateEmule { it.copy(onMobile = v) } }

        Heading("Serveurs")
        Switch2("Connexion aux serveurs", "Désactivé : Kad seul", e.servers) { v -> vm.updateEmule { it.copy(servers = v) } }
        Switch2("Connexion automatique", "Au démarrage et après une coupure", e.autoConnect) { v -> vm.updateEmule { it.copy(autoConnect = v) } }
        Switch2("Serveurs favoris seulement", "Les connexions TCP n'utilisent que les serveurs statiques", e.favoritesOnly) { v -> vm.updateEmule { it.copy(favoritesOnly = v) } }
        Count("Serveurs secondaires en Wi-Fi", "Connexions en plus du serveur principal : sources et rappels de chacun", e.secondaryWifi) { v -> vm.updateEmule { it.copy(secondaryWifi = v) } }
        Count("Serveurs secondaires en données mobiles", "0 conseillé : chaque connexion garde la radio éveillée", e.secondaryMobile) { v -> vm.updateEmule { it.copy(secondaryMobile = v) } }
        Switch2("Recherche globale UDP", "Chaque recherche interroge tous les serveurs de la liste, pas seulement le serveur connecté", e.globalSearch) { v -> vm.updateEmule { it.copy(globalSearch = v) } }
        Switch2("Sources UDP sur tous les serveurs", "Demande les sources à chaque serveur toutes les 20 min et vérifie l'état de chacun", e.udpSources) { v -> vm.updateEmule { it.copy(udpSources = v) } }
        Switch2("Mise à jour de la liste au démarrage", "Depuis les annuaires ci-dessous, au plus toutes les 6 h", e.updateListOnStart) { v -> vm.updateEmule { it.copy(updateListOnStart = v) } }
        Clickable("Annuaires de serveurs (server.met)", e.listUrls.joinToString("\n").ifEmpty { "Aucun" }) { editing = "urls" }
        Switch2("Ajouter les serveurs annoncés", "Les serveurs connectés donnent la liste de leurs voisins", e.addAnnouncedServers) { v -> vm.updateEmule { it.copy(addAnnouncedServers = v) } }
        Count(
            "Retirer un serveur mort après",
            "Échecs de suite (0 = jamais) ; les serveurs statiques et ceux ajoutés par toi ne sont jamais retirés",
            e.maxServerFails, max = 20, unit = " échecs",
        ) { v -> vm.updateEmule { it.copy(maxServerFails = v) } }
        Clickable("Serveurs bloqués", e.blockedServers.joinToString(", ").ifEmpty { "Aucun (nom ou adresse, * pour n'importe quoi)" }) { editing = "blocked" }
        Switch2("Afficher les messages des serveurs", "Message de bienvenue et avertissements, dans l'onglet Serveurs", e.showServerMessages) { v -> vm.updateEmule { it.copy(showServerMessages = v) } }

        Heading("Partage")
        Text(
            "Tes téléchargements eMule terminés sont toujours partagés. Ajoute d'autres dossiers ici (lecture seule, l'appli n'y écrit rien).",
            Modifier.padding(horizontal = 16.dp),
            style = MaterialTheme.typography.bodySmall,
        )
        e.shareFolders.forEach { f ->
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(vm.shareFolderLabel(f), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                TextButton({ vm.removeShareFolder(f) }) { Text("Retirer") }
            }
        }
        TextButton({ picker.launch(null) }, Modifier.padding(horizontal = 8.dp)) { Text("Ajouter un dossier partagé") }
        Switch2("Sous-dossiers", "Partager aussi le contenu des sous-dossiers", e.shareSubfolders) { v -> vm.updateEmule { it.copy(shareSubfolders = v) } }
        Clickable(
            "Fichiers exclus",
            (listOf("intégrés : *.part, *.tmp, *.crdownload…") + e.shareExclude).joinToString(", "),
        ) { editing = "exclude" }
        Switch2(
            "Partager les fichiers en cours",
            "Les parties déjà vérifiées d'un téléchargement sont envoyées aux autres (comme eMule) : aide les fichiers rares",
            e.shareIncomplete,
        ) { v -> vm.updateEmule { it.copy(shareIncomplete = v) } }
        Switch2(
            "Hacher seulement sur chargeur",
            "Le calcul des empreintes MD4 et AICH lit chaque fichier en entier : le faire branché ménage la batterie",
            e.hashOnlyCharging,
        ) { v -> vm.updateEmule { it.copy(hashOnlyCharging = v) } }
        Clickable("Fichiers publiés par serveur", "${e.maxOffered} au plus (les plus demandés d'abord) ; les serveurs refusent les listes trop longues") { editing = "offered" }

        Heading("Envoi")
        Switch2("Envoi activé", "Désactivé : personne ne peut télécharger chez toi, et ton rang chez les autres baisse (crédits)", e.uploadEnabled) { v -> vm.updateEmule { it.copy(uploadEnabled = v) } }
        Switch2("Envoi en données mobiles", "Coupé par défaut : l'envoi consomme le forfait en continu", e.uploadOnMobile) { v -> vm.updateEmule { it.copy(uploadOnMobile = v) } }
        Clickable("Limite d'envoi en Wi-Fi", rateLabel(e.uploadLimitWifi)) { editing = "limitWifi" }
        Clickable("Limite d'envoi en données mobiles", rateLabel(e.uploadLimitMobile)) { editing = "limitMobile" }
        Count(
            "Slots d'envoi",
            if (e.uploadSlots == 0) "Automatique : un slot de plus tant que chacun dépasse 10 Ko/s, un de moins quand ils rampent" else "Nombre fixe de clients servis en même temps",
            e.uploadSlots, max = 20,
        ) { v -> vm.updateEmule { it.copy(uploadSlots = v) } }
        Clickable("Taille de la file d'attente", "${e.maxQueue} clients au plus") { editing = "queue" }
        Switch2("Compression", "Envoie compressé (zlib) quand le fichier s'y prête : texte, documents… pas les vidéos ni les archives", e.uploadCompression) { v -> vm.updateEmule { it.copy(uploadCompression = v) } }
        Switch2("Crédits", "Les clients qui t'ont envoyé des données passent devant dans ta file (système d'eMule)", e.credits) { v -> vm.updateEmule { it.copy(credits = v) } }

        Text(
            "Les autres rubriques (ports, Kad, sécurité…) arrivent avec leurs étapes.
            Modifier.padding(16.dp),
            style = MaterialTheme.typography.bodySmall,
        )
    }

    when (editing) {
        "urls" -> ListEditor(
            "Annuaires de serveurs",
            "Une adresse par ligne (fichiers server.met). La plupart n'existent qu'en HTTP : chaque serveur reçu est vérifié par UDP avant d'être utilisé.",
            e.listUrls,
            reset = ServerList.DEFAULT_URLS,
            close = { editing = null },
        ) { l -> vm.updateEmule { it.copy(listUrls = l.filter { u -> u.startsWith("http://") || u.startsWith("https://") }) } }
        "exclude" -> ListEditor(
            "Fichiers exclus",
            "Un motif par ligne : * remplace n'importe quel texte, ? un caractère (ex. : *.nfo, brouillon*). Les exclusions intégrées s'appliquent toujours.",
            e.shareExclude,
            reset = emptyList(),
            close = { editing = null },
        ) { l -> vm.updateEmule { it.copy(shareExclude = l) }; vm.rescanShared() }
        "limitWifi" -> NumberEditor("Limite d'envoi en Wi-Fi", "En Ko/s ; 0 = sans limite", e.uploadLimitWifi, { editing = null }) { v -> vm.updateEmule { it.copy(uploadLimitWifi = v) } }
        "limitMobile" -> NumberEditor("Limite d'envoi en données mobiles", "En Ko/s ; 0 = sans limite", e.uploadLimitMobile, { editing = null }) { v -> vm.updateEmule { it.copy(uploadLimitMobile = v) } }
        "queue" -> NumberEditor("Taille de la file d'attente", "Nombre de clients (eMule : 5000)", e.maxQueue, { editing = null }) { v -> vm.updateEmule { it.copy(maxQueue = v.coerceIn(10, 20_000)) } }
        "offered" -> NumberEditor("Fichiers publiés par serveur", "eMule en publie jusqu'à la limite annoncée par chaque serveur ; 2000 convient presque partout", e.maxOffered, { editing = null }) { v -> vm.updateEmule { it.copy(maxOffered = v.coerceIn(0, 20_000)) } }
        "blocked" -> ListEditor(
            "Serveurs bloqués",
            "Un nom ou une adresse par ligne ; * remplace n'importe quel texte (ex. : *spam*, 1.2.3.*).",
            e.blockedServers,
            reset = emptyList(),
            close = { editing = null },
        ) { l -> vm.updateEmule { it.copy(blockedServers = l) } }
    }
}

@Composable
private fun Heading(text: String) {
    HorizontalDivider()
    Text(text, Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun Switch2(title: String, summary: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!value) }.padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(value, onChange)
    }
}

@Composable
private fun Clickable(title: String, summary: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Count(title: String, summary: String, value: Int, max: Int = 10, unit: String = "", onChange: (Int) -> Unit) {
    var v by remember(value) { mutableFloatStateOf(value.toFloat()) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Text("${v.roundToInt()}$unit", style = MaterialTheme.typography.titleMedium)
        }
        Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Slider(v, { v = it }, valueRange = 0f..max.toFloat(), steps = max - 1, onValueChangeFinished = { onChange(v.roundToInt()) })
    }
}

@Composable
private fun ListEditor(title: String, help: String, current: List<String>, reset: List<String>, close: () -> Unit, save: (List<String>) -> Unit) {
    var text by remember { mutableStateOf(current.joinToString("\n")) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = {
            Column {
                Text(help, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().padding(top = 8.dp), minLines = 3)
                TextButton({ text = reset.joinToString("\n") }) { Text("Valeurs d'origine") }
            }
        },
        confirmButton = {
            TextButton({ save(text.lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct()); close() }) { Text("Enregistrer") }
        },
        dismissButton = { TextButton(close) { Text("Annuler") } },
    )
}

private fun rateLabel(kib: Int) = if (kib <= 0) "Sans limite" else "$kib Ko/s"

@Composable
private fun NumberEditor(title: String, help: String, current: Int, close: () -> Unit, save: (Int) -> Unit) {
    var text by remember { mutableStateOf(current.toString()) }
    val value = text.trim().toIntOrNull()
    AlertDialog(
        onDismissRequest = close,
        title = { Text(title) },
        text = {
            Column {
                Text(help, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    text, { text = it.filter(Char::isDigit).take(6) },
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                )
            }
        },
        confirmButton = { TextButton({ value?.let(save); close() }, enabled = value != null) { Text("Enregistrer") } },
        dismissButton = { TextButton(close) { Text("Annuler") } },
    )
}
