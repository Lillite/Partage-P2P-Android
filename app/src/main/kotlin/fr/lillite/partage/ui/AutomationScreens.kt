package fr.lillite.partage.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.RemoteDevice
import fr.lillite.partage.automation.Backups
import fr.lillite.partage.automation.ExternalCommands
import fr.lillite.partage.automation.Handovers
import fr.lillite.partage.bittorrent.BtSettingsCatalog
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.automation.AutoRule
import fr.lillite.partage.core.automation.AutoRules
import fr.lillite.partage.core.automation.NetworkRule
import fr.lillite.partage.core.automation.SettingsDiff
import fr.lillite.partage.core.backup.BackupRotation
import fr.lillite.partage.core.stats.TrafficHistory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.time.LocalDate
import java.util.Date

// Lot A (CF-63 to CF-68, CF-85 to CF-90): the pages of Réglages › Outils.

/** A friendlier name for a setting's path, when the catalog knows it. */
private fun settingLabel(path: String): String {
    if (path.startsWith("bt.")) BtSettingsCatalog.items.firstOrNull { it.key == path.removePrefix("bt.") }?.let { return it.label }
    return path
}

private fun dateTime(t: Long) = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(t))

// ---------------------------------------------------------------- CF-67, CF-68

@Composable
fun ChangedSettingsScreen(vm: MainViewModel) {
    val s by vm.settings.collectAsState()
    val center = vm.engines.automation
    val count by center.historyCount.collectAsState()
    var tab by remember { mutableIntStateOf(0) }
    var clear by remember { mutableStateOf(false) }
    val changes = remember(s) { center.changes(s) }
    val history = remember(s, count) { center.history.all() }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(tab == 0, { tab = 0 }, { Text("Ce que j'ai changé (${changes.size})") })
            FilterChip(tab == 1, { tab = 1 }, { Text("Historique (${history.size})") })
        }
        LazyColumn(Modifier.fillMaxSize()) {
            if (tab == 0) {
                item { ASmall("Les réglages qui ne sont plus à leur valeur d'origine. « Remettre » rend la valeur par défaut à ce seul réglage.") }
                if (changes.isEmpty()) item { ASmall("Tout est aux valeurs d'origine.") }
                items(changes, key = { "c:" + it.path }) { c ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(settingLabel(c.path), style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Origine : ${SettingsDiff.show(c.path, c.before)} · Maintenant : ${SettingsDiff.show(c.path, c.after)}",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton({ center.revert(c.path) }) { Text("Remettre") }
                    }
                }
            } else {
                item {
                    ASmall("Chaque modification de réglage, la plus récente en haut (1 000 au plus). Les mots de passe et clés n'y laissent aucune valeur.")
                    if (history.isNotEmpty()) TextButton({ clear = true }, Modifier.padding(horizontal = 8.dp)) { Text("Effacer l'historique") }
                }
                if (history.isEmpty()) item { ASmall("Aucune modification enregistrée pour l'instant.") }
                items(history.withIndex().toList(), key = { "h:" + it.index + ":" + it.value.at + it.value.path }) { (_, e) ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(settingLabel(e.path), style = MaterialTheme.typography.bodyMedium)
                            Text(
                                dateTime(e.at) + " · " + if (e.secret) "valeur masquée" else "${e.before ?: "—"} → ${e.after ?: "—"}",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (!e.secret) TextButton({ center.undo(e) }) { Text("Revenir") }
                    }
                }
            }
        }
    }
    if (clear) AlertDialog(
        onDismissRequest = { clear = false },
        title = { Text("Effacer l'historique ?") },
        text = { Text("Les réglages ne changent pas : seule la liste des modifications passées est effacée.") },
        confirmButton = { TextButton({ center.clearHistory(); clear = false }) { Text("Effacer") } },
        dismissButton = { TextButton({ clear = false }) { Text("Annuler") } },
    )
}

// ---------------------------------------------------------------- CF-63, CF-64

