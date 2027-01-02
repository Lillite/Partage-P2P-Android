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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.RemoteDevice
import fr.lillite.partage.automation.BackupNotices
import fr.lillite.partage.automation.Backups
import fr.lillite.partage.automation.ExternalCommands
import fr.lillite.partage.automation.HandoverArrival
import fr.lillite.partage.automation.Handovers
import fr.lillite.partage.automation.Restores
import fr.lillite.partage.bittorrent.BtSettingsCatalog
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.automation.AutoRule
import fr.lillite.partage.core.automation.AutoRules
import fr.lillite.partage.core.automation.NetworkRule
import fr.lillite.partage.core.automation.SettingsDiff
import fr.lillite.partage.core.backup.BackupRotation
import fr.lillite.partage.core.stats.TrafficHistory
import fr.lillite.partage.i18n.appText
import fr.lillite.partage.security.findActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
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
            FilterChip(tab == 0, { tab = 0 }, { Text(appText(R.string.auto_ecran_change, changes.size)) })
            FilterChip(tab == 1, { tab = 1 }, { Text(appText(R.string.auto_ecran_historique, history.size)) })
        }
        LazyColumn(Modifier.fillMaxSize()) {
            if (tab == 0) {
                item { ASmall(appText(R.string.auto_ecran_reglages_sont_plus)) }
                if (changes.isEmpty()) item { ASmall(appText(R.string.auto_ecran_tout_valeurs_origine)) }
                items(changes, key = { "c:" + it.path }) { c ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(settingLabel(c.path), style = MaterialTheme.typography.bodyMedium)
                            Text(
                                appText(R.string.auto_ecran_origine_maintenant, SettingsDiff.show(c.path, c.before), SettingsDiff.show(c.path, c.after)),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton({ center.revert(c.path) }) { Text(appText(R.string.auto_ecran_remettre)) }
                    }
                }
            } else {
                item {
                    ASmall(appText(R.string.auto_ecran_chaque_modification_reglage))
                    if (history.isNotEmpty()) TextButton({ clear = true }, Modifier.padding(horizontal = 8.dp)) { Text(appText(R.string.auto_ecran_effacer_historique)) }
                }
                if (history.isEmpty()) item { ASmall(appText(R.string.auto_ecran_aucune_modification_enregistree)) }
                items(history.withIndex().toList(), key = { "h:" + it.index + ":" + it.value.at + it.value.path }) { (_, e) ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(settingLabel(e.path), style = MaterialTheme.typography.bodyMedium)
                            Text(
                                dateTime(e.at) + " · " + if (e.secret) appText(R.string.auto_ecran_valeur_masquee) else "${e.before ?: "—"} → ${e.after ?: "—"}",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (!e.secret) TextButton({ center.undo(e) }) { Text(appText(R.string.auto_ecran_revenir)) }
                    }
                }
            }
        }
    }
    if (clear) AlertDialog(
        onDismissRequest = { clear = false },
        title = { Text(appText(R.string.auto_ecran_effacer_historique2)) },
        text = { Text(appText(R.string.auto_ecran_reglages_changent_seule)) },
        confirmButton = { TextButton({ center.clearHistory(); clear = false }) { Text(appText(R.string.fichiers_ecran_effacer)) } },
        dismissButton = { TextButton({ clear = false }) { Text(appText(R.string.outils_ecran_annuler)) } },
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
    var readParts by remember { mutableStateOf<fr.lillite.partage.core.backup.BackupContent?>(null) }
    var schedPass by remember { mutableStateOf("") }
    var hasSchedPass by remember { mutableStateOf(Backups.hasSchedulePassword(ctx)) }
    val state by BackupNotices.state(ctx).collectAsState()
    // the opened backup holds files: gone with the page
    DisposableEffect(Unit) { onDispose { readParts?.close() } }

    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val pw = password.toCharArray()
        busy = true
        scope.launch {
            note = withContext(Dispatchers.IO) {
                runCatching { Backups.exportTo(ctx, vm.engines, vm.settingsStore, uri, pw) }
                    .fold({ missing ->
                        if (missing.isEmpty()) appText(R.string.auto_ecran_sauvegarde_ecrite_garde) else appText(R.string.prot_secours_sauvegarde_partielle, Backups.lacks(missing))
                    }, { appText(R.string.auto_ecran_echec) + (it.message ?: appText(R.string.auto_ecran_erreur)) })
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
        ATitle(appText(R.string.auto_ecran_sauvegarde_complete_fichier))
        ASmall(
            appText(R.string.auto_ecran_reglages_identite_emule),
        )
        // RS-71: the torrents index goes in too, as a consistent copy
        ASmall(pluralStringResource(fr.lillite.partage.R.plurals.sauvegarde_index, Backups.MAX_INDEX_MIB, Backups.MAX_INDEX_MIB))
        OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), label = { Text(appText(R.string.auto_ecran_mot_passe_caracteres)) }, singleLine = true, visualTransformation = PasswordVisualTransformation())
        OutlinedTextField(confirm, { confirm = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), label = { Text(appText(R.string.auto_ecran_meme_encore_fois)) }, singleLine = true, visualTransformation = PasswordVisualTransformation())
        Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ export.launch(BackupRotation.name(java.time.LocalDateTime.now())) }, enabled = !busy && password.length >= 8 && password == confirm) { Text(appText(R.string.auto_ecran_exporter)) }
            OutlinedButton({ open.launch(arrayOf("*/*")) }, enabled = !busy) { Text(appText(R.string.auto_ecran_restaurer)) }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp))
        note?.let { ASmall(it) }
        state.checked?.let { ASmall(Backups.checked(ctx, it)) }
        if (state.waiting) {
            ASmall(appText(R.string.panne_restauration_partielle) + "\n" + appText(R.string.panne_restauration_attend))
            TextButton({ scope.launch(Dispatchers.IO) { Backups.restart(ctx) } }, Modifier.padding(horizontal = 8.dp)) { Text(appText(R.string.ui_allnetworksscreen_redemarrer)) }
        }
        if (state.missing.isNotEmpty()) {
            ASmall(appText(R.string.panne_restauration_partielle) + "\n" + BackupNotices.missingText(state.missing))
            TextButton({ scope.launch(Dispatchers.IO) { BackupNotices.missingSeen(ctx) } }, Modifier.padding(horizontal = 8.dp)) { Text(appText(R.string.panne_restauration_vu)) }
        }

        HorizontalDivider(Modifier.padding(top = 8.dp))
        ATitle(appText(R.string.auto_ecran_sauvegarde_automatique))
        listOf(0 to appText(R.string.auto_ecran_jamais), 1 to appText(R.string.auto_ecran_chaque_jour), 7 to appText(R.string.auto_ecran_chaque_semaine)).forEach { (d, label) ->
            Row(Modifier.fillMaxWidth().selectable(s.backupEveryDays == d) { vm.update { it.copy(backupEveryDays = d) } }.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(s.backupEveryDays == d, null); Text(label, Modifier.padding(start = 8.dp))
            }
        }
        // PN-24: on, but nothing can be written yet
        if (s.backupEveryDays > 0 && (s.backupFolder.isBlank() || !hasSchedPass)) {
            ASmall(appText(if (!s.backupFolder.isBlank()) R.string.sauvegarde_manque_mdp else if (hasSchedPass) R.string.sauvegarde_manque_dossier else R.string.sauvegarde_manque_tout))
        }
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(appText(R.string.auto_ecran_dossier) + if (s.backupFolder.isBlank()) appText(R.string.auto_ecran_aucun) else Uri.decode(s.backupFolder.substringAfterLast('/')), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            TextButton({ folder.launch(null) }) { Text(appText(R.string.auto_ecran_choisir)) }
        }
        ASmall(
            appText(R.string.auto_ecran_google_drive_beaucoup),
        )
        Text(appText(R.string.auto_ecran_garder_dernieres, s.backupKeep), Modifier.padding(start = 16.dp, top = 8.dp), style = MaterialTheme.typography.titleSmall)
        Row(Modifier.padding(horizontal = 8.dp)) {
            listOf(3, 5, 10, 20, 30).forEach { n -> TextButton({ vm.update { it.copy(backupKeep = n) } }, enabled = s.backupKeep != n) { Text("$n") } }
        }
        ASmall(appText(R.string.auto_ecran_seuls_nos_fichiers))
        OutlinedTextField(
            schedPass, { schedPass = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            label = { Text(if (hasSchedPass) appText(R.string.auto_ecran_mot_passe_enregistre) else appText(R.string.auto_ecran_mot_passe_sauvegardes)) },
            singleLine = true, visualTransformation = PasswordVisualTransformation(),
            supportingText = { Text(appText(R.string.auto_ecran_garde_chiffre_coffre)) },
        )
        Row(Modifier.padding(horizontal = 8.dp)) {
            TextButton({
                val pw = schedPass.toCharArray()
                scope.launch {
                    if (vm.saving { Backups.setSchedulePassword(ctx, pw) } != null) {
                        hasSchedPass = true
                        schedPass = ""
                    }
                    pw.fill(' ')
                }
            }, enabled = schedPass.length >= 8) { Text(appText(R.string.auto_ecran_enregistrer_mot_passe)) }
            TextButton({
                busy = true
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { Backups.runIfDue(ctx, vm.engines, vm.settingsStore, force = true) }
                    note = if (ok) appText(R.string.auto_ecran_sauvegarde_ecrite_dossier) else appText(R.string.auto_ecran_echec) + (BackupNotices.state(ctx).value.error ?: appText(R.string.auto_ecran_erreur))
                    busy = false
                }
            }, enabled = !busy && hasSchedPass && s.backupFolder.isNotBlank()) { Text(appText(R.string.auto_ecran_sauvegarder_maintenant)) }
        }
        ASmall(
            (if (s.lastBackupAt > 0) appText(R.string.auto_ecran_derniere_sauvegarde) + dateTime(s.lastBackupAt) else appText(R.string.auto_ecran_aucune_sauvegarde_automatique)) +
                (state.error?.let { appText(R.string.auto_ecran_derniere_erreur, it) } ?: ""),
        )
    }

    restoreUri?.let { uri ->
        AlertDialog(
            onDismissRequest = { restoreUri = null },
            title = { Text(appText(R.string.auto_ecran_mot_passe_sauvegarde)) },
            text = { OutlinedTextField(restorePass, { restorePass = it }, singleLine = true, visualTransformation = PasswordVisualTransformation()) },
            confirmButton = {
                TextButton({
                    val pw = restorePass.toCharArray()
                    restoreUri = null; busy = true
                    scope.launch {
                        // the page left meanwhile: its files go at once
                        withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { runCatching { Backups.readFrom(ctx, uri, pw) } }
                            .onSuccess { if (scope.isActive) readParts = it else it.close() }.onFailure { note = appText(R.string.auto_ecran_echec) + (it.message ?: appText(R.string.auto_ecran_erreur)) }
                        pw.fill(' '); busy = false
                    }
                }, enabled = restorePass.isNotEmpty()) { Text(appText(R.string.outils_ecran_ouvrir)) }
            },
            dismissButton = { TextButton({ restoreUri = null }) { Text(appText(R.string.outils_ecran_annuler)) } },
        )
    }
    readParts?.let { parts ->
        AlertDialog(
            onDismissRequest = { parts.close(); readParts = null },
            title = { Text(appText(R.string.auto_ecran_restaurer_cette_sauvegarde)) },
            text = { Text(appText(R.string.auto_ecran_restaurer_explication, Backups.summary(parts))) },
            confirmButton = {
                TextButton({
                    readParts = null
                    busy = true
                    scope.launch {
                        // PN-3: a failure leaves everything as it was, and the app goes on;
                        // once begun it goes to its end, the page left or not
                        withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                            runCatching { parts.use { Restores.prepare(ctx, vm.engines, vm.settingsStore, it) } }
                                .onSuccess { withContext(Dispatchers.IO) { Backups.restart(ctx) } }
                                .onFailure { note = appText(R.string.auto_ecran_echec) + (it.message ?: appText(R.string.auto_ecran_erreur)) }
                        }
                        busy = false
                    }
                }) { Text(appText(R.string.fichiers_ecran_restaurer)) }
            },
            dismissButton = { TextButton({ parts.close(); readParts = null }) { Text(appText(R.string.outils_ecran_annuler)) } },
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
    val link by Handovers.code.collectAsState()
    var withTransfers by remember { mutableStateOf(true) }
    var withFinished by remember { mutableStateOf(false) }
    val finished by androidx.compose.runtime.produceState(0L) { value = withContext(Dispatchers.IO) { Handovers.finishedBytes(vm.engines) } }
    val waiting by HandoverArrival.waiting.collectAsState()
    val receiving by HandoverArrival.running.collectAsState()
    // kept in memory only: this link opens the other phone's backup
    val pasted by Handovers.typedLink.collectAsState()
    val preparing by Handovers.preparing.collectAsState()
    var confirmMove by remember { mutableStateOf<String?>(null) }
    // the page left, not made again because the phone turned or changed its theme
    DisposableEffect(Unit) {
        onDispose {
            if (ctx.findActivity()?.isChangingConfigurations != true) {
                Handovers.typedLink.value = ""
                Handovers.close(vm.engines)
            }
        }
    }
    // the screen off, the phone would sleep in the middle of the passage
    val view = androidx.compose.ui.platform.LocalView.current
    val passing = progress?.let { !it.finished && it.error == null } ?: false
    DisposableEffect(passing) {
        view.keepScreenOn = passing
        onDispose { view.keepScreenOn = false }
    }

    fun offer(mode: String) {
        val files = if (!withTransfers) Handovers.Files.NONE else if (withFinished) Handovers.Files.ALL else Handovers.Files.UNFINISHED
        scope.launch(Dispatchers.IO) {
            // said with the progress: the page may be made again meanwhile
            runCatching { Handovers.offer(ctx.applicationContext, vm.engines, vm.settingsStore, mode, files) }
                .onFailure { Handovers.current.value = Handovers.Progress(appText(R.string.sv_interrompu), error = it.message ?: it.javaClass.simpleName) }
        }
    }
    fun receive(l: String) {
        Handovers.pendingLink.value = null
        HandoverArrival.receive(ctx.applicationContext, vm.engines, vm.settingsStore, l)
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        pending?.let { l ->
            // Literal addresses only (see Handover.isLocal): no name lookup here.
            val offer = remember(l) { fr.lillite.partage.core.backup.Handover.Offer.parse(l) }
            ATitle(appText(R.string.auto_ecran_code_recu_autre))
            if (offer == null) {
                ASmall(appText(R.string.auto_ecran_code_valable_doit))
                TextButton({ Handovers.pendingLink.value = null }, Modifier.padding(horizontal = 8.dp)) { Text(appText(R.string.outils_ecran_fermer)) }
            } else {
                val sync = offer.mode == "sync"
                ASmall(
                    appText(R.string.auto_ecran_appareil, offer.host) + if (sync) appText(R.string.auto_ecran_synchroniser_cet_appareil)
                    else appText(R.string.auto_ecran_recuperer_tout_depuis),
                )
                if (!sync) ASmall(appText(R.string.auto_ecran_continue_viens_toi))
                Row(Modifier.padding(horizontal = 8.dp)) {
                    TextButton({ if (sync) receive(l) else confirmMove = l }) { Text(if (sync) appText(R.string.auto_ecran_synchroniser) else appText(R.string.auto_ecran_tout_recuperer)) }
                    TextButton({ Handovers.pendingLink.value = null }) { Text(appText(R.string.auto_ecran_ignorer)) }
                }
            }
            HorizontalDivider()
        }
        if (waiting > 0 && receiving == HandoverArrival.Running.NO) {
            ATitle(appText(R.string.reprise_titre))
            ASmall(appText(R.string.reprise_attend, android.text.format.Formatter.formatFileSize(ctx, waiting)))
            TextButton({ scope.launch(Dispatchers.IO) { HandoverArrival.forget(ctx.applicationContext) } }, Modifier.padding(horizontal = 8.dp)) { Text(appText(R.string.reprise_effacer)) }
            HorizontalDivider()
        }
        ATitle(appText(R.string.auto_ecran_passer_nouveau_telephone))
        ASmall(
            appText(R.string.auto_ecran_ancien_telephone_montrer),
        )
        ASmall(appText(R.string.reprise_explication))
        Row(Modifier.fillMaxWidth().selectable(withTransfers) { withTransfers = !withTransfers }.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(withTransfers, null); Text(appText(R.string.auto_ecran_transferts_cours_morceaux), Modifier.padding(start = 8.dp))
        }
        if (finished > 0) {
            Row(Modifier.fillMaxWidth().selectable(withFinished && withTransfers, enabled = withTransfers) { withFinished = !withFinished }.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(withFinished && withTransfers, null, enabled = withTransfers)
                Text(appText(R.string.reprise_termines, android.text.format.Formatter.formatFileSize(ctx, finished)), Modifier.padding(start = 8.dp))
            }
        }
        Row(Modifier.padding(horizontal = 8.dp)) {
            TextButton({ offer("move") }, enabled = !preparing) { Text(appText(R.string.auto_ecran_montrer_code_ancien)) }
        }
        HorizontalDivider()
        ATitle(appText(R.string.auto_ecran_synchroniser_deux_appareils))
        ASmall(appText(R.string.auto_ecran_amis_recherches_enregistrees))
        Row(Modifier.padding(horizontal = 8.dp)) { TextButton({ offer("sync") }, enabled = !preparing) { Text(appText(R.string.auto_ecran_montrer_code_synchronisation)) } }

        link?.let { l ->
            QrCode(l, Modifier.fillMaxWidth().height(260.dp).padding(16.dp))
            ASmall(appText(R.string.auto_ecran_appareil_photo_copie))
            SelectionContainer { Text(l, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall) }
            TextButton({ Handovers.close(vm.engines) }, Modifier.padding(horizontal = 8.dp)) { Text(appText(R.string.auto_ecran_fermer_code)) }
        }
        HorizontalDivider()
        ATitle(appText(R.string.auto_ecran_coller_lien_recu))
        OutlinedTextField(pasted, { Handovers.typedLink.value = it.trim() }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), label = { Text("partagep2p://passage?…") }, singleLine = true)
        val go = {
            Handovers.pendingLink.value = pasted
            Handovers.typedLink.value = ""
        }
        TextButton(go, Modifier.padding(horizontal = 8.dp), enabled = pasted.startsWith("partagep2p://passage?")) { Text(appText(R.string.auto_ecran_continuer)) }

        progress?.let { p ->
            HorizontalDivider()
            Text(p.text, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
            if (p.total > 0) LinearProgressIndicator({ (p.done.toFloat() / p.total).coerceIn(0f, 1f) }, Modifier.fillMaxWidth().padding(horizontal = 16.dp))
            p.error?.let { ASmall(appText(R.string.auto_ecran_erreur2, it)) }
        }
        if (receiving != HandoverArrival.Running.NO) {
            TextButton(HandoverArrival::stop, Modifier.padding(horizontal = 8.dp)) {
                Text(appText(if (receiving == HandoverArrival.Running.KEEPS) R.string.reprise_arreter else R.string.reprise_arreter_tout))
            }
        }
    }
    confirmMove?.let { l ->
        AlertDialog(
            onDismissRequest = { confirmMove = null },
            title = { Text(appText(R.string.auto_ecran_remplacer_toutes_donnees)) },
            text = { Text(appText(R.string.auto_ecran_reglages_identite_emule2)) },
            confirmButton = { TextButton({ confirmMove = null; receive(l) }) { Text(appText(R.string.auto_ecran_remplacer)) } },
            dismissButton = { TextButton({ confirmMove = null }) { Text(appText(R.string.outils_ecran_annuler)) } },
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
        ATitle(appText(R.string.auto_ecran_profils))
        ASmall(appText(R.string.auto_ecran_profil_garde_partie))
        s.profiles.forEach { p ->
            TextAndButtons(Modifier.padding(horizontal = 16.dp, vertical = 2.dp), buttons = {
                TextButton({ center.applyProfile(p.id, "à la main") }) { Text(appText(R.string.auto_ecran_appliquer)) }
                TextButton({
                    vm.update { it.copy(profiles = it.profiles.filterNot { x -> x.id == p.id }, networkRules = it.networkRules.map { r -> if (r.profile == p.id) r.copy(profile = "") else r }) }
                }) { Text(appText(R.string.auto_ecran_supprimer)) }
            }) { Text(p.name, Modifier.weight(1f)) }
        }
        TextButton({ newProfile = true }, Modifier.padding(horizontal = 8.dp)) { Text(appText(R.string.auto_ecran_nouveau_profil_partir)) }
        HorizontalDivider()
        ATitle(appText(R.string.auto_ecran_selon_reseau))
        val now by center.network.collectAsState()
        ASmall(appText(R.string.auto_ecran_reseau_actuel) + center.shownLabel(now) + if (now.vpn) appText(R.string.auto_ecran_vpn_actif) else "")
        s.networkRules.forEach { r ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(matchLabel(r.match))
                    Text(
                        (s.profiles.firstOrNull { it.id == r.profile }?.name?.let { appText(R.string.auto_ecran_profil, it) } ?: appText(R.string.auto_ecran_aucun_profil)) + if (r.requireVpn) appText(R.string.auto_ecran_vpn_exige) else "",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton({ vm.update { it.copy(networkRules = it.networkRules - r) } }) { Text(appText(R.string.fichiers_ecran_retirer)) }
            }
        }
        TextButton({
            // The Wi-Fi name needs the location permission: asked only here, when a rule is added.
            location.launch(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION))
        }, Modifier.padding(horizontal = 8.dp)) { Text(appText(R.string.auto_ecran_ajouter_regle)) }
        ASmall(appText(R.string.auto_ecran_android_donne_nom))
    }
    if (newProfile) ProfileDialog(vm) { newProfile = false }
    if (addRule) NetworkRuleDialog(vm, center.currentSsid()) { addRule = false }
}

