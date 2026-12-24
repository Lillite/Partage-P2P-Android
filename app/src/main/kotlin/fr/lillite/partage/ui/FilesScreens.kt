@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package fr.lillite.partage.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.NameRule
import fr.lillite.partage.R
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.TransferInfo
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.files.Danger
import fr.lillite.partage.core.files.Extractor
import fr.lillite.partage.files.Library
import fr.lillite.partage.files.StartSchedules
import fr.lillite.partage.files.Trash
import fr.lillite.partage.search.VirusTotal
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/** A full page of the Home tab, with its back arrow. */
@Composable
fun FullPage(title: String, close: () -> Unit, content: @Composable () -> Unit) {
    BackHandler(onBack = close)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour") }
            Text(title, style = MaterialTheme.typography.titleLarge)
        }
        content()
    }
}

// ---------------------------------------------------------------------------------------------
// CF-45: every transfer of both networks in one list; a tap opens the network's full sheet.
// ---------------------------------------------------------------------------------------------

@Composable
fun AllTransfersScreen(vm: MainViewModel) {
    val list by vm.transfers.collectAsState()
    val plans by vm.schedules.collectAsState()
    var filter by rememberSaveable { mutableStateOf<NetworkId?>(null) }
    var active by rememberSaveable { mutableStateOf(false) }
    var open by remember { mutableStateOf<TransferInfo?>(null) }
    var planFor by remember { mutableStateOf<TransferInfo?>(null) }

    Column(Modifier.fillMaxSize()) {
        FlowRow(Modifier.padding(horizontal = 12.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
            FilterChip(filter == null, { filter = null }, { Text("Tous (${list.size})") })
            NetworkId.entries.filter { n -> list.any { it.network == n } }.forEach { n ->
                FilterChip(filter == n, { filter = n }, { Text("${n.label} (${list.count { it.network == n }})") })
            }
            FilterChip(active, { active = !active }, { Text("En cours seulement") })
        }
        val shown = list.distinctBy { it.network.name + it.id }
            .filter { filter == null || it.network == filter }
            .filter { !active || it.state !in setOf(TransferState.FINISHED, TransferState.SEEDING, TransferState.PAUSED) }
            .sortedWith(compareByDescending<TransferInfo> { it.downRate }.thenBy { it.state.ordinal }.thenBy { it.name.lowercase() })
        if (shown.isEmpty()) Text("Aucun transfert.", Modifier.padding(16.dp))
        LazyColumn(Modifier.fillMaxSize()) {
            items(shown, key = { it.network.name + it.id }) { t ->
                val plan = plans.firstOrNull { it.network == t.network && it.id == t.id }
                Column(Modifier.fillMaxWidth().clickable { open = t }.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(t.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(
                                "${t.network.label} · ${(t.progress * 100).toInt()} % · ${Format.size(t.doneBytes)} / ${Format.size(t.totalBytes)}" +
                                    (if (t.downRate > 0) " · ${Format.rate(t.downRate)}" else "") +
                                    (t.etaSeconds?.takeIf { t.downRate > 0 }?.let { " · reste " + Format.eta(it) } ?: ""),
                                style = MaterialTheme.typography.bodySmall,
                            )
                            plan?.let { Text("Démarrera " + StartSchedules.describe(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                        }
                        if (t.state != TransferState.FINISHED && t.state != TransferState.SEEDING) {
                            IconButton({ planFor = t }) { Icon(Icons.Default.Schedule, "Démarrer plus tard") }
                        }
                        if (t.state == TransferState.PAUSED) IconButton({ vm.resume(t) }) { Icon(Icons.Default.PlayArrow, "Reprendre") }
                        else if (t.state != TransferState.FINISHED) IconButton({ vm.pause(t) }) { Icon(Icons.Default.Pause, "Pause") }
                    }
                    LinearProgressIndicator({ t.progress }, Modifier.fillMaxWidth().padding(top = 4.dp))
                    t.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
                HorizontalDivider()
            }
        }
    }
    open?.let { t ->
        when (t.network) {
            NetworkId.BITTORRENT -> TorrentDetailScreen(vm, t.id, onClose = { open = null }, onDelete = { open = null; vm.goTo(fr.lillite.partage.Tabs.TORRENTS) }, onCategory = { open = null; vm.goTo(fr.lillite.partage.Tabs.TORRENTS) })
            else -> Ed2kDetailScreen(vm, t.id) { open = null }
        }
    }
    planFor?.let { t -> StartLaterDialog(t, plans.firstOrNull { it.network == t.network && it.id == t.id }, { at, wifi -> vm.schedule(t, at, wifi) }, { vm.cancelSchedule(t) }) { planFor = null } }
}

/** CF-48: start this transfer at a time, on Wi-Fi, or both. It waits paused until then. */
@Composable
fun StartLaterDialog(t: TransferInfo, current: StartSchedules.Schedule?, save: (Long?, Boolean) -> Unit, cancel: () -> Unit, close: () -> Unit) {
    val now = java.util.Calendar.getInstance()
    val time = rememberTimePickerState(initialHour = 2, initialMinute = 0, is24Hour = true)
    var atTime by remember { mutableStateOf(current?.at != null || current == null) }
    var wifi by remember { mutableStateOf(current?.wifi ?: false) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Démarrer plus tard") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(t.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                Text("Le transfert attend en pause, puis démarre seul. Les autres réglages ne changent pas.", Modifier.padding(vertical = 6.dp), style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(atTime, { atTime = it }); Text("À une heure précise") }
                if (atTime) TimePicker(time)
                Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(wifi, { wifi = it }); Text("Seulement en Wi-Fi") }
                if (current != null) Text("Prévu : " + StartSchedules.describe(current), color = MaterialTheme.colorScheme.primary)
            }
        },
        confirmButton = {
            TextButton({
                val at = if (!atTime) null else (now.clone() as java.util.Calendar).apply {
                    set(java.util.Calendar.HOUR_OF_DAY, time.hour); set(java.util.Calendar.MINUTE, time.minute); set(java.util.Calendar.SECOND, 0)
                    if (timeInMillis <= System.currentTimeMillis()) add(java.util.Calendar.DAY_OF_MONTH, 1)
                }.timeInMillis
                if (at != null || wifi) save(at, wifi)
                close()
            }) { Text("Programmer") }
        },
        dismissButton = {
            Row {
                if (current != null) TextButton({ cancel(); close() }) { Text("Annuler la programmation") }
                TextButton(close) { Text("Fermer") }
            }
        },
    )
}

// ---------------------------------------------------------------------------------------------
// CF-46 and CF-47: « Mes fichiers », with « Annuler » after a deletion and the trash.
// ---------------------------------------------------------------------------------------------

private enum class LibrarySort(val label: String) { RECENT("Les plus récents"), NAME("Nom"), SIZE("Taille") }

@Composable
fun LibraryScreen(vm: MainViewModel) {
    val scope = rememberCoroutineScope()
    var reload by remember { mutableIntStateOf(0) }
    val items by produceState<List<Library.Item>?>(null, reload) { value = vm.library() }
    var type by rememberSaveable { mutableStateOf<Library.Type?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf(LibrarySort.RECENT) }
    var menu by remember { mutableStateOf<Library.Item?>(null) }
    var undo by remember { mutableStateOf<Trash.Item?>(null) }
    var page by rememberSaveable { mutableStateOf<String?>(null) }
    val work by vm.extracting.collectAsState()

    when (page) {
        "corbeille" -> { FullPage("Corbeille", { page = null; reload++ }) { TrashScreen(vm) }; return }
        "espace" -> { FullPage("Place occupée", { page = null; reload++ }) { SpaceScreen(vm) }; return }
        // OA-26: the files settings open here too (their page stays in Réglages › Fichiers)
        "fichiers" -> { FullPage("Fichiers terminés", { page = null; reload++ }) { FilesSettingsScreen(vm) }; return }
        "empreintes" -> { FullPage("Empreintes d'un fichier", { page = null }) { FingerprintScreen(vm) }; return }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 12.dp), placeholder = { Text("Chercher dans mes fichiers") }, singleLine = true)
            fr.lillite.partage.player.ResumeRow(vm, reload)
            val all = items.orEmpty()
            FlowRow(Modifier.padding(horizontal = 12.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
                FilterChip(type == null, { type = null }, { Text("Tout (${all.size})") })
                Library.Type.entries.forEach { t ->
                    val n = all.count { it.type == t }
                    if (n > 0) FilterChip(type == t, { type = t }, { Text("${t.label} ($n)") })
                }
            }
            Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${Format.size(all.sumOf { it.size })} au total", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                var sortMenu by remember { mutableStateOf(false) }
                Box {
                    TextButton({ sortMenu = true }) { Text(sort.label) }
                    DropdownMenu(sortMenu, { sortMenu = false }) { LibrarySort.entries.forEach { s -> DropdownMenuItem({ Text(s.label) }, { sort = s; sortMenu = false }) } }
                }
                // OA-26: one button for the settings and tools of the files (Place and Corbeille were two buttons here)
                var tools by remember { mutableStateOf(false) }
                Box {
                    TextButton({ tools = true }, Modifier.testTag("fichiers-outils")) { Text(stringResource(R.string.oa_fichiers_outils)) }
                    DropdownMenu(tools, { tools = false }) {
                        listOf("fichiers" to "Fichiers terminés", "empreintes" to "Empreintes d'un fichier", "espace" to "Place occupée", "corbeille" to "Corbeille").forEach { (key, title) ->
                            DropdownMenuItem({ Text(title) }, { page = key; tools = false })
                        }
                    }
                }
            }
            work?.let { w -> Text("Extraction de ${w.name} : ${Format.size(w.bytes)}", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall) }
            if (items == null) LinearProgressIndicator(Modifier.fillMaxWidth().padding(12.dp))
            val q = fr.lillite.partage.core.normalize(query)
            val shown = all.filter { (type == null || it.type == type) && (q.isEmpty() || fr.lillite.partage.core.normalize(it.name).contains(q)) }
                .let { l -> when (sort) { LibrarySort.RECENT -> l.sortedByDescending { it.modified }; LibrarySort.NAME -> l.sortedBy { it.name.lowercase() }; LibrarySort.SIZE -> l.sortedByDescending { it.size } } }
            if (items != null && shown.isEmpty()) Text("Aucun fichier terminé ici pour l'instant.", Modifier.padding(16.dp))
            LazyColumn(Modifier.fillMaxSize()) {
                items(shown.take(3_000), key = { it.file.path }) { item ->
                    Row(Modifier.fillMaxWidth().clickable { menu = item }.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Thumb(item)
                        Column(Modifier.weight(1f).padding(start = 10.dp)) {
                            Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(
                                listOfNotNull(Format.size(item.size), item.network?.label, item.file.parentFile?.name).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
        undo?.let { u ->
            LaunchedEffect(u) { delay(6_000); undo = null }
            Surface(Modifier.align(Alignment.BottomCenter).padding(12.dp), shape = MaterialTheme.shapes.medium, tonalElevation = 6.dp, shadowElevation = 6.dp) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${u.name} mis à la corbeille", Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextButton({ vm.restore(u); undo = null; scope.launch { delay(500); reload++ } }) { Text("Annuler") }
                }
            }
        }
    }
    menu?.let { item -> FileActions(vm, item, close = { menu = null }, deleted = { undo = it; reload++ }) }
}

@Composable
private fun Thumb(item: Library.Item) {
    val bmp by produceState<Bitmap?>(null, item.file.path) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Library.thumbnail(item) }
    }
    Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
        val b = bmp
        if (b != null) Image(b.asImageBitmap(), null, Modifier.size(56.dp))
        else Text(item.type.label.take(3), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Open (with a warning for programs), share, unpack, fingerprints, VirusTotal, delete. */
@Composable
private fun FileActions(vm: MainViewModel, item: Library.Item, close: () -> Unit, deleted: (Trash.Item?) -> Unit) {
    val scope = rememberCoroutineScope()
    val settings by vm.settings.collectAsState()
    val verdicts by vm.verdicts.collectAsState()
    var warn by remember { mutableStateOf<Danger.Verdict?>(null) }
    var password by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var media by remember { mutableStateOf<fr.lillite.partage.player.MediaTool?>(null) }
    fr.lillite.partage.player.MediaToolDialog(media) { media = null }
    val danger = remember(item.name) { Danger.check(item.name) }
    val archive = remember(item.file.path) { Extractor.kindOf(item.file) != null || Regex("(?i)\\.7z\\.001$").containsMatchIn(item.name) }

    AlertDialog(
        onDismissRequest = close,
        title = { Text(item.name, maxLines = 3, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("${Format.size(item.size)} · ${item.type.label}" + (item.network?.let { " · ${it.label}" } ?: ""), style = MaterialTheme.typography.bodySmall)
                if (danger.level != Danger.Level.NONE) Text(danger.reason.orEmpty(), color = if (danger.level == Danger.Level.DANGER) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary)
                verdicts[item.file.path]?.let { Text(verdictText(it), color = verdictColor(it)) }
                status?.let { Text(it, Modifier.padding(top = 6.dp)) }
                Spacer(Modifier.padding(4.dp))
                // LG-1: a film or a song plays in the built-in player (or the one chosen in Réglages › Lecteur)
                if (fr.lillite.partage.core.media.SubtitleNeighbours.isMedia(item.file.name)) {
                    Button({ vm.playFile(item.file); close() }, Modifier.fillMaxWidth().testTag("fichier-lire")) { Text(stringResource(fr.lillite.partage.R.string.lecteur_lire)) }
                    // LG-15: straight to the TVs of the network
                    OutlinedButton({ vm.playFile(item.file, tv = true); close() }, Modifier.fillMaxWidth().testTag("fichier-tele")) { Text(stringResource(fr.lillite.partage.R.string.tele_lire_sur)) }
                    // LG-8, LG-9: its facts and a contact sheet without playing it
                    Row(Modifier.fillMaxWidth()) {
                        OutlinedButton({ media = fr.lillite.partage.player.MediaTool(fr.lillite.partage.player.PlayItems.single(item.file), sheet = false) }, Modifier.weight(1f).testTag("fichier-infos-media")) {
                            Text(stringResource(fr.lillite.partage.R.string.lecteur_infos_media))
                        }
                        OutlinedButton({ media = fr.lillite.partage.player.MediaTool(fr.lillite.partage.player.PlayItems.single(item.file), sheet = true) }, Modifier.weight(1f).testTag("fichier-planche")) {
                            Text(stringResource(fr.lillite.partage.R.string.lecteur_planche_menu))
                        }
                    }
                }
                Button({ if (settings.files.warnDangerous && danger.level != Danger.Level.NONE) warn = danger else { vm.openFile(item.file); close() } }, Modifier.fillMaxWidth()) { Text("Ouvrir") }
                OutlinedButton({ vm.shareFile(item.file) }, Modifier.fillMaxWidth()) { Text("Partager") }
                if (archive && Extractor.kindOf(item.file) == Extractor.Kind.RAR && vm.rarExtension() !is fr.lillite.partage.files.RarExtension.State.Ready) {
                    RarExtensionCard(vm)
                }
                if (archive) OutlinedButton({
                    status = "Extraction…"
                    scope.launch { status = extractText(vm.extract(item.file, null)) { password = true } }
                }, Modifier.fillMaxWidth()) { Text("Extraire ici") }
                if (settings.files.virusTotal) OutlinedButton({
                    status = "Contrôle par VirusTotal (seule l'empreinte part)…"
                    scope.launch { status = verdictText(vm.scanVirus(item.file)) }
                }, Modifier.fillMaxWidth()) { Text("Contrôler avec VirusTotal") }
                OutlinedButton({
                    scope.launch { val t = vm.trash(item.file); deleted(t); close() }
                }, Modifier.fillMaxWidth()) { Text("Supprimer (corbeille)") }
            }
        },
        confirmButton = { TextButton(close) { Text("Fermer") } },
    )
    warn?.let { v ->
        AlertDialog(
            onDismissRequest = { warn = null },
            title = { Text(if (v.level == Danger.Level.DANGER) "Fichier suspect" else "Attention") },
            text = { Text("${item.name} : ${v.reason}.") },
            confirmButton = { TextButton({ warn = null; vm.openFile(item.file); close() }) { Text("Ouvrir quand même") } },
            dismissButton = { TextButton({ warn = null }) { Text("Ne pas ouvrir") } },
        )
    }
    if (password) PasswordDialog(item.name, { pw ->
        password = false; status = "Extraction…"
        scope.launch { status = extractText(vm.extract(item.file, pw)) { password = true } }
    }) { password = false }
}

private fun extractText(r: Extractor.Result, askPassword: () -> Unit): String = when (r) {
    is Extractor.Result.Done -> "Extrait : ${r.files} fichier(s), ${Format.size(r.bytes)}, dans « ${r.dir.name} »."
    Extractor.Result.NeedsPassword -> { askPassword(); "Mot de passe demandé (ou incorrect)." }
    is Extractor.Result.Unsupported -> "Non extrait : ${r.reason}. « Ouvrir » propose une autre appli."
    is Extractor.Result.Failed -> "Échec : ${r.reason}."
    Extractor.Result.LaterVolume -> "C'est une partie suivante : extrais la première (.001 ou part1)."
}

private fun verdictText(v: VirusTotal.Verdict): String = when (v) {
    is VirusTotal.Verdict.Known -> when {
        v.dangerous -> "DANGEREUX : ${v.malicious} antivirus sur ${v.total} le signalent. Ne l'ouvre pas."
        v.doubtful -> "Douteux : ${v.malicious + v.suspicious} antivirus sur ${v.total} s'en méfient."
        else -> "Aucun des ${v.total} antivirus de VirusTotal ne le signale."
    }
    VirusTotal.Verdict.Unknown -> "Inconnu de VirusTotal (personne ne l'y a encore envoyé) : pas d'avis."
    is VirusTotal.Verdict.Failed -> "VirusTotal : ${v.reason}"
}

@Composable
private fun verdictColor(v: VirusTotal.Verdict) =
    if (v is VirusTotal.Verdict.Known && (v.dangerous || v.doubtful)) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant

@Composable
private fun PasswordDialog(name: String, ok: (CharArray) -> Unit, close: () -> Unit) {
    var pw by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Mot de passe de l'archive") },
        text = {
            Column {
                Text(name, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(pw, { pw = it }, singleLine = true, visualTransformation = PasswordVisualTransformation(), label = { Text("Mot de passe") })
                Text("Il n'est ni enregistré ni envoyé.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton({ ok(pw.toCharArray()) }, enabled = pw.isNotEmpty()) { Text("Extraire") } },
        dismissButton = { TextButton(close) { Text("Annuler") } },
    )
}

@Composable
fun TrashScreen(vm: MainViewModel) {
    val items by vm.trashItems.collectAsState()
    val s by vm.settings.collectAsState()
    var confirm by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Text(
            if (s.files.trashDays > 0) "Les fichiers supprimés restent ${s.files.trashDays} jours ici, puis sont effacés pour de bon (réglable dans Réglages › Fichiers terminés)."
            else "Les fichiers supprimés sont effacés pour de bon quelques secondes après « Annuler ».",
            Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
        )
        Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${items.size} élément(s) · ${Format.size(items.sumOf { it.bytes })}", Modifier.weight(1f))
            TextButton({ confirm = true }, enabled = items.isNotEmpty()) { Text("Vider") }
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(items.sortedByDescending { it.deletedAt }, key = { it.id }) { t ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(t.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text("${Format.size(t.bytes)} · supprimé " + java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.FRANCE).format(java.util.Date(t.deletedAt)), style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton({ vm.restore(t) }) { Text("Restaurer") }
                    TextButton({ vm.eraseFromTrash(t) }) { Text("Effacer") }
                }
                HorizontalDivider()
            }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Vider la corbeille ?") },
        text = { Text("${items.size} élément(s) seront effacés pour de bon.") },
        confirmButton = { TextButton({ vm.emptyTrash(); confirm = false }) { Text("Vider") } },
        dismissButton = { TextButton({ confirm = false }) { Text("Annuler") } },
    )
}

// ---------------------------------------------------------------------------------------------
// CF-53: what takes space, and what nothing uses any more.
// ---------------------------------------------------------------------------------------------

@Composable
fun SpaceScreen(vm: MainViewModel) {
    val scope = rememberCoroutineScope()
    var reload by remember { mutableIntStateOf(0) }
    val space by produceState<Library.Space?>(null, reload) { value = vm.space() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        val s = space
        if (s == null) { LinearProgressIndicator(Modifier.fillMaxWidth()); return@Column }
        Text("Libre : ${Format.size(s.free)} sur ${Format.size(s.total)}", style = MaterialTheme.typography.titleMedium)
        LinearProgressIndicator({ if (s.total > 0) 1f - s.free.toFloat() / s.total else 0f }, Modifier.fillMaxWidth().padding(vertical = 6.dp))
        Card(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Column(Modifier.padding(12.dp)) {
                s.parts.forEach { u -> Row { Text(u.label, Modifier.weight(1f)); Text("${Format.size(u.bytes)} · ${u.files}") } }
            }
        }
        Text("Dossiers les plus lourds", style = MaterialTheme.typography.titleSmall)
        s.folders.forEach { u -> Row(Modifier.padding(vertical = 2.dp)) { Text(u.label, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis); Text(Format.size(u.bytes)) } }
        Text("Restes inutilisés", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleSmall)
        if (s.leftovers.isEmpty()) Text("Rien à nettoyer.", style = MaterialTheme.typography.bodySmall)
        else {
            Text("Rien ne les utilise : ni téléchargement, ni partage. Ils partent à la corbeille (récupérables).", style = MaterialTheme.typography.bodySmall)
            s.leftovers.forEach { l ->
                Row(Modifier.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(l.file.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${l.why} · ${Format.size(l.bytes)}", style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton({ scope.launch { vm.trash(l.file); reload++ } }) { Text("Nettoyer") }
                }
            }
            Button({ scope.launch { s.leftovers.forEach { vm.trash(it.file) }; reload++ } }, Modifier.padding(top = 6.dp)) {
                Text("Tout nettoyer (${Format.size(s.leftovers.sumOf { it.bytes })})")
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// CF-51: fingerprints of any file of the phone, checked and searched on the networks.
// ---------------------------------------------------------------------------------------------

@Composable
fun FingerprintScreen(vm: MainViewModel) {
    val scope = rememberCoroutineScope()
    var result by remember { mutableStateOf<MainViewModel.Prints?>(null) }
    var done by remember { mutableLongStateOf(-1L) }
    var error by remember { mutableStateOf<String?>(null) }
    var expected by remember { mutableStateOf("") }
    val pick = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            result = null; error = null; done = 0
            scope.launch {
                runCatching { vm.fingerprints(uri) { done = it } }.onSuccess { result = it }.onFailure { error = it.message ?: "lecture impossible" }
                done = -1
            }
        }
    }
    val clip = androidx.compose.ui.platform.LocalClipboardManager.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("Calcule les empreintes d'un fichier du téléphone pour vérifier qu'il est intact, ou trouver d'autres sources. Le fichier ne quitte pas le téléphone.", style = MaterialTheme.typography.bodySmall)
        Button({ pick.launch(arrayOf("*/*")) }, Modifier.padding(vertical = 8.dp), enabled = done < 0) { Text("Choisir un fichier") }
        if (done >= 0) { Text("Lecture : ${Format.size(done)}"); LinearProgressIndicator(Modifier.fillMaxWidth()) }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        result?.let { p ->
            Text(p.name, style = MaterialTheme.typography.titleMedium)
            Text(Format.size(p.size), style = MaterialTheme.typography.bodySmall)
            listOfNotNull("eD2k" to p.ed2k, "AICH" to p.aich, "SHA-1" to p.r.sha1, "SHA-256" to p.r.sha256, "BitTorrent v2 (racine)" to p.r.btV2Root)
                .filter { it.second != null }.forEach { (k, v) ->
                    Column(Modifier.fillMaxWidth().clickable { clip.setText(androidx.compose.ui.text.AnnotatedString(v!!)) }.padding(vertical = 4.dp)) {
                        Text(k, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Text(v!!, style = MaterialTheme.typography.bodySmall)
                    }
                }
            Text("Touche une empreinte pour la copier.", style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(expected, { expected = it }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text("Empreinte attendue (à coller)") }, singleLine = true)
            if (expected.isNotBlank()) {
                val m = fr.lillite.partage.core.files.Fingerprint.matches(expected, p.r, p.ed2k)
                Text(if (m != null) "Identique ($m) : le fichier est intact." else "Différente : ce n'est pas le même fichier, ou il est abîmé.", color = if (m != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                // SHA-1 and eD2k (MD4) catch any damage, but someone can forge a different file with the same one.
                if (m == "SHA-1" || m == "eD2k") Text("$m suffit contre un fichier abîmé, pas contre un fichier truqué exprès : compare aussi le SHA-256 si la source le publie.", style = MaterialTheme.typography.bodySmall)
            }
            Text("Retrouver ce fichier sur les réseaux", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleSmall)
            p.ed2k?.let { h ->
                OutlinedButton({
                    val name = p.name.replace("|", "_")
                    vm.download("ed2k://|file|$name|${p.size}|$h|" + (p.aich?.let { "h=$it|" } ?: "") + "/", name)
                }, Modifier.fillMaxWidth()) { Text("Chercher des sources eMule (même fichier, à l'octet près)") }
            }
            OutlinedButton({ vm.search(p.name.substringBeforeLast('.'), fr.lillite.partage.core.Category.ALL) }, Modifier.fillMaxWidth()) { Text("Chercher par son nom") }
            Text("BitTorrent ne permet pas de chercher un fichier par son empreinte : la recherche par nom trouve les torrents qui le contiennent.", style = MaterialTheme.typography.bodySmall)
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Settings of finished files (CF-34, 47, 49, 50, 52).
// ---------------------------------------------------------------------------------------------

@Composable
fun FilesSettingsScreen(vm: MainViewModel) {
    val s by vm.settings.collectAsState()
    val f = s.files
    fun set(change: (fr.lillite.partage.FilesSettings) -> fr.lillite.partage.FilesSettings) = vm.update { it.copy(files = change(it.files)) }
    var rules by remember { mutableStateOf(false) }
    var key by remember { mutableStateOf(false) }
    var days by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        Line("Noms propres", "Points et tirets bas remplacés par des espaces, publicités de sites retirées (« www.site.com - »)", f.cleanNames) { v -> set { it.copy(cleanNames = v) } }
        TextButton({ rules = true }, Modifier.padding(start = 8.dp)) { Text("Mes règles de nettoyage (${f.nameRules.size})") }
        Line("Ranger automatiquement", "Films dans « ${f.moviesFolder}/Titre (Année) », séries dans « ${f.seriesFolder}/Nom/Saison N », musique par artiste et album. Une catégorie avec son propre dossier garde la priorité.", f.organize) { v -> set { it.copy(organize = v) } }
        Line("Extraire les archives", "zip, 7z, tar, gz, bz2, xz (et RAR avec l'extension RAR) à la fin du téléchargement, dans un dossier à côté. L'archive est gardée (elle reste partagée).", f.extract) { v -> set { it.copy(extract = v) } }
        RarExtensionCard(vm)
        Line("Supprimer l'archive après extraction", "Elle part à la corbeille et n'est plus partagée", f.deleteArchive) { v -> set { it.copy(deleteArchive = v) } }
        Row(Modifier.fillMaxWidth().clickable { days = true }.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Column {
                Text("Corbeille", style = MaterialTheme.typography.titleMedium)
                Text(if (f.trashDays > 0) "Garder ${f.trashDays} jours" else "Effacer tout de suite (après « Annuler »)", style = MaterialTheme.typography.bodySmall)
            }
        }
        Line("Avertir avant d'ouvrir un programme", "Applis, programmes, scripts et fichiers déguisés (« film.avi.exe »)", f.warnDangerous) { v -> set { it.copy(warnDangerous = v) } }
        Line("Contrôle antivirus VirusTotal", "Seule l'empreinte du fichier est envoyée, jamais le fichier. Demande ta clé gratuite.", f.virusTotal) { v -> set { it.copy(virusTotal = v) } }
        if (f.virusTotal) {
            Line("Contrôler seul les programmes et archives terminés", "Sinon : à la demande, depuis « Mes fichiers »", f.virusTotalAuto) { v -> set { it.copy(virusTotalAuto = v) } }
            TextButton({ key = true }, Modifier.padding(start = 8.dp)) { Text(if (vm.virusTotalKey.isNullOrBlank()) "Ajouter ma clé VirusTotal" else "Changer ma clé VirusTotal") }
        }
    }
    if (rules) RulesDialog(f.nameRules, { r -> set { it.copy(nameRules = r) } }) { rules = false }
    if (key) VirusTotalKeyDialog(vm) { key = false }
    if (days) AlertDialog(
        onDismissRequest = { days = false },
        title = { Text("Corbeille") },
        text = {
            Column {
                listOf(0, 1, 3, 7, 14, 30).forEach { d ->
                    Row(Modifier.fillMaxWidth().clickable { set { it.copy(trashDays = d) }; days = false }.padding(vertical = 8.dp)) {
                        Text(if (d == 0) "Effacer tout de suite" else "$d jour" + if (d > 1) "s" else "")
                    }
                }
            }
        },
        confirmButton = { TextButton({ days = false }) { Text("Fermer") } },
    )
}

/** The RAR extension: what it is, whether it is there, and how to get it (from the project's releases). */
@Composable
fun RarExtensionCard(vm: MainViewModel) {
    val c = LocalContext.current
    val install by vm.updater.extension.collectAsState()
    val state by produceState(vm.rarExtension(), install) {
        while (true) { value = vm.rarExtension(); delay(2_000) }
    }
    var tick by remember { mutableIntStateOf(0) }
    val canInstall = remember(tick, install) { vm.updater.canInstall() }
    LaunchedEffect(Unit) { while (true) { delay(2_000); tick++ } }
    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text("Extension RAR", style = MaterialTheme.typography.titleMedium)
            when (val st = state) {
                is fr.lillite.partage.files.RarExtension.State.Ready -> {
                    Text("Installée (version ${st.version}). Les archives RAR s'extraient, même protégées par un mot de passe ou en plusieurs parties.", style = MaterialTheme.typography.bodySmall)
                    Row {
                        TextButton({ vm.openRarExtensionAbout() }) { Text("À propos et licence") }
                        TextButton({ vm.installRarExtension() }, enabled = canInstall) { Text("Mettre à jour") }
                    }
                }
                fr.lillite.partage.files.RarExtension.State.OtherKey -> Text(
                    "Une extension RAR est installée, mais signée par une autre clé que l'appli : elles refusent de se parler. " +
                        "Désinstalle-la, puis installe celle qui va avec cette version de l'appli.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                )
                fr.lillite.partage.files.RarExtension.State.Missing -> {
                    Text(
                        "Les archives RAR (y compris protégées par un mot de passe, RAR 5 et RAR 7) s'ouvrent avec une petite appli à part, " +
                            "l'extension RAR, publiée avec chaque version de Partage P2P. Elle est à part parce qu'elle utilise UnRAR, " +
                            "sous une licence que l'appli principale ne peut pas inclure. Elle n'a pas accès à Internet ni à tes fichiers.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (!canInstall) {
                        Text("Autorise d'abord Partage P2P à installer des applis :", Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall)
                        TextButton({ runCatching { c.startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${c.packageName}".toUri())) } }) { Text("Autoriser") }
                    }
                    Button({ vm.installRarExtension() }, Modifier.padding(top = 6.dp), enabled = canInstall && install !is fr.lillite.partage.update.Updater.ExtensionState.Downloading) {
                        Text("Installer l'extension RAR")
                    }
                }
            }
            when (val i = install) {
                fr.lillite.partage.update.Updater.ExtensionState.Searching -> Text("Recherche de l'extension dans les versions du projet…", style = MaterialTheme.typography.bodySmall)
                is fr.lillite.partage.update.Updater.ExtensionState.Downloading -> {
                    Text("Téléchargement : ${Format.size(i.done)} / ${Format.size(i.total)}", style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator({ if (i.total > 0) i.done.toFloat() / i.total else 0f }, Modifier.fillMaxWidth())
                }
                fr.lillite.partage.update.Updater.ExtensionState.Installing -> Text("Vérifiée (même clé que l'appli). Android demande ta confirmation pour l'installer.", style = MaterialTheme.typography.bodySmall)
                fr.lillite.partage.update.Updater.ExtensionState.Installed -> Text("Extension RAR installée.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                is fr.lillite.partage.update.Updater.ExtensionState.Failed -> Text(i.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                fr.lillite.partage.update.Updater.ExtensionState.Idle -> Unit
            }
        }
    }
}

@Composable
private fun Line(title: String, summary: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!value) }.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(value, onChange)
    }
}

@Composable
private fun RulesDialog(current: List<NameRule>, save: (List<NameRule>) -> Unit, close: () -> Unit) {
    var list by remember { mutableStateOf(current) }
    var find by remember { mutableStateOf("") }
    var replace by remember { mutableStateOf("") }
    var regex by remember { mutableStateOf(false) }
    var sample by remember { mutableStateOf("Mon.Film.2020.VOSTFR.1080p.mkv") }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Règles de nettoyage") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Appliquées après le nettoyage automatique, dans l'ordre.", style = MaterialTheme.typography.bodySmall)
                list.forEachIndexed { i, r ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("« ${r.find} » → « ${r.replace} »" + if (r.regex) " (expression)" else "", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton({ list = list.filterIndexed { j, _ -> j != i } }) { Text("Retirer") }
                    }
                }
                OutlinedTextField(find, { find = it }, label = { Text("Chercher") }, singleLine = true)
                OutlinedTextField(replace, { replace = it }, label = { Text("Remplacer par (vide : retirer)") }, singleLine = true)
                Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(regex, { regex = it }); Text("Expression régulière") }
                TextButton({ if (find.isNotEmpty()) { list = list + NameRule(find, replace, regex); find = ""; replace = "" } }) { Text("Ajouter la règle") }
                OutlinedTextField(sample, { sample = it }, label = { Text("Essai") }, singleLine = true)
                Text("Résultat : " + fr.lillite.partage.core.files.NameCleaner.clean(sample, list.map { fr.lillite.partage.core.files.NameCleaner.Rule(it.find, it.replace, it.regex) }), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton({ save(list); close() }) { Text("Enregistrer") } },
        dismissButton = { TextButton(close) { Text("Annuler") } },
    )
}

/** The VirusTotal key, with how to get it (verified link: docs.virustotal.com/reference/overview). */
@Composable
private fun VirusTotalKeyDialog(vm: MainViewModel, close: () -> Unit) {
    val c = LocalContext.current
    var key by remember { mutableStateOf(vm.virusTotalKey.orEmpty()) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Clé VirusTotal") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Comment l'obtenir (gratuit, 2 minutes) :", style = MaterialTheme.typography.titleSmall)
                Text("1. Ouvre virustotal.com et crée un compte gratuit (« Sign up »), puis confirme ton e-mail.")
                Text("2. Une fois connecté, ouvre la page de ta clé avec le bouton ci-dessous.")
                Text("3. Copie la longue suite de lettres et de chiffres, puis colle-la ici.")
                TextButton({ runCatching { c.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, "https://www.virustotal.com/gui/my-apikey".toUri())) } }) { Text("Ouvrir la page de ma clé") }
                Text("Clé gratuite : 4 contrôles par minute et 500 par jour, pour un usage personnel ; l'appli respecte ces limites seule.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(key, { key = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Clé API") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                Text("Elle est chiffrée par le téléphone et n'est jamais incluse dans les sauvegardes ni les rapports.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton({ vm.virusTotalKey = key; close() }) { Text("Enregistrer") } },
        dismissButton = { TextButton(close) { Text("Annuler") } },
    )
}