@Composable
fun FullBackupScreen(vm: MainViewModel) {
    val s by vm.settings.collectAsState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    var restoreUri by remember { mutableStateOf<Uri?>(null) }
    var restorePass by remember { mutableStateOf("") }
    var readParts by remember { mutableStateOf<Map<String, ByteArray>?>(null) }
    var schedPass by remember { mutableStateOf("") }
    var hasSchedPass by remember { mutableStateOf(Backups.hasSchedulePassword(ctx)) }
    val lastError by Backups.lastError.collectAsState()

    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val pw = password.toCharArray()
        busy = true
        scope.launch {
            note = withContext(Dispatchers.IO) {
                runCatching { Backups.exportTo(ctx, vm.engines, vm.settingsStore, uri, pw) }
                    .fold({ "Sauvegarde écrite. Garde bien le mot de passe : sans lui, elle ne peut pas être relue." }, { "Échec : " + (it.message ?: "erreur") })
            }
            pw.fill(' '); busy = false
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) { restoreUri = uri; restorePass = "" } }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        vm.update { it.copy(backupFolder = uri.toString()) }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ATitle("Sauvegarde complète en un fichier")
        ASmall(
            "Réglages, identité eMule, torrents et leur avancement, amis, conversations, notes, recherches enregistrées, souhaits, sites et leurs clés : " +
                "tout dans un seul fichier chiffré (AES-256) par ton mot de passe. Les fichiers téléchargés eux-mêmes n'y sont pas.",
        )
        // RS-71: the torrents index goes in too, as a consistent copy
        ASmall(pluralStringResource(fr.lillite.partage.R.plurals.sauvegarde_index, Backups.MAX_INDEX_MIB, Backups.MAX_INDEX_MIB))
        OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), label = { Text("Mot de passe (8 caractères min.)") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
        OutlinedTextField(confirm, { confirm = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), label = { Text("Le même, encore une fois") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
        Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ export.launch(BackupRotation.name(java.time.LocalDateTime.now())) }, enabled = !busy && password.length >= 8 && password == confirm) { Text("Exporter…") }
            OutlinedButton({ open.launch(arrayOf("*/*")) }, enabled = !busy) { Text("Restaurer…") }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp))
        note?.let { ASmall(it) }

        HorizontalDivider(Modifier.padding(top = 8.dp))
        ATitle("Sauvegarde automatique")
        listOf(0 to "Jamais", 1 to "Chaque jour", 7 to "Chaque semaine").forEach { (d, label) ->
            Row(Modifier.fillMaxWidth().selectable(s.backupEveryDays == d) { vm.update { it.copy(backupEveryDays = d) } }.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(s.backupEveryDays == d, null); Text(label, Modifier.padding(start = 8.dp))
            }
        }
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Dossier : " + if (s.backupFolder.isBlank()) "aucun" else Uri.decode(s.backupFolder.substringAfterLast('/')), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            TextButton({ folder.launch(null) }) { Text("Choisir…") }
        }
        ASmall(
            "Google Drive : sur beaucoup de téléphones, Drive ne se laisse pas choisir comme dossier (il apparaît grisé). Dans ce cas, garde un dossier du téléphone, " +
                "ou utilise « Exporter… » ci-dessus, qui propose Drive pour un fichier.",
        )
        Text("Garder les ${s.backupKeep} dernières", Modifier.padding(start = 16.dp, top = 8.dp), style = MaterialTheme.typography.titleSmall)
        Row(Modifier.padding(horizontal = 8.dp)) {
            listOf(3, 5, 10, 20, 30).forEach { n -> TextButton({ vm.update { it.copy(backupKeep = n) } }, enabled = s.backupKeep != n) { Text("$n") } }
        }
        ASmall("Seuls nos fichiers « partage-p2p-….ppsav » de ce dossier sont supprimés, jamais un autre.")
        OutlinedTextField(
            schedPass, { schedPass = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            label = { Text(if (hasSchedPass) "Mot de passe enregistré (le changer)" else "Mot de passe des sauvegardes automatiques") },
            singleLine = true, visualTransformation = PasswordVisualTransformation(),
            supportingText = { Text("Gardé chiffré par le coffre d'Android, jamais dans les réglages ni dans une sauvegarde.") },
        )
        Row(Modifier.padding(horizontal = 8.dp)) {
            TextButton({
                val pw = schedPass.toCharArray(); schedPass = ""
                scope.launch { withContext(Dispatchers.IO) { Backups.setSchedulePassword(ctx, pw) }; pw.fill(' '); hasSchedPass = true }
            }, enabled = schedPass.length >= 8) { Text("Enregistrer le mot de passe") }
            TextButton({
                busy = true
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { Backups.runIfDue(ctx, vm.engines, vm.settingsStore, force = true) }
                    note = if (ok) "Sauvegarde écrite dans le dossier." else "Échec : " + (Backups.lastError.value ?: "erreur")
                    busy = false
                }
            }, enabled = !busy && hasSchedPass && s.backupFolder.isNotBlank()) { Text("Sauvegarder maintenant") }
        }
        ASmall(
            (if (s.lastBackupAt > 0) "Dernière sauvegarde : " + dateTime(s.lastBackupAt) else "Aucune sauvegarde automatique pour l'instant.") +
                (lastError?.let { "\nDernière erreur : $it" } ?: ""),
        )
    }

    restoreUri?.let { uri ->
        AlertDialog(
            onDismissRequest = { restoreUri = null },
            title = { Text("Mot de passe de la sauvegarde") },
            text = { OutlinedTextField(restorePass, { restorePass = it }, singleLine = true, visualTransformation = PasswordVisualTransformation()) },
            confirmButton = {
                TextButton({
                    val pw = restorePass.toCharArray()
                    restoreUri = null; busy = true
                    scope.launch {
                        withContext(Dispatchers.IO) { runCatching { Backups.readFrom(ctx, uri, pw) } }
                            .onSuccess { readParts = it }.onFailure { note = "Échec : " + (it.message ?: "erreur") }
                        pw.fill(' '); busy = false
                    }
                }, enabled = restorePass.isNotEmpty()) { Text("Ouvrir") }
            },
            dismissButton = { TextButton({ restoreUri = null }) { Text("Annuler") } },
        )
    }
    readParts?.let { parts ->
        AlertDialog(
            onDismissRequest = { readParts = null },
            title = { Text("Restaurer cette sauvegarde ?") },
            text = { Text(Backups.summary(parts) + ".\n\nLes réseaux s'arrêtent, les données de ce téléphone sont remplacées par celles de la sauvegarde, puis l'appli redémarre.") },
            confirmButton = {
                TextButton({
                    readParts = null; busy = true
                    scope.launch {
                        // Restarted even after a partial failure: the networks are stopped and this run's stores are frozen.
                        withContext(Dispatchers.IO) { runCatching { Backups.restore(ctx, vm.engines, vm.settingsStore, parts) } }
                        withContext(Dispatchers.IO) { Backups.restart(ctx) }
                    }
                }) { Text("Restaurer") }
            },
            dismissButton = { TextButton({ readParts = null }) { Text("Annuler") } },
        )
    }
}