private fun matchLabel(m: String) = when {
    m.startsWith("wifi:") -> appText(R.string.auto_ecran_wifi_nomme, m.removePrefix("wifi:"))
    m == "wifi-public" -> appText(R.string.auto_ecran_tout_autre_public)
    m == "mobile" -> appText(R.string.auto_ecran_donnees_mobiles)
    m == "ethernet" -> appText(R.string.auto_ecran_cable)
    else -> m
}

@Composable
private fun ProfileDialog(vm: MainViewModel, onClose: () -> Unit) {
    var name by remember { mutableStateOf("") }
    val groups = listOf(
        "bt.altSpeed" to appText(R.string.auto_ecran_vitesse_reduite_bittorrent), "emule.altRates" to appText(R.string.auto_ecran_vitesse_reduite_emule),
        "bt." to appText(R.string.auto_ecran_tous_reglages_bittorrent), "emule." to appText(R.string.auto_ecran_tous_reglages_emule),
        "wifiOnly" to appText(R.string.auto_ecran_uniquement), "chargingOnly" to appText(R.string.auto_ecran_uniquement_chargeur), "vpnKillSwitch" to appText(R.string.auto_ecran_coupure_vpn_tombe),
    )
    var chosen by remember { mutableStateOf(setOf("bt.", "emule.")) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(appText(R.string.auto_ecran_nouveau_profil)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(name, { name = it }, label = { Text(appText(R.string.auto_ecran_nom_maison_travail)) }, singleLine = true)
                Text(appText(R.string.auto_ecran_reglages_gardes_leur), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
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
            }, enabled = name.isNotBlank() && chosen.isNotEmpty()) { Text(appText(R.string.auto_ecran_creer)) }
        },
        dismissButton = { TextButton(onClose) { Text(appText(R.string.outils_ecran_annuler)) } },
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
        title = { Text(appText(R.string.auto_ecran_regle_reseau)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (ssid == null) Text(appText(R.string.auto_ecran_nom_actuel_inconnu), style = MaterialTheme.typography.bodySmall)
                choices.forEach { m ->
                    Row(Modifier.fillMaxWidth().selectable(match == m) { match = m }, verticalAlignment = Alignment.CenterVertically) { RadioButton(match == m, null); Text(matchLabel(m)) }
                }
                Text(appText(R.string.auto_ecran_profil_applique), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall)
                (listOf("" to appText(R.string.auto_ecran_aucun2)) + s.profiles.map { it.id to it.name }).forEach { (id, n) ->
                    Row(Modifier.fillMaxWidth().selectable(profile == id) { profile = id }, verticalAlignment = Alignment.CenterVertically) { RadioButton(profile == id, null); Text(n) }
                }
                Row(Modifier.fillMaxWidth().selectable(vpn) { vpn = !vpn }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(vpn, null); Text(appText(R.string.auto_ecran_exiger_vpn_rien))
                }
            }
        },
        confirmButton = {
            TextButton({
                vm.update { it.copy(networkRules = it.networkRules.filterNot { r -> r.match == match } + NetworkRule(match, profile, vpn)) }
                onClose()
            }) { Text(appText(R.string.auto_ecran_ajouter)) }
        },
        dismissButton = { TextButton(onClose) { Text(appText(R.string.outils_ecran_annuler)) } },
    )
}