// ---------------------------------------------------------------- CF-65, CF-90

@Composable
fun HandoverScreen(vm: MainViewModel) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val progress by Handovers.progress.collectAsState()
    val pending by Handovers.pendingLink.collectAsState()
    var link by remember { mutableStateOf<String?>(null) }
    var withTransfers by remember { mutableStateOf(true) }
    var pasted by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmMove by remember { mutableStateOf<String?>(null) }
    DisposableEffect(Unit) { onDispose { Handovers.close() } }

    fun offer(mode: String) {
        error = null
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { Handovers.offer(ctx, vm.engines, vm.settingsStore, mode, withTransfers) } }
                .onSuccess { link = it }.onFailure { error = it.message }
        }
    }
    fun receive(l: String) {
        error = null
        Handovers.pendingLink.value = null
        scope.launch {
            val ok = withContext(Dispatchers.IO) { Handovers.receive(ctx, vm.engines, vm.settingsStore, l) }
            if (ok && !l.contains("&m=sync")) withContext(Dispatchers.IO) { Backups.restart(ctx) }
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        pending?.let { l ->
            // Literal addresses only (see Handover.isLocal): no name lookup here.
            val offer = remember(l) { fr.lillite.partage.core.backup.Handover.Offer.parse(l) }
            ATitle("Code reçu d'un autre appareil")
            if (offer == null) {
                ASmall("Ce code n'est pas valable : il doit venir d'un appareil du même réseau Wi-Fi.")
                TextButton({ Handovers.pendingLink.value = null }, Modifier.padding(horizontal = 8.dp)) { Text("Fermer") }
            } else {
                val sync = offer.mode == "sync"
                ASmall(
                    "Appareil : ${offer.host}\n" + if (sync) "Synchroniser avec cet appareil : amis, recherches enregistrées, souhaits, séries et réglages communs sont mis en commun, rien n'est retiré."
                    else "Récupérer tout depuis l'ancien téléphone : TOUTES les données de ce téléphone (réglages, identité eMule, amis, conversations, torrents) sont remplacées, puis l'appli redémarre.",
                )
                if (!sync) ASmall("Ne continue que si tu viens toi-même d'afficher ce code sur ton ancien téléphone. Un lien ouvert depuis une page web ou un message ne doit jamais servir ici.")
                Row(Modifier.padding(horizontal = 8.dp)) {
                    TextButton({ if (sync) receive(l) else confirmMove = l }) { Text(if (sync) "Synchroniser" else "Tout récupérer…") }
                    TextButton({ Handovers.pendingLink.value = null }) { Text("Ignorer") }
                }
            }
            HorizontalDivider()
        }
        ATitle("Passer à un nouveau téléphone")
        ASmall(
            "Sur l'ancien téléphone : « Montrer le code ». Sur le nouveau, connecté au même Wi-Fi : lis le code avec l'appareil photo. " +
                "Tout passe par le Wi-Fi de la maison, chiffré, sans serveur extérieur ; le code ne sert qu'une fois et s'éteint au bout de 15 minutes.",
        )
        Row(Modifier.fillMaxWidth().selectable(withTransfers) { withTransfers = !withTransfers }.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(withTransfers, null); Text("Avec les transferts en cours (les morceaux déjà reçus)", Modifier.padding(start = 8.dp))
        }
        Row(Modifier.padding(horizontal = 8.dp)) {
            TextButton({ offer("move") }) { Text("Montrer le code (ancien téléphone)") }
        }
        HorizontalDivider()
        ATitle("Synchroniser deux appareils")
        ASmall("Amis, recherches enregistrées, liste de souhaits, séries suivies et réglages communs (recherche, affichage). Les listes s'additionnent ; pour un réglage, le plus récent gagne.")
        Row(Modifier.padding(horizontal = 8.dp)) { TextButton({ offer("sync") }) { Text("Montrer le code de synchronisation") } }

        link?.let { l ->
            QrCode(l, Modifier.fillMaxWidth().height(260.dp).padding(16.dp))
            ASmall("Pas d'appareil photo ? Copie ce lien sur l'autre appareil :")
            SelectionContainer { Text(l, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall) }
            TextButton({ Handovers.close(); link = null }, Modifier.padding(horizontal = 8.dp)) { Text("Fermer le code") }
        }
        HorizontalDivider()
        ATitle("Coller un lien reçu")
        OutlinedTextField(pasted, { pasted = it.trim() }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), label = { Text("partagep2p://passage?…") }, singleLine = true)
        TextButton({ Handovers.pendingLink.value = pasted; pasted = "" }, Modifier.padding(horizontal = 8.dp), enabled = pasted.startsWith("partagep2p://passage?")) { Text("Continuer") }

        progress?.let { p ->
            HorizontalDivider()
            Text(p.text, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
            if (p.total > 0) LinearProgressIndicator({ (p.done.toFloat() / p.total).coerceIn(0f, 1f) }, Modifier.fillMaxWidth().padding(horizontal = 16.dp))
            p.error?.let { ASmall("Erreur : $it") }
        }
        error?.let { ASmall("Erreur : $it") }
    }
    confirmMove?.let { l ->
        AlertDialog(
            onDismissRequest = { confirmMove = null },
            title = { Text("Remplacer toutes les données de ce téléphone ?") },
            text = { Text("Réglages, identité eMule, amis, conversations, torrents, recherches et clés de ce téléphone sont remplacés par ceux de l'autre appareil. Ce qui est ici sans être là-bas est perdu.") },
            confirmButton = { TextButton({ confirmMove = null; receive(l) }) { Text("Remplacer") } },
            dismissButton = { TextButton({ confirmMove = null }) { Text("Annuler") } },
        )
    }
}

// ---------------------------------------------------------------- CF-66

@Composable
fun NetworkProfilesScreen(vm: MainViewModel) {
    val s by vm.settings.collectAsState()
    val center = vm.engines.automation
    var newProfile by remember { mutableStateOf(false) }
    var addRule by remember { mutableStateOf(false) }
    val location = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { addRule = true }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ATitle("Profils")
        ASmall("Un profil garde une partie des réglages (vitesses, eMule, BitTorrent…) tels qu'ils sont au moment où tu le crées, pour les remettre d'un coup.")
        s.profiles.forEach { p ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(p.name, Modifier.weight(1f))
                TextButton({ center.applyProfile(p.id, "à la main") }) { Text("Appliquer") }
                TextButton({ vm.update { it.copy(profiles = it.profiles.filterNot { x -> x.id == p.id }, networkRules = it.networkRules.map { r -> if (r.profile == p.id) r.copy(profile = "") else r }) } }) { Text("Supprimer") }
            }
        }
        TextButton({ newProfile = true }, Modifier.padding(horizontal = 8.dp)) { Text("Nouveau profil à partir des réglages actuels…") }
        HorizontalDivider()
        ATitle("Selon le réseau")
        val now by center.network.collectAsState()
        ASmall("Réseau actuel : " + center.label(now) + if (now.vpn) " (VPN actif)" else "")
        s.networkRules.forEach { r ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(matchLabel(r.match))
                    Text(
                        (s.profiles.firstOrNull { it.id == r.profile }?.name?.let { "Profil « $it »" } ?: "Aucun profil") + if (r.requireVpn) " · VPN exigé" else "",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton({ vm.update { it.copy(networkRules = it.networkRules - r) } }) { Text("Retirer") }
            }
        }
        TextButton({
            // The Wi-Fi name needs the location permission: asked only here, when a rule is added.
            location.launch(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION))
        }, Modifier.padding(horizontal = 8.dp)) { Text("Ajouter une règle…") }
        ASmall("Android ne donne le nom du Wi-Fi qu'avec l'autorisation de localisation. Sans elle, aucune règle Wi-Fi ne s'applique (un Wi-Fi sans nom n'est jamais pris pour un Wi-Fi public).")
    }
    if (newProfile) ProfileDialog(vm) { newProfile = false }
    if (addRule) NetworkRuleDialog(vm, center.currentSsid()) { addRule = false }
}

private fun matchLabel(m: String) = when {
    m.startsWith("wifi:") -> "Wi-Fi « ${m.removePrefix("wifi:")} »"
    m == "wifi-public" -> "Tout autre Wi-Fi (public)"
    m == "mobile" -> "Données mobiles"
    m == "ethernet" -> "Câble"
    else -> m
}

@Composable
private fun ProfileDialog(vm: MainViewModel, onClose: () -> Unit) {
    var name by remember { mutableStateOf("") }
    val groups = listOf(
        "bt.altSpeed" to "Vitesse réduite BitTorrent", "emule.altRates" to "Vitesse réduite eMule",
        "bt." to "Tous les réglages BitTorrent", "emule." to "Tous les réglages eMule",
        "wifiOnly" to "Wi-Fi uniquement", "chargingOnly" to "Uniquement sur chargeur", "vpnKillSwitch" to "Coupure si le VPN tombe",
    )
    var chosen by remember { mutableStateOf(setOf("bt.", "emule.")) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Nouveau profil") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(name, { name = it }, label = { Text("Nom (Maison, Travail…)") }, singleLine = true)
                Text("Réglages gardés, à leur valeur actuelle :", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
                groups.forEach { (k, label) ->
                    Row(Modifier.fillMaxWidth().selectable(k in chosen) { chosen = if (k in chosen) chosen - k else chosen + k }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(k in chosen, null); Text(label)
                    }
                }
            }
        },
        confirmButton = {
            TextButton({
                val p = vm.engines.automation.profileFromCurrent(name, chosen.toList())
                vm.update { it.copy(profiles = it.profiles + p) }
                onClose()
            }, enabled = name.isNotBlank() && chosen.isNotEmpty()) { Text("Créer") }
        },
        dismissButton = { TextButton(onClose) { Text("Annuler") } },
    )
}