// ---------------------------------------------------------------- CF-86, CF-88

@Composable
fun AutoRulesScreen(vm: MainViewModel) {
    val s by vm.settings.collectAsState()
    var edit by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ATitle(appText(R.string.auto_ecran_arreter_appli_quand))
        listOf(0 to appText(R.string.auto_ecran_non), 1 to appText(R.string.auto_ecran_quand_tous_telechargements), 2 to appText(R.string.auto_ecran_quand_tout_fini)).forEach { (v, label) ->
            Row(Modifier.fillMaxWidth().selectable(s.stopWhenDone == v) { vm.update { it.copy(stopWhenDone = v) } }.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(s.stopWhenDone == v, null); Text(label, Modifier.padding(start = 8.dp))
            }
        }
        if (s.stopWhenDone == 2) Row(Modifier.padding(horizontal = 8.dp)) {
            listOf(0.5f, 1f, 1.5f, 2f, 3f, 5f).forEach { r -> TextButton({ vm.update { it.copy(stopRatio = r) } }, enabled = s.stopRatio != r) { Text(appText(R.string.auto_ecran_ratio, r)) } }
        }
        ASmall(appText(R.string.auto_ecran_bittorrent_emule_ensemble))
        HorizontalDivider()
        ATitle(appText(R.string.auto_ecran_regles_alors))
        if (s.autoRules.isEmpty()) ASmall(appText(R.string.auto_ecran_aucune_regle_exemples))
        s.autoRules.forEach { r ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    (r.name.ifBlank { "" }.let { if (it.isEmpty()) "" else "$it : " }) + AutoRules.describe(r) { id -> s.profiles.firstOrNull { it.id == id }?.name ?: id },
                    Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                )
                Switch(
                    r.enabled,
                    { v -> vm.update { it.copy(autoRules = it.autoRules.map { x -> if (x.id == r.id) x.copy(enabled = v) else x }) } },
                    Modifier.named(r.name.ifBlank { AutoRules.describe(r) { id -> s.profiles.firstOrNull { it.id == id }?.name ?: id } }),
                )
                TextButton({ vm.update { it.copy(autoRules = it.autoRules.filterNot { x -> x.id == r.id }) } }) { Text(appText(R.string.fichiers_ecran_retirer)) }
            }
        }
        TextButton({ edit = true }, Modifier.padding(horizontal = 8.dp)) { Text(appText(R.string.auto_ecran_nouvelle_regle)) }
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
        title = { Text(appText(R.string.auto_ecran_nouvelle_regle2)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(appText(R.string.auto_ecran_si), style = MaterialTheme.typography.titleSmall)
                AutoRules.TRIGGERS.forEach { (k, label) ->
                    Row(Modifier.fillMaxWidth().selectable(trigger == k) {
                        trigger = k
                        if (k == "TIME") value = "02:00" else if (k.startsWith("BATTERY")) value = "20"
                        if (k != "DOWNLOAD_DONE" && action == "MOVE_AND_SHARE") { action = "NOTIFY"; target = "" }
                    }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(trigger == k, null); Text(label)
                    }
                }
                if (needsValue) OutlinedTextField(value, { value = it.take(5) }, label = { Text(if (trigger == "TIME") appText(R.string.auto_ecran_heure) else appText(R.string.auto_ecran_seuil)) }, singleLine = true)
                if (trigger == "DOWNLOAD_DONE") OutlinedTextField(filter, { filter = it }, label = { Text(appText(R.string.auto_ecran_seulement_nom_contient)) }, singleLine = true)
                Text(appText(R.string.auto_ecran_alors), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall)
                AutoRules.ACTIONS.filterKeys { it != "MOVE_AND_SHARE" || trigger == "DOWNLOAD_DONE" }.forEach { (k, label) ->
                    Row(Modifier.fillMaxWidth().selectable(action == k) { action = k; target = "" }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(action == k, null); Text(label)
                    }
                }
                if (action == "PROFILE") {
                    if (s.profiles.isEmpty()) Text(appText(R.string.auto_ecran_cree_abord_profil), style = MaterialTheme.typography.bodySmall)
                    s.profiles.forEach { p -> Row(Modifier.fillMaxWidth().selectable(target == p.id) { target = p.id }, verticalAlignment = Alignment.CenterVertically) { RadioButton(target == p.id, null); Text(p.name) } }
                }
                if (action == "MOVE_AND_SHARE") Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (target.isBlank()) appText(R.string.auto_ecran_aucun_dossier) else Uri.decode(target.substringAfterLast('/')), Modifier.weight(1f))
                    TextButton({ folder.launch(null) }) { Text(appText(R.string.auto_ecran_choisir)) }
                }
            }
        },
        confirmButton = {
            TextButton({
                val r = AutoRule(java.util.UUID.randomUUID().toString(), "", true, trigger, if (needsValue) number else 0, filter.trim(), action, target)
                vm.update { it.copy(autoRules = it.autoRules + r) }
                onClose()
            }, enabled = valueOk && targetOk) { Text(appText(R.string.auto_ecran_ajouter)) }
        },
        dismissButton = { TextButton(onClose) { Text(appText(R.string.outils_ecran_annuler)) } },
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
        ATitle(appText(R.string.auto_ecran_bilan_mois))
        ASmall(summary)
        ButtonsLine(Modifier.padding(horizontal = 12.dp), gap = 6) {
            TrafficHistory.Period.entries.forEach { p -> FilterChip(period == p, { period = p }, { Text(p.label) }) }
        }
        ButtonsLine(Modifier.padding(horizontal = 12.dp), gap = 6) {
            FilterChip(net == null, { net = null }, { Text(appText(R.string.auto_ecran_deux)) })
            FilterChip(net == TrafficHistory.Net.BITTORRENT, { net = TrafficHistory.Net.BITTORRENT }, { Text(appText(R.string.auto_ecran_bittorrent)) })
            FilterChip(net == TrafficHistory.Net.ED2K, { net = TrafficHistory.Net.ED2K }, { Text(appText(R.string.auto_ecran_emule)) })
        }
        val wifi = MaterialTheme.colorScheme.primary
        val mobile = MaterialTheme.colorScheme.tertiary
        val other = MaterialTheme.colorScheme.outline
        ATitle(appText(R.string.outils_ecran_recu))
        TrafficBars(bars, { it.down }, wifi, mobile, other)
        ATitle(appText(R.string.outils_ecran_envoye))
        TrafficBars(bars, { it.up }, wifi, mobile, other)
        Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Legend(wifi, "Wi-Fi"); Legend(mobile, appText(R.string.auto_ecran_donnees_mobiles)); Legend(other, appText(R.string.auto_ecran_autre))
        }
        HorizontalDivider()
        bars.asReversed().forEach { b ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)) {
                Text(periodLabel(period, b.from), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                Text(
                    appText(R.string.auto_ecran_mobile, Format.size(b.all.down), Format.size(b.wifi.down), Format.size(b.mobile.down), Format.size(b.all.up)),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        ASmall(appText(R.string.auto_ecran_compte_depuis_installation))
    }
}

private fun periodLabel(p: TrafficHistory.Period, d: LocalDate): String = when (p) {
    TrafficHistory.Period.DAY -> d.format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM", fr.lillite.partage.core.i18n.Texts.locale))
    TrafficHistory.Period.WEEK -> appText(R.string.auto_ecran_semaine) + d.format(java.time.format.DateTimeFormatter.ofPattern("d MMM", fr.lillite.partage.core.i18n.Texts.locale))
    TrafficHistory.Period.MONTH -> d.format(java.time.format.DateTimeFormatter.ofPattern("MMMM yyyy", fr.lillite.partage.core.i18n.Texts.locale))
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
    Text(appText(R.string.auto_ecran_maximum) + Format.size(max), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.labelSmall)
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
        Row(Modifier.fillMaxWidth().switchRow(s.externalCommands) { v ->
            scope.launch {
                // turned on only once its code is written: without one every command is refused
                vm.saving {
                    if (v && !ExternalCommands.hasCode(ctx)) ExternalCommands.newCode(ctx)
                    ExternalCommands.setEnabled(ctx, v)
                    vm.update { it.copy(externalCommands = v) }
                }
                code = withContext(Dispatchers.IO) { ExternalCommands.code(ctx) }
            }
        }.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(appText(R.string.auto_ecran_accepter_commandes_tasker), style = MaterialTheme.typography.bodyLarge)
                Text(appText(R.string.auto_ecran_coupe_defaut_chaque), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(s.externalCommands, null, RowControl)
        }
        if (s.externalCommands) {
            ATitle(appText(R.string.auto_ecran_code_secret))
            SelectionContainer { Text(code ?: "—", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleMedium) }
            TextButton({ scope.launch { vm.saving { ExternalCommands.newCode(ctx) }?.let { code = it } } }, Modifier.padding(horizontal = 8.dp)) { Text(appText(R.string.auto_ecran_changer_code_ancien)) }
        }
        ATitle(appText(R.string.auto_ecran_comment_servir))
        ASmall(
            appText(R.string.auto_ecran_tasker_action_envoyer, ExternalCommands.ACTION, ExternalCommands.ACTION_STATE),
        )
    }
}

// ---------------------------------------------------------------- CF-89

@Composable
fun RemoteDevicesScreen(vm: MainViewModel) {
    val s by vm.settings.collectAsState()
    val pending by Handovers.pendingRemote.collectAsState()
    var open by remember { mutableStateOf<RemoteDevice?>(null) }
    var addName by rememberSaveable { mutableStateOf("") }
    var addUrl by rememberTypedAddress()
    // OA-93: read before the other page replaces this one, which then comes back where it was left
    val scroll = rememberScrollState()
    open?.let { d ->
        RemoteWebView(vm, d) { open = null }
        return
    }
    Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
        pending?.let { l ->
            val u = l.toUri()
            val url = u.getQueryParameter("u").orEmpty()
            val name = u.getQueryParameter("n").orEmpty().ifBlank { appText(R.string.auto_ecran_autre_appareil) }
            ATitle(appText(R.string.auto_ecran_ajouter_cet_appareil))
            ASmall("$name · $url")
            Row(Modifier.padding(horizontal = 8.dp)) {
                TextButton({
                    if (remoteOk(url)) vm.update { it.copy(remoteDevices = it.remoteDevices.filterNot { d -> d.url == url } + RemoteDevice(name, url)) }
                    Handovers.pendingRemote.value = null
                }, enabled = remoteOk(url)) { Text(appText(R.string.auto_ecran_ajouter)) }
                TextButton({ Handovers.pendingRemote.value = null }) { Text(appText(R.string.auto_ecran_ignorer)) }
            }
            if (!remoteOk(url)) ASmall(appText(R.string.auto_ecran_adresse_refusee_seules))
            HorizontalDivider()
        }
        ATitle(appText(R.string.auto_ecran_piloter_autre_partage))
        ASmall(
            appText(R.string.auto_ecran_autre_appareil_tablette),
        )
        if (s.remoteDevices.isEmpty()) ASmall(appText(R.string.auto_ecran_aucun_appareil))
        s.remoteDevices.forEach { d ->
            TextAndButtons(Modifier.padding(horizontal = 16.dp, vertical = 2.dp), buttons = {
                TextButton({ open = d }, enabled = remoteOk(d.url)) { Text(appText(R.string.outils_ecran_ouvrir)) }
                TextButton({ vm.update { it.copy(remoteDevices = it.remoteDevices - d) } }) { Text(appText(R.string.fichiers_ecran_retirer)) }
            }) {
                Column(Modifier.weight(1f)) {
                    Text(d.name)
                    Text(d.url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        HorizontalDivider()
        ATitle(appText(R.string.auto_ecran_ajouter_main))
        OutlinedTextField(addName, { addName = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), label = { Text(appText(R.string.fichiers_ecran_nom)) }, singleLine = true)
        OutlinedTextField(addUrl, { addUrl = it.trim() }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), label = { Text(appText(R.string.auto_ecran_adresse_http)) }, singleLine = true)
        TextButton({
            vm.update { it.copy(remoteDevices = it.remoteDevices.filterNot { d -> d.url == addUrl } + RemoteDevice(addName.ifBlank { appText(R.string.auto_ecran_autre_appareil) }, addUrl)) }
            addName = ""; addUrl = ""
        }, Modifier.padding(horizontal = 8.dp), enabled = remoteOk(addUrl)) { Text(appText(R.string.auto_ecran_ajouter)) }
    }
}

/** Only an http(s) literal address of the local network: the web interface is never reached over the Internet from here, nor through a name. */
internal fun remoteOk(url: String): Boolean = runCatching {
    val u = java.net.URI(url)
    (u.scheme == "http" || u.scheme == "https") && u.host != null && fr.lillite.partage.core.backup.Handover.isLocal(u.host.trim('[', ']'))
}.getOrDefault(false)

@Composable
private fun RemoteWebView(vm: MainViewModel, d: RemoteDevice, onClose: () -> Unit) {
    val s by vm.settings.collectAsState()
    val pages = s.webPages
    val look = remember { WebPageLook() }
    val dark = appIsDark()
    androidx.activity.compose.BackHandler(onBack = onClose)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(d.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            WebPageMenu(d.url, look.isCheck, pages) { change -> vm.update { it.copy(webPages = change(it.webPages)) } }
            TextButton(onClose) { Text(appText(R.string.outils_ecran_fermer)) }
        }
        androidx.compose.ui.viewinterop.AndroidView(
            factory = { c ->
                val w = look.create(c, pages, dark, d.url)
                w.readableByServices()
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
                    override fun shouldInterceptRequest(view: android.webkit.WebView, request: android.webkit.WebResourceRequest): android.webkit.WebResourceResponse? {
                        look.requested(request)
                        return if (remoteOk(request.url.toString())) null else android.webkit.WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)))
                    }
                    override fun onReceivedHttpError(view: android.webkit.WebView, request: android.webkit.WebResourceRequest, answer: android.webkit.WebResourceResponse) { look.failed(request) }
                    override fun onPageStarted(view: android.webkit.WebView, u: String?, icon: android.graphics.Bitmap?) { look.started(u) }
                    override fun onPageFinished(view: android.webkit.WebView, u: String?) { look.finished(u) }
                }
                if (remoteOk(d.url)) w.loadUrl(d.url)
                w
            },
            update = { look.apply(pages, dark) },
            modifier = Modifier.fillMaxSize(),
            onRelease = {
                look.released()
                it.destroy()
            },
        )
    }
}

/** The QR code that lets another Partage P2P add this one (shown with the web interface settings). */
@Composable
fun PilotQr(addresses: List<String>) {
    var shown by remember { mutableStateOf(false) }
    TextButton({ shown = !shown }, Modifier.padding(horizontal = 8.dp), enabled = addresses.isNotEmpty()) {
        Text(if (shown) appText(R.string.auto_ecran_cacher_code) else appText(R.string.auto_ecran_montrer_code_piloter))
    }
    if (shown) addresses.firstOrNull { remoteOk(it) }?.let { a ->
        val link = "partagep2p://piloter?u=" + Uri.encode(a) + "&n=" + Uri.encode(android.os.Build.MODEL.orEmpty())
        QrCode(link, Modifier.fillMaxWidth().height(240.dp).padding(16.dp))
        ASmall(appText(R.string.auto_ecran_code_contient_adresse))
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