@Composable
private fun NetworkRuleDialog(vm: MainViewModel, ssid: String?, onClose: () -> Unit) {
    val s by vm.settings.collectAsState()
    var match by remember { mutableStateOf(if (ssid != null) "wifi:$ssid" else "wifi-public") }
    var profile by remember { mutableStateOf(s.profiles.firstOrNull()?.id ?: "") }
    var vpn by remember { mutableStateOf(false) }
    val choices = listOfNotNull(ssid?.let { "wifi:$it" }, "wifi-public", "mobile", "ethernet")
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Règle réseau") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (ssid == null) Text("Nom du Wi-Fi actuel inconnu (pas de Wi-Fi ou autorisation refusée).", style = MaterialTheme.typography.bodySmall)
                choices.forEach { m ->
                    Row(Modifier.fillMaxWidth().selectable(match == m) { match = m }, verticalAlignment = Alignment.CenterVertically) { RadioButton(match == m, null); Text(matchLabel(m)) }
                }
                Text("Profil appliqué", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall)
                (listOf("" to "Aucun") + s.profiles.map { it.id to it.name }).forEach { (id, n) ->
                    Row(Modifier.fillMaxWidth().selectable(profile == id) { profile = id }, verticalAlignment = Alignment.CenterVertically) { RadioButton(profile == id, null); Text(n) }
                }
                Row(Modifier.fillMaxWidth().selectable(vpn) { vpn = !vpn }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(vpn, null); Text("Exiger un VPN : rien ne tourne sans lui sur ce réseau")
                }
            }
        },
        confirmButton = {
            TextButton({
                vm.update { it.copy(networkRules = it.networkRules.filterNot { r -> r.match == match } + NetworkRule(match, profile, vpn)) }
                onClose()
            }) { Text("Ajouter") }
        },
        dismissButton = { TextButton(onClose) { Text("Annuler") } },
    )
}

// ---------------------------------------------------------------- CF-86, CF-88

@Composable
fun AutoRulesScreen(vm: MainViewModel) {
    val s by vm.settings.collectAsState()
    var edit by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ATitle("Arrêter l'appli quand tout est fini")
        listOf(0 to "Non", 1 to "Quand tous les téléchargements sont finis", 2 to "Quand tout est fini et que chaque torrent a atteint le ratio").forEach { (v, label) ->
            Row(Modifier.fillMaxWidth().selectable(s.stopWhenDone == v) { vm.update { it.copy(stopWhenDone = v) } }.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(s.stopWhenDone == v, null); Text(label, Modifier.padding(start = 8.dp))
            }
        }
        if (s.stopWhenDone == 2) Row(Modifier.padding(horizontal = 8.dp)) {
            listOf(0.5f, 1f, 1.5f, 2f, 3f, 5f).forEach { r -> TextButton({ vm.update { it.copy(stopRatio = r) } }, enabled = s.stopRatio != r) { Text("ratio $r") } }
        }
        ASmall("Pour BitTorrent et eMule ensemble. Les transferts mis en pause à la main ne comptent pas. Ouvrir l'appli ne l'arrête jamais aussitôt : seulement après des téléchargements.")
        HorizontalDivider()
        ATitle("Règles « si… alors… »")
        if (s.autoRules.isEmpty()) ASmall("Aucune règle. Exemples : chargeur branché → vitesse maximale ; téléchargement fini → déplacer et partager ; batterie sous 20 % → profil économe.")
        s.autoRules.forEach { r ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    (r.name.ifBlank { "" }.let { if (it.isEmpty()) "" else "$it : " }) + AutoRules.describe(r) { id -> s.profiles.firstOrNull { it.id == id }?.name ?: id },
                    Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                )
                Switch(r.enabled, { v -> vm.update { it.copy(autoRules = it.autoRules.map { x -> if (x.id == r.id) x.copy(enabled = v) else x }) } })
                TextButton({ vm.update { it.copy(autoRules = it.autoRules.filterNot { x -> x.id == r.id }) } }) { Text("Retirer") }
            }
        }
        TextButton({ edit = true }, Modifier.padding(horizontal = 8.dp)) { Text("Nouvelle règle…") }
    }
    if (edit) RuleDialog(vm) { edit = false }
}

@Composable
private fun RuleDialog(vm: MainViewModel, onClose: () -> Unit) {
    val s by vm.settings.collectAsState()
    var trigger by remember { mutableStateOf("CHARGER_ON") }
    var value by remember { mutableStateOf("20") }
    var filter by remember { mutableStateOf("") }
    var action by remember { mutableStateOf("SPEED_MAX") }
    var target by remember { mutableStateOf("") }
    val ctx = LocalContext.current
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
            target = uri.toString()
        }
    }
    val needsValue = trigger == "BATTERY_BELOW" || trigger == "BATTERY_ABOVE" || trigger == "TIME"
    val number = if (trigger == "TIME") value.split(':').let { p -> (p.getOrNull(0)?.toIntOrNull() ?: -1) * 60 + (p.getOrNull(1)?.toIntOrNull() ?: 0) } else value.toIntOrNull() ?: -1
    val valueOk = !needsValue || (if (trigger == "TIME") number in 0..1439 else number in 1..99)
    val targetOk = when (action) { "PROFILE" -> s.profiles.any { it.id == target }; "MOVE_AND_SHARE" -> target.isNotBlank() && trigger == "DOWNLOAD_DONE"; else -> true }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Nouvelle règle") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Si…", style = MaterialTheme.typography.titleSmall)
                AutoRules.TRIGGERS.forEach { (k, label) ->
                    Row(Modifier.fillMaxWidth().selectable(trigger == k) {
                        trigger = k
                        if (k == "TIME") value = "02:00" else if (k.startsWith("BATTERY")) value = "20"
                        if (k != "DOWNLOAD_DONE" && action == "MOVE_AND_SHARE") { action = "NOTIFY"; target = "" }
                    }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(trigger == k, null); Text(label)
                    }
                }
                if (needsValue) OutlinedTextField(value, { value = it.take(5) }, label = { Text(if (trigger == "TIME") "Heure (HH:MM)" else "Seuil (%)") }, singleLine = true)
                if (trigger == "DOWNLOAD_DONE") OutlinedTextField(filter, { filter = it }, label = { Text("Seulement si le nom contient (facultatif)") }, singleLine = true)
                Text("Alors…", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall)
                AutoRules.ACTIONS.filterKeys { it != "MOVE_AND_SHARE" || trigger == "DOWNLOAD_DONE" }.forEach { (k, label) ->
                    Row(Modifier.fillMaxWidth().selectable(action == k) { action = k; target = "" }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(action == k, null); Text(label)
                    }
                }
                if (action == "PROFILE") {
                    if (s.profiles.isEmpty()) Text("Crée d'abord un profil (Profils et règles réseau).", style = MaterialTheme.typography.bodySmall)
                    s.profiles.forEach { p -> Row(Modifier.fillMaxWidth().selectable(target == p.id) { target = p.id }, verticalAlignment = Alignment.CenterVertically) { RadioButton(target == p.id, null); Text(p.name) } }
                }
                if (action == "MOVE_AND_SHARE") Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (target.isBlank()) "Aucun dossier" else Uri.decode(target.substringAfterLast('/')), Modifier.weight(1f))
                    TextButton({ folder.launch(null) }) { Text("Choisir…") }
                }
            }
        },
        confirmButton = {
            TextButton({
                val r = AutoRule(java.util.UUID.randomUUID().toString(), "", true, trigger, if (needsValue) number else 0, filter.trim(), action, target)
                vm.update { it.copy(autoRules = it.autoRules + r) }
                onClose()
            }, enabled = valueOk && targetOk) { Text("Ajouter") }
        },
        dismissButton = { TextButton(onClose) { Text("Annuler") } },
    )
}

// ---------------------------------------------------------------- CF-85

@Composable
fun TrafficScreen(vm: MainViewModel) {
    val traffic = vm.engines.automation.traffic
    var period by remember { mutableStateOf(TrafficHistory.Period.DAY) }
    var net by remember { mutableStateOf<TrafficHistory.Net?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(60_000); tick++ } }
    val today = LocalDate.now()
    val count = when (period) { TrafficHistory.Period.DAY -> 14; TrafficHistory.Period.WEEK -> 12; TrafficHistory.Period.MONTH -> 12; TrafficHistory.Period.YEAR -> 5 }
    val bars = remember(period, net, tick) { traffic.bars(period, today, count, net) }
    val summary = remember(tick) { traffic.monthSummary(today, Format::size) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ATitle("Bilan du mois")
        ASmall(summary)
        Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TrafficHistory.Period.entries.forEach { p -> FilterChip(period == p, { period = p }, { Text(p.label) }) }
        }
        Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(net == null, { net = null }, { Text("Les deux") })
            FilterChip(net == TrafficHistory.Net.BITTORRENT, { net = TrafficHistory.Net.BITTORRENT }, { Text("BitTorrent") })
            FilterChip(net == TrafficHistory.Net.ED2K, { net = TrafficHistory.Net.ED2K }, { Text("eMule") })
        }
        val wifi = MaterialTheme.colorScheme.primary
        val mobile = MaterialTheme.colorScheme.tertiary
        val other = MaterialTheme.colorScheme.outline
        ATitle("Reçu")
        TrafficBars(bars, { it.down }, wifi, mobile, other)
        ATitle("Envoyé")
        TrafficBars(bars, { it.up }, wifi, mobile, other)
        Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Legend(wifi, "Wi-Fi"); Legend(mobile, "Données mobiles"); Legend(other, "Autre")
        }
        HorizontalDivider()
        bars.asReversed().forEach { b ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)) {
                Text(periodLabel(period, b.from), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                Text(
                    "↓ ${Format.size(b.all.down)} (Wi-Fi ${Format.size(b.wifi.down)}, mobile ${Format.size(b.mobile.down)}) · ↑ ${Format.size(b.all.up)}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        ASmall("Compté depuis l'installation de cette version, toutes les minutes, jour par jour et selon la connexion utilisée.")
    }
}

private fun periodLabel(p: TrafficHistory.Period, d: LocalDate): String = when (p) {
    TrafficHistory.Period.DAY -> d.format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM", java.util.Locale.FRANCE))
    TrafficHistory.Period.WEEK -> "Semaine du " + d.format(java.time.format.DateTimeFormatter.ofPattern("d MMM", java.util.Locale.FRANCE))
    TrafficHistory.Period.MONTH -> d.format(java.time.format.DateTimeFormatter.ofPattern("MMMM yyyy", java.util.Locale.FRANCE))
    TrafficHistory.Period.YEAR -> d.year.toString()
}

@Composable
private fun TrafficBars(
    bars: List<TrafficHistory.Bar>,
    pick: (TrafficHistory.Total) -> Long,
    wifi: androidx.compose.ui.graphics.Color,
    mobile: androidx.compose.ui.graphics.Color,
    other: androidx.compose.ui.graphics.Color,
) {
    val max = bars.maxOfOrNull { pick(it.all) }?.coerceAtLeast(1L) ?: 1L
    Text("Maximum : " + Format.size(max), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.labelSmall)
    Canvas(Modifier.fillMaxWidth().height(120.dp).padding(horizontal = 16.dp, vertical = 4.dp)) {
        if (bars.isEmpty()) return@Canvas
        val slot = size.width / bars.size
        val w = slot * 0.7f
        bars.forEachIndexed { i, b ->
            var y = size.height
            listOf(pick(b.wifi) to wifi, pick(b.mobile) to mobile, pick(b.other) to other).forEach { (v, c) ->
                val h = size.height * v / max
                if (h > 0f) { drawRect(c, Offset(i * slot + (slot - w) / 2, y - h), Size(w, h)); y -= h }
            }
        }
    }
}

@Composable
private fun Legend(c: androidx.compose.ui.graphics.Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(10.dp)) { drawRect(c) }
        Text(label, Modifier.padding(start = 4.dp), style = MaterialTheme.typography.labelSmall)
    }
}

// ---------------------------------------------------------------- CF-87

@Composable
fun ExternalCommandScreen(vm: MainViewModel) {
    val s by vm.settings.collectAsState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { code = withContext(Dispatchers.IO) { ExternalCommands.code(ctx) } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Accepter les commandes de Tasker, Automate…", style = MaterialTheme.typography.bodyLarge)
                Text("Coupé par défaut. Chaque commande doit porter le code secret ci-dessous.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(s.externalCommands, { v ->
                vm.update { it.copy(externalCommands = v) }
                scope.launch {
                    withContext(Dispatchers.IO) {
                        if (v && ExternalCommands.code(ctx) == null) ExternalCommands.newCode(ctx)
                        ExternalCommands.setEnabled(ctx, v)
                    }
                    code = withContext(Dispatchers.IO) { ExternalCommands.code(ctx) }
                }
            })
        }
        if (s.externalCommands) {
            ATitle("Code secret")
            SelectionContainer { Text(code ?: "—", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleMedium) }
            TextButton({ scope.launch { code = withContext(Dispatchers.IO) { ExternalCommands.newCode(ctx) } } }, Modifier.padding(horizontal = 8.dp)) { Text("Changer le code (l'ancien ne marche plus)") }
        }
        ATitle("Comment s'en servir")
        ASmall(
            "Dans Tasker : action « Envoyer une intention » (Send Intent), cible « Broadcast Receiver ».\n" +
                "Action : ${ExternalCommands.ACTION}\n" +
                "Extras : code:<ton code>, commande:<pause | reprise | lien | profil | etat>, valeur:<le lien magnet ou ed2k, ou le nom du profil>\n\n" +
                "Dans Automate : bloc « Broadcast send », même action et mêmes extras.\n\n" +
                "Réponse : un broadcast ${ExternalCommands.ACTION_STATE} avec actifs, en_pause, termines, recu_octets_s, envoye_octets_s et resultat " +
                "(Tasker : évènement « Intention reçue »). Aucun nom de fichier n'en sort.\n\n" +
                "Pourquoi un code et pas une autorisation Android : Android ne laisse une appli demander une autorisation déclarée par une autre " +
                "que si elle l'inscrit dans son propre manifeste, ce que Tasker et Automate ne peuvent pas faire. Le code joue ce rôle.",
        )
    }
}

// ---------------------------------------------------------------- CF-89

@Composable
fun RemoteDevicesScreen(vm: MainViewModel) {
    val s by vm.settings.collectAsState()
    val pending by Handovers.pendingRemote.collectAsState()
    var open by remember { mutableStateOf<RemoteDevice?>(null) }
    var addName by remember { mutableStateOf("") }
    var addUrl by remember { mutableStateOf("") }
    open?.let { d -> RemoteWebView(d) { open = null }; return }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        pending?.let { l ->
            val u = l.toUri()
            val url = u.getQueryParameter("u").orEmpty()
            val name = u.getQueryParameter("n").orEmpty().ifBlank { "Autre appareil" }
            ATitle("Ajouter cet appareil ?")
            ASmall("$name · $url")
            Row(Modifier.padding(horizontal = 8.dp)) {
                TextButton({
                    if (remoteOk(url)) vm.update { it.copy(remoteDevices = it.remoteDevices.filterNot { d -> d.url == url } + RemoteDevice(name, url)) }
                    Handovers.pendingRemote.value = null
                }, enabled = remoteOk(url)) { Text("Ajouter") }
                TextButton({ Handovers.pendingRemote.value = null }) { Text("Ignorer") }
            }
            if (!remoteOk(url)) ASmall("Adresse refusée : seules les adresses du réseau local (http://192.168…, 10…) sont acceptées.")
            HorizontalDivider()
        }
        ATitle("Piloter un autre Partage P2P")
        ASmall(
            "Sur l'autre appareil (tablette, second téléphone) : Réglages › Application › Interface web, active-la puis « Montrer le code pour piloter ». " +
                "Lis le code avec l'appareil photo de celui-ci, ou entre son adresse. Son interface web s'ouvre ici, avec son mot de passe.",
        )
        if (s.remoteDevices.isEmpty()) ASmall("Aucun appareil.")
        s.remoteDevices.forEach { d ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(d.name)
                    Text(d.url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton({ open = d }, enabled = remoteOk(d.url)) { Text("Ouvrir") }
                TextButton({ vm.update { it.copy(remoteDevices = it.remoteDevices - d) } }) { Text("Retirer") }
            }
        }
        HorizontalDivider()
        ATitle("Ajouter à la main")
        OutlinedTextField(addName, { addName = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), label = { Text("Nom") }, singleLine = true)
        OutlinedTextField(addUrl, { addUrl = it.trim() }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), label = { Text("Adresse (http://192.168.1.20:8080)") }, singleLine = true)
        TextButton({
            vm.update { it.copy(remoteDevices = it.remoteDevices.filterNot { d -> d.url == addUrl } + RemoteDevice(addName.ifBlank { "Autre appareil" }, addUrl)) }
            addName = ""; addUrl = ""
        }, Modifier.padding(horizontal = 8.dp), enabled = remoteOk(addUrl)) { Text("Ajouter") }
    }
}

/** Only an http(s) literal address of the local network: the web interface is never reached over the Internet from here, nor through a name. */
internal fun remoteOk(url: String): Boolean = runCatching {
    val u = java.net.URI(url)
    (u.scheme == "http" || u.scheme == "https") && u.host != null && fr.lillite.partage.core.backup.Handover.isLocal(u.host.trim('[', ']'))
}.getOrDefault(false)

@Composable
private fun RemoteWebView(d: RemoteDevice, onClose: () -> Unit) {
    androidx.activity.compose.BackHandler(onBack = onClose)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(d.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            TextButton(onClose) { Text("Fermer") }
        }
        androidx.compose.ui.viewinterop.AndroidView(
            factory = { c ->
                val w = android.webkit.WebView(c)
                // The other device's web interface is a script page: it needs JavaScript. Only local
                // addresses are loaded (checked again on every navigation), no file access.
                // Explicit setter calls (CodeQL does not follow Kotlin property syntax on WebSettings).
                w.getSettings().setAllowContentAccess(false)
                w.getSettings().setAllowFileAccess(false)
                w.getSettings().setJavaScriptEnabled(true)
                w.getSettings().setDomStorageEnabled(true)
                w.webViewClient = object : android.webkit.WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: android.webkit.WebView, request: android.webkit.WebResourceRequest): Boolean =
                        !remoteOk(request.url.toString())

                    // Scripts, images and requests too: nothing leaves the local network.
                    override fun shouldInterceptRequest(view: android.webkit.WebView, request: android.webkit.WebResourceRequest): android.webkit.WebResourceResponse? =
                        if (remoteOk(request.url.toString())) null else android.webkit.WebResourceResponse("text/plain", "utf-8", 403, "Refusé", emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)))
                }
                if (remoteOk(d.url)) w.loadUrl(d.url)
                w
            },
            modifier = Modifier.fillMaxSize(),
            onRelease = { it.destroy() },
        )
    }
}

/** The QR code that lets another Partage P2P add this one (shown with the web interface settings). */
@Composable
fun PilotQr(addresses: List<String>) {
    var shown by remember { mutableStateOf(false) }
    TextButton({ shown = !shown }, Modifier.padding(horizontal = 8.dp), enabled = addresses.isNotEmpty()) {
        Text(if (shown) "Cacher le code" else "Montrer le code pour piloter depuis un autre Partage P2P")
    }
    if (shown) addresses.firstOrNull { remoteOk(it) }?.let { a ->
        val link = "partagep2p://piloter?u=" + Uri.encode(a) + "&n=" + Uri.encode(android.os.Build.MODEL.orEmpty())
        QrCode(link, Modifier.fillMaxWidth().height(240.dp).padding(16.dp))
        ASmall("Le code ne contient que l'adresse : le mot de passe de l'interface web reste demandé.")
    }
}

// ---------------------------------------------------------------- helpers

@Composable
private fun ATitle(text: String) {
    Text(text, Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun ASmall(text: String) {
    Text(text, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
