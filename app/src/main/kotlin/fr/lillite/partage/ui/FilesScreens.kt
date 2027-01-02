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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.material3.RadioButton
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import fr.lillite.partage.ArchiveAfter
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.NameRule
import fr.lillite.partage.R
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.TransferInfo
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.files.Danger
import fr.lillite.partage.core.files.Extractor
import fr.lillite.partage.core.resumable
import fr.lillite.partage.files.Library
import fr.lillite.partage.files.StartSchedules
import fr.lillite.partage.files.Trash
import fr.lillite.partage.i18n.appText
import fr.lillite.partage.search.VirusTotal
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/** A full page of the Home tab, with its back arrow. */
@Composable
fun FullPage(title: String, close: () -> Unit, content: @Composable () -> Unit) {
    BackHandler(onBack = close)
    val arrow = rememberBackPress()
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(arrow) { Icon(Icons.AutoMirrored.Filled.ArrowBack, appText(R.string.fichiers_ecran_retour)) }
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
    // GE-3/GE-5: the open transfer is kept by network and id, so it stays open across a rotation or a fold
    var openKey by rememberSaveable { mutableStateOf<String?>(null) }
    val open = openKey?.let { k -> list.firstOrNull { it.network.name + it.id == k } }
    androidx.compose.runtime.LaunchedEffect(openKey, list) { if (openKey != null && list.isNotEmpty() && open == null) openKey = null }
    var planFor by remember { mutableStateOf<TransferInfo?>(null) }

    // GE-2 / LF-9: on a wide screen the detail of the touched transfer opens beside the list
    val layout = rememberListDetail()
    val wide = layout.wide
    ListDetailLayout(
        layout, paneOpen = open != null, onClosePane = { openKey = null },
        pane = {
            open?.let { t ->
                androidx.compose.runtime.key(t.network.name + t.id) {
                    when (t.network) {
                        NetworkId.BITTORRENT -> TorrentDetailPane(
                            vm, t.id, onClose = { openKey = null }, onDelete = { openKey = null; vm.goTo(fr.lillite.partage.Tabs.TORRENTS) },
                            onCategory = { openKey = null; vm.goTo(fr.lillite.partage.Tabs.TORRENTS) },
                        )
                        else -> Ed2kDetailScreen(vm, t.id, inline = true) { openKey = null }
                    }
                }
            }
        },
    ) {
        Column(Modifier.fillMaxSize()) {
            FlowRow(Modifier.padding(horizontal = 12.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
                FilterChip(filter == null, { filter = null }, { Text(appText(R.string.fichiers_ecran_tous, list.size)) })
                NetworkId.entries.filter { n -> list.any { it.network == n } }.forEach { n ->
                    FilterChip(filter == n, { filter = n }, { Text("${n.label} (${list.count { it.network == n }})") })
                }
                FilterChip(active, { active = !active }, { Text(appText(R.string.fichiers_ecran_cours_seulement)) })
            }
            val shown = list.distinctBy { it.network.name + it.id }
                .filter { filter == null || it.network == filter }
                .filter { !active || it.state !in setOf(TransferState.FINISHED, TransferState.SEEDING, TransferState.PAUSED) }
                .sortedWith(compareByDescending<TransferInfo> { it.downRate }.thenBy { it.state.ordinal }.thenBy { it.name.lowercase() })
            if (shown.isEmpty()) Text(appText(R.string.fichiers_ecran_aucun_transfert), Modifier.padding(16.dp))
            LazyColumn(Modifier.fillMaxSize()) {
                items(shown, key = { it.network.name + it.id }) { t ->
                    val plan = plans.firstOrNull { it.network == t.network && it.id == t.id }
                    Column(Modifier.fillMaxWidth().clickable { openKey = t.network.name + t.id }.padding(horizontal = 16.dp, vertical = 10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(t.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "${t.network.label} · ${(t.progress * 100).toInt()} % · ${Format.size(t.doneBytes)} / ${Format.size(t.totalBytes)}" +
                                        (if (t.downRate > 0) " · ${Format.rate(t.downRate)}" else "") +
                                        (t.etaSeconds?.takeIf { t.downRate > 0 }?.let { appText(R.string.fichiers_ecran_reste_duree, Format.eta(it)) } ?: ""),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                plan?.let { Text(appText(R.string.fichiers_ecran_demarrera) + StartSchedules.describe(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                            }
                            if (t.state != TransferState.FINISHED && t.state != TransferState.SEEDING) {
                                IconButton({ planFor = t }) { Icon(Icons.Default.Schedule, appText(R.string.fichiers_ecran_demarrer_plus_tard)) }
                            }
                            if (t.state.resumable && t.state != TransferState.FINISHED) IconButton({ vm.resume(t) }) { Icon(Icons.Default.PlayArrow, appText(R.string.fichiers_ecran_reprendre)) }
                            else if (t.state != TransferState.FINISHED) IconButton({ vm.pause(t) }) { Icon(Icons.Default.Pause, appText(R.string.fichiers_ecran_pause)) }
                        }
                        LinearProgressIndicator({ t.progress }, Modifier.fillMaxWidth().padding(top = 4.dp))
                        t.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
    open?.takeIf { !wide }?.let { t ->
        when (t.network) {
            NetworkId.BITTORRENT -> TorrentDetailScreen(vm, t.id, onClose = { openKey = null }, onDelete = { openKey = null; vm.goTo(fr.lillite.partage.Tabs.TORRENTS) }, onCategory = { openKey = null; vm.goTo(fr.lillite.partage.Tabs.TORRENTS) })
            else -> Ed2kDetailScreen(vm, t.id) { openKey = null }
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
        title = { Text(appText(R.string.fichiers_ecran_demarrer_plus_tard)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(t.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                Text(appText(R.string.fichiers_ecran_transfert_attend_pause), Modifier.padding(vertical = 6.dp), style = MaterialTheme.typography.bodySmall)
                Row(Modifier.toggleable(atTime, role = Role.Checkbox, onValueChange = { atTime = it }), verticalAlignment = Alignment.CenterVertically) { Checkbox(atTime, null); Text(appText(R.string.fichiers_ecran_heure_precise)) }
                if (atTime) TimePicker(time)
                Row(Modifier.toggleable(wifi, role = Role.Checkbox, onValueChange = { wifi = it }), verticalAlignment = Alignment.CenterVertically) { Checkbox(wifi, null); Text(appText(R.string.fichiers_ecran_seulement)) }
                if (current != null) Text(appText(R.string.fichiers_ecran_prevu) + StartSchedules.describe(current), color = MaterialTheme.colorScheme.primary)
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
            }) { Text(appText(R.string.fichiers_ecran_programmer)) }
        },
        dismissButton = {
            Row {
                if (current != null) TextButton({ cancel(); close() }) { Text(appText(R.string.fichiers_ecran_annuler_programmation)) }
                TextButton(close) { Text(appText(R.string.outils_ecran_fermer)) }
            }
        },
    )
}

// ---------------------------------------------------------------------------------------------
// CF-46 and CF-47: « Mes fichiers », with « Annuler » after a deletion and the trash.
// ---------------------------------------------------------------------------------------------

// CF-62: the words are read when shown, so a change of language shows at once (an enum is built once per process)
private enum class LibrarySort(@androidx.annotation.StringRes private val text: Int) {
    RECENT(R.string.fichiers_ecran_plus_recents),
    NAME(R.string.fichiers_ecran_nom),
    SIZE(R.string.fichiers_ecran_taille),
    ;

    val label: String get() = appText(text)
}

@Composable
fun LibraryScreen(vm: MainViewModel) {
    var page by rememberSaveable { mutableStateOf("") }
    val close = { page = "" }
    // OA-93: the list comes back where it was left
    KeptPages(page, forget = { it.isNotEmpty() }) { shown ->
        when (shown) {
            "corbeille" -> FullPage(appText(R.string.fichiers_ecran_corbeille), close) { TrashScreen(vm) }

            "espace" -> FullPage(appText(R.string.fichiers_ecran_place_occupee), close) { SpaceScreen(vm) }

            // OA-26: the files settings open here too (their page stays in Réglages › Fichiers)
            "fichiers" -> FullPage(appText(R.string.fichiers_ecran_fichiers_termines), close) { FilesSettingsScreen(vm) }

            "empreintes" -> FullPage(appText(R.string.fichiers_ecran_empreintes_fichier), close) { FingerprintScreen(vm) }

            else -> LibraryList(vm) { page = it }
        }
    }
}

@Composable
private fun LibraryList(vm: MainViewModel, openPage: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var reload by remember { mutableIntStateOf(0) }
    val items by produceState<List<Library.Item>?>(null, reload) { value = vm.library() }
    var type by rememberSaveable { mutableStateOf<Library.Type?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf(LibrarySort.RECENT) }
    var menu by remember { mutableStateOf<Library.Item?>(null) }
    var undo by remember { mutableStateOf<Trash.Item?>(null) }
    val work by vm.extracting.collectAsState()
    val failed by vm.failedCopies.collectAsState()

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 12.dp), placeholder = { Text(appText(R.string.fichiers_ecran_chercher_mes_fichiers)) }, singleLine = true)
            fr.lillite.partage.player.ResumeRow(vm, reload)
            val all = items.orEmpty()
            FlowRow(Modifier.padding(horizontal = 12.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
                FilterChip(type == null, { type = null }, { Text(appText(R.string.fichiers_ecran_tout, all.size)) })
                Library.Type.entries.forEach { t ->
                    val n = all.count { it.type == t }
                    if (n > 0) FilterChip(type == t, { type = t }, { Text("${t.label} ($n)") })
                }
            }
            Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(appText(R.string.fichiers_ecran_total, Format.size(all.sumOf { it.size })), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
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
                        listOf(
                            "fichiers" to appText(R.string.fichiers_ecran_fichiers_termines),
                            "empreintes" to appText(R.string.fichiers_ecran_empreintes_fichier),
                            "espace" to appText(R.string.fichiers_ecran_place_occupee),
                            "corbeille" to appText(R.string.fichiers_ecran_corbeille),
                        ).forEach { (key, title) ->
                            DropdownMenuItem({ Text(title) }, {
                                openPage(key)
                                tools = false
                            })
                        }
                    }
                }
            }
            work?.let { w -> Text(appText(R.string.fichiers_ecran_extraction, w.name, Format.size(w.bytes)), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall) }
            if (items == null) LinearProgressIndicator(Modifier.fillMaxWidth().padding(12.dp))
            val q = fr.lillite.partage.core.normalize(query)
            val shown = all.filter { (type == null || it.type == type) && (q.isEmpty() || fr.lillite.partage.core.normalize(it.name).contains(q)) }
                .let { l -> when (sort) { LibrarySort.RECENT -> l.sortedByDescending { it.modified }; LibrarySort.NAME -> l.sortedBy { it.name.lowercase() }; LibrarySort.SIZE -> l.sortedByDescending { it.size } } }
            if (items != null && shown.isEmpty()) Text(appText(R.string.fichiers_ecran_aucun_fichier_termine), Modifier.padding(16.dp))
            // not before the files are read: an empty list would forget where it was left
            if (items != null) LazyColumn(Modifier.fillMaxSize()) {
                // PN-13: first, the finished files that could not be copied, wherever they are
                items(failed.values.toList(), key = { "copie:" + it.path }) { one ->
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                        Text(java.io.File(one.path).name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        FailedCopyLine(vm, one.path)
                    }
                }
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
                    Text(appText(R.string.fichiers_ecran_mis_corbeille, u.name), Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextButton({ vm.restore(u); undo = null; scope.launch { delay(500); reload++ } }) { Text(appText(R.string.outils_ecran_annuler)) }
                }
            }
        }
    }
    menu?.let { item -> FileActions(vm, item, close = { menu = null }, deleted = { undo = it; reload++ }) }
}

/** PN-13: the copy of a finished file to the user's folder failed: why, and « Réessayer ». Nothing when it went well. */
@Composable
internal fun FailedCopyLine(vm: MainViewModel, path: String) {
    val failed by vm.failedCopies.collectAsState()
    val one = failed[path] ?: return
    val running by vm.runningCopies.collectAsState()
    val busy = path in running
    Column(Modifier.testTag("copie-ratee")) {
        Text(
            appText(fr.lillite.partage.R.string.panne_copie_ratee) + one.reason.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty(),
            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
        )
        TextButton(
            { vm.retryCopy(path) },
            enabled = !busy,
        ) { Text(appText(if (busy) fr.lillite.partage.R.string.panne_copie_en_cours else fr.lillite.partage.R.string.panne_reessayer)) }
    }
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
                    Button({ vm.playFile(item.file)
                        close() }, Modifier.fillMaxWidth().testTag("fichier-lire")) { Text(stringResource(fr.lillite.partage.R.string.lecteur_lire)) }
                    // LG-15: straight to the TVs of the network
                    OutlinedButton({ vm.playFile(item.file, tv = true)
                        close() }, Modifier.fillMaxWidth().testTag("fichier-tele")) { Text(stringResource(fr.lillite.partage.R.string.tele_lire_sur)) }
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
                Button({ if (settings.files.warnDangerous && danger.level != Danger.Level.NONE) warn = danger else { vm.openFile(item.file); close() } }, Modifier.fillMaxWidth()) { Text(appText(R.string.outils_ecran_ouvrir)) }
                OutlinedButton({ vm.shareFile(item.file) }, Modifier.fillMaxWidth()) { Text(appText(R.string.fichiers_ecran_partager)) }
                if (archive && Extractor.kindOf(item.file) == Extractor.Kind.RAR && vm.rarExtension() !is fr.lillite.partage.files.RarExtension.State.Ready) {
                    RarExtensionCard(vm)
                }
                if (archive) OutlinedButton({
                    status = appText(R.string.fichiers_ecran_extraction2)
                    scope.launch { status = extractText(vm.extract(item.file, null)) { password = true } }
                }, Modifier.fillMaxWidth()) { Text(appText(R.string.fichiers_ecran_extraire_ici)) }
                if (settings.files.virusTotal) OutlinedButton({
                    status = appText(R.string.fichiers_ecran_controle_virustotal_seule)
                    scope.launch { status = verdictText(vm.scanVirus(item.file)) }
                }, Modifier.fillMaxWidth()) { Text(appText(R.string.fichiers_ecran_controler_virustotal)) }
                OutlinedButton({
                    scope.launch { val t = vm.trash(item.file); deleted(t); close() }
                }, Modifier.fillMaxWidth()) { Text(appText(R.string.fichiers_ecran_supprimer_corbeille)) }
            }
        },
        confirmButton = { TextButton(close) { Text(appText(R.string.outils_ecran_fermer)) } },
    )
    warn?.let { v ->
        AlertDialog(
            onDismissRequest = { warn = null },
            title = { Text(if (v.level == Danger.Level.DANGER) appText(R.string.fichiers_ecran_fichier_suspect) else appText(R.string.fichiers_ecran_attention)) },
            text = { Text(appText(R.string.fichiers_ecran_nom_raison, item.name, v.reason)) },
            confirmButton = { TextButton({ warn = null; vm.openFile(item.file); close() }) { Text(appText(R.string.fichiers_ecran_ouvrir_quand_meme)) } },
            dismissButton = { TextButton({ warn = null }) { Text(appText(R.string.fichiers_ecran_ne_pas_ouvrir)) } },
        )
    }
    if (password) PasswordDialog(item.name, { pw ->
        password = false; status = appText(R.string.fichiers_ecran_extraction2)
        scope.launch { status = extractText(vm.extract(item.file, pw)) { password = true } }
    }) { password = false }
}

private fun extractText(r: Extractor.Result, askPassword: () -> Unit): String = when (r) {
    is Extractor.Result.Done -> appText(R.string.fichiers_ecran_extrait_fichier, r.files, Format.size(r.bytes), r.dir.name)
    Extractor.Result.NeedsPassword -> { askPassword(); appText(R.string.fichiers_ecran_mot_passe_demande) }
    is Extractor.Result.Unsupported -> appText(R.string.fichiers_ecran_non_extrait_ouvrir, r.reason)
    is Extractor.Result.Failed -> appText(R.string.fichiers_ecran_echec, r.reason)
    Extractor.Result.LaterVolume -> appText(R.string.fichiers_ecran_partie_suivante_extrais)
}

private fun verdictText(v: VirusTotal.Verdict): String = when (v) {
    is VirusTotal.Verdict.Known -> when {
        v.dangerous -> appText(R.string.fichiers_ecran_dangereux_antivirus_signalent, v.malicious, v.total)
        v.doubtful -> appText(R.string.fichiers_ecran_douteux_antivirus_mefient, v.malicious + v.suspicious, v.total)
        else -> appText(R.string.fichiers_ecran_aucun_antivirus_virustotal, v.total)
    }
    VirusTotal.Verdict.Unknown -> appText(R.string.fichiers_ecran_inconnu_virustotal_personne)
    is VirusTotal.Verdict.Failed -> appText(R.string.fichiers_ecran_virustotal, v.reason)
}

@Composable
private fun verdictColor(v: VirusTotal.Verdict) =
    if (v is VirusTotal.Verdict.Known && (v.dangerous || v.doubtful)) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant

@Composable
private fun PasswordDialog(name: String, ok: (CharArray) -> Unit, close: () -> Unit) {
    var pw by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(appText(R.string.fichiers_ecran_mot_passe_archive)) },
        text = {
            Column {
                Text(name, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(pw, { pw = it }, singleLine = true, visualTransformation = PasswordVisualTransformation(), label = { Text(appText(R.string.fichiers_ecran_mot_passe)) })
                Text(appText(R.string.fichiers_ecran_enregistre_envoye), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton({ ok(pw.toCharArray()) }, enabled = pw.isNotEmpty()) { Text(appText(R.string.fichiers_ecran_extraire)) } },
        dismissButton = { TextButton(close) { Text(appText(R.string.outils_ecran_annuler)) } },
    )
}

@Composable
fun TrashScreen(vm: MainViewModel) {
    val items by vm.trashItems.collectAsState()
    val s by vm.settings.collectAsState()
    var confirm by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Text(
            if (s.files.trashDays > 0) appText(R.string.fichiers_ecran_fichiers_supprimes_restent, s.files.trashDays)
            else appText(R.string.fichiers_ecran_fichiers_supprimes_sont),
            Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
        )
        Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(appText(R.string.fichiers_ecran_element, items.size, Format.size(items.sumOf { it.bytes })), Modifier.weight(1f))
            TextButton({ confirm = true }, enabled = items.isNotEmpty()) { Text(appText(R.string.fichiers_ecran_vider)) }
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(items.sortedByDescending { it.deletedAt }, key = { it.id }) { t ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(t.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            appText(R.string.fichiers_ecran_supprime, Format.size(t.bytes)) +
                                java.text.SimpleDateFormat("d MMM HH:mm", fr.lillite.partage.core.i18n.Texts.locale).format(java.util.Date(t.deletedAt)),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    TextButton({ vm.restore(t) }) { Text(appText(R.string.fichiers_ecran_restaurer)) }
                    TextButton({ vm.eraseFromTrash(t) }) { Text(appText(R.string.fichiers_ecran_effacer)) }
                }
                HorizontalDivider()
            }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(appText(R.string.fichiers_ecran_vider_corbeille)) },
        text = { Text(appText(R.string.fichiers_ecran_element_seront_effaces, items.size)) },
        confirmButton = { TextButton({ vm.emptyTrash(); confirm = false }) { Text(appText(R.string.fichiers_ecran_vider)) } },
        dismissButton = { TextButton({ confirm = false }) { Text(appText(R.string.outils_ecran_annuler)) } },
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
        Text(appText(R.string.fichiers_ecran_libre, Format.size(s.free), Format.size(s.total)), style = MaterialTheme.typography.titleMedium)
        LinearProgressIndicator({ if (s.total > 0) 1f - s.free.toFloat() / s.total else 0f }, Modifier.fillMaxWidth().padding(vertical = 6.dp))
        Card(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Column(Modifier.padding(12.dp)) {
                s.parts.forEach { u -> Row { Text(u.label, Modifier.weight(1f)); Text("${Format.size(u.bytes)} · ${u.files}") } }
            }
        }
        Text(appText(R.string.fichiers_ecran_dossiers_plus_lourds), style = MaterialTheme.typography.titleSmall)
        s.folders.forEach { u -> Row(Modifier.padding(vertical = 2.dp)) { Text(u.label, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis); Text(Format.size(u.bytes)) } }
        Text(appText(R.string.fichiers_ecran_restes_inutilises), Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleSmall)
        if (!s.torrentsKnown) Text(appText(R.string.nettoyage_bittorrent_arrete), style = MaterialTheme.typography.bodySmall)
        if (s.leftovers.isEmpty()) Text(appText(R.string.fichiers_ecran_rien_nettoyer), style = MaterialTheme.typography.bodySmall)
        else {
            Text(appText(R.string.fichiers_ecran_rien_utilise_telechargement), style = MaterialTheme.typography.bodySmall)
            s.leftovers.forEach { l ->
                Row(Modifier.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(l.file.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${l.why} · ${Format.size(l.bytes)}" + if (l.files.size > 1) " · ${l.files.size}" else "", style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton({ scope.launch { l.files.forEach { vm.trash(it) }; reload++ } }) { Text(appText(R.string.fichiers_ecran_nettoyer)) }
                }
            }
            Button({ scope.launch { s.leftovers.flatMap { it.files }.forEach { vm.trash(it) }; reload++ } }, Modifier.padding(top = 6.dp)) {
                Text(appText(R.string.fichiers_ecran_tout_nettoyer, Format.size(s.leftovers.sumOf { it.bytes })))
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
                runCatching { vm.fingerprints(uri) { done = it } }.onSuccess { result = it }.onFailure { error = it.message ?: appText(R.string.fichiers_ecran_lecture_impossible) }
                done = -1
            }
        }
    }
    val clip = androidx.compose.ui.platform.LocalClipboardManager.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text(appText(R.string.fichiers_ecran_calcule_empreintes_fichier), style = MaterialTheme.typography.bodySmall)
        Button({ pick.launch(arrayOf("*/*")) }, Modifier.padding(vertical = 8.dp), enabled = done < 0) { Text(appText(R.string.outils_ecran_choisir_fichier)) }
        if (done >= 0) { Text(appText(R.string.fichiers_ecran_lecture, Format.size(done))); LinearProgressIndicator(Modifier.fillMaxWidth()) }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        result?.let { p ->
            Text(p.name, style = MaterialTheme.typography.titleMedium)
            Text(Format.size(p.size), style = MaterialTheme.typography.bodySmall)
            listOfNotNull("eD2k" to p.ed2k, "AICH" to p.aich, "SHA-1" to p.r.sha1, "SHA-256" to p.r.sha256, appText(R.string.fichiers_ecran_bittorrent_racine) to p.r.btV2Root)
                .filter { it.second != null }.forEach { (k, v) ->
                    Column(Modifier.fillMaxWidth().clickable { clip.setText(androidx.compose.ui.text.AnnotatedString(v!!)) }.padding(vertical = 4.dp)) {
                        Text(k, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Text(v!!, style = MaterialTheme.typography.bodySmall)
                    }
                }
            Text(appText(R.string.fichiers_ecran_touche_empreinte_copier), style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(expected, { expected = it }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text(appText(R.string.fichiers_ecran_empreinte_attendue_coller)) }, singleLine = true)
            if (expected.isNotBlank()) {
                val m = fr.lillite.partage.core.files.Fingerprint.matches(expected, p.r, p.ed2k)
                Text(
                    if (m != null) appText(R.string.fichiers_ecran_identique_fichier_intact, m) else appText(R.string.fichiers_ecran_differente_meme_fichier),
                    color = if (m != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
                // SHA-1 and eD2k (MD4) catch any damage, but someone can forge a different file with the same one.
                if (m == "SHA-1" || m == "eD2k") Text(appText(R.string.fichiers_ecran_suffit_contre_fichier, m), style = MaterialTheme.typography.bodySmall)
            }
            Text(appText(R.string.fichiers_ecran_retrouver_fichier_reseaux), Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleSmall)
            p.ed2k?.let { h ->
                OutlinedButton({
                    val name = p.name.replace("|", "_")
                    vm.download("ed2k://|file|$name|${p.size}|$h|" + (p.aich?.let { "h=$it|" } ?: "") + "/", name)
                }, Modifier.fillMaxWidth()) { Text(appText(R.string.fichiers_ecran_chercher_sources_emule)) }
            }
            OutlinedButton({ vm.search(p.name.substringBeforeLast('.'), fr.lillite.partage.core.Category.ALL) }, Modifier.fillMaxWidth()) { Text(appText(R.string.fichiers_ecran_chercher_son_nom)) }
            Text(appText(R.string.fichiers_ecran_bittorrent_permet_chercher), style = MaterialTheme.typography.bodySmall)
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
        Line(appText(R.string.fichiers_ecran_noms_propres), appText(R.string.fichiers_ecran_points_tirets_bas), f.cleanNames) { v -> set { it.copy(cleanNames = v) } }
        TextButton({ rules = true }, Modifier.padding(start = 8.dp)) { Text(appText(R.string.fichiers_ecran_mes_regles_nettoyage, f.nameRules.size)) }
        Line(appText(R.string.fichiers_ecran_ranger_automatiquement), appText(R.string.fichiers_ecran_films_titre_annee, f.moviesFolder, f.seriesFolder), f.organize) { v -> set { it.copy(organize = v) } }
        Line(appText(R.string.fichiers_ecran_extraire_archives), appText(R.string.fichiers_ecran_zip_tar_rar), f.extract) { v -> set { it.copy(extract = v) } }
        RarExtensionCard(vm)
        Line(appText(R.string.fichiers_ecran_supprimer_archive_apres), appText(R.string.fichiers_ecran_elle_part_corbeille), f.deleteArchive) { v ->
            // the torrents keep the choice shown for them just below
            set { it.copy(deleteArchive = v, archivePublic = it.archiveAfter(false)) }
        }
        ArchiveChoice(appText(R.string.fichiers_archive_publics), f.archiveAfter(false), "archive-publics") { v -> set { it.copy(archivePublic = v) } }
        ArchiveChoice(appText(R.string.fichiers_archive_prives), f.archivePrivate, "archive-prives") { v -> set { it.copy(archivePrivate = v) } }
        Row(Modifier.fillMaxWidth().clickable { days = true }.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Column {
                Text(appText(R.string.fichiers_ecran_corbeille), style = MaterialTheme.typography.titleMedium)
                Text(if (f.trashDays > 0) appText(R.string.fichiers_ecran_garder_jours, f.trashDays) else appText(R.string.fichiers_ecran_effacer_tout_suite), style = MaterialTheme.typography.bodySmall)
            }
        }
        Line(appText(R.string.fichiers_ecran_avertir_avant_ouvrir), appText(R.string.fichiers_ecran_applis_programmes_scripts), f.warnDangerous) { v -> set { it.copy(warnDangerous = v) } }
        Line(appText(R.string.fichiers_ecran_controle_antivirus_virustotal), appText(R.string.fichiers_ecran_seule_empreinte_fichier), f.virusTotal) { v -> set { it.copy(virusTotal = v) } }
        if (f.virusTotal) {
            Line(appText(R.string.fichiers_ecran_controler_seul_programmes), appText(R.string.fichiers_ecran_sinon_demande_depuis), f.virusTotalAuto) { v -> set { it.copy(virusTotalAuto = v) } }
            TextButton({ key = true }, Modifier.padding(start = 8.dp)) { Text(if (vm.virusTotalKey.isNullOrBlank()) appText(R.string.fichiers_ecran_ajouter_cle_virustotal) else appText(R.string.fichiers_ecran_changer_cle_virustotal)) }
        }
    }
    if (rules) RulesDialog(f.nameRules, { r -> set { it.copy(nameRules = r) } }) { rules = false }
    if (key) VirusTotalKeyDialog(vm) { key = false }
    if (days) AlertDialog(
        onDismissRequest = { days = false },
        title = { Text(appText(R.string.fichiers_ecran_corbeille)) },
        text = {
            Column {
                listOf(0, 1, 3, 7, 14, 30).forEach { d ->
                    Row(Modifier.fillMaxWidth().clickable { set { it.copy(trashDays = d) }; days = false }.padding(vertical = 8.dp)) {
                        Text(if (d == 0) appText(R.string.fichiers_ecran_effacer_tout_suite2) else appText(R.string.fichiers_ecran_jour, d) + if (d > 1) "s" else "")
                    }
                }
            }
        },
        confirmButton = { TextButton({ days = false }) { Text(appText(R.string.outils_ecran_fermer)) } },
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
            Text(appText(R.string.fichiers_ecran_extension_rar), style = MaterialTheme.typography.titleMedium)
            when (val st = state) {
                is fr.lillite.partage.files.RarExtension.State.Ready -> {
                    Text(appText(R.string.fichiers_ecran_installee_version_archives, st.version), style = MaterialTheme.typography.bodySmall)
                    Row {
                        TextButton({ vm.openRarExtensionAbout() }) { Text(appText(R.string.fichiers_ecran_propos_licence)) }
                        TextButton({ vm.installRarExtension() }, enabled = canInstall) { Text(appText(R.string.fichiers_ecran_mettre_jour)) }
                    }
                }
                fr.lillite.partage.files.RarExtension.State.OtherKey -> Text(
                    appText(R.string.fichiers_ecran_extension_rar_installee),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                )
                fr.lillite.partage.files.RarExtension.State.Missing -> {
                    Text(
                        appText(R.string.fichiers_ecran_archives_rar_compris),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (!canInstall) {
                        Text(appText(R.string.fichiers_ecran_autorise_abord_partage), Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall)
                        TextButton({ runCatching { c.startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${c.packageName}".toUri())) } }) { Text(appText(R.string.fichiers_ecran_autoriser)) }
                    }
                    Button({ vm.installRarExtension() }, Modifier.padding(top = 6.dp), enabled = canInstall && install !is fr.lillite.partage.update.Updater.ExtensionState.Downloading) {
                        Text(appText(R.string.fichiers_ecran_installer_extension_rar))
                    }
                }
            }
            when (val i = install) {
                fr.lillite.partage.update.Updater.ExtensionState.Searching -> Text(appText(R.string.fichiers_ecran_recherche_extension_versions), style = MaterialTheme.typography.bodySmall)
                is fr.lillite.partage.update.Updater.ExtensionState.Downloading -> {
                    Text(appText(R.string.fichiers_ecran_telechargement, Format.size(i.done), Format.size(i.total)), style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator({ if (i.total > 0) i.done.toFloat() / i.total else 0f }, Modifier.fillMaxWidth())
                }

                is fr.lillite.partage.update.Updater.ExtensionState.Unchecked -> {
                    UncheckedWarning()
                    TextButton({ vm.installRarUnchecked() }, enabled = canInstall) { Text(appText(R.string.maj_installer_quand_meme)) }
                }

                fr.lillite.partage.update.Updater.ExtensionState.Installing -> Text(appText(R.string.fichiers_ecran_verifiee_meme_cle), style = MaterialTheme.typography.bodySmall)
                fr.lillite.partage.update.Updater.ExtensionState.Installed -> Text(appText(R.string.fichiers_ecran_extension_rar_installee2), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                is fr.lillite.partage.update.Updater.ExtensionState.Failed -> Text(i.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                fr.lillite.partage.update.Updater.ExtensionState.Idle -> Unit
            }
        }
    }
}

/** CF-91: what becomes of an archive once unpacked, for one kind of torrent. */
@Composable
private fun ArchiveChoice(title: String, value: ArchiveAfter, tag: String, onChange: (ArchiveAfter) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().testTag(tag).clickable { open = true }.padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(appText(archiveLabel(value)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ArchiveAfter.entries.forEach { a ->
                    val pick = {
                        onChange(a)
                        open = false
                    }
                    Row(Modifier.fillMaxWidth().selectable(a == value, role = Role.RadioButton, onClick = pick).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(a == value, null)
                        Column(Modifier.padding(start = 12.dp)) {
                            Text(appText(archiveLabel(a)))
                            Text(appText(archiveHelp(a)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton({ open = false }) { Text(appText(R.string.outils_ecran_fermer)) } },
    )
}

private fun archiveLabel(a: ArchiveAfter): Int = when (a) {
    ArchiveAfter.DELETE -> R.string.fichiers_archive_supprimer
    ArchiveAfter.WITH_TORRENT -> R.string.fichiers_archive_avec_torrent
    ArchiveAfter.KEEP -> R.string.fichiers_archive_garder
}

private fun archiveHelp(a: ArchiveAfter): Int = when (a) {
    ArchiveAfter.DELETE -> R.string.fichiers_archive_supprimer_aide
    ArchiveAfter.WITH_TORRENT -> R.string.fichiers_archive_avec_torrent_aide
    ArchiveAfter.KEEP -> R.string.fichiers_archive_garder_aide
}

@Composable
private fun Line(title: String, summary: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(value, role = Role.Switch, onValueChange = onChange).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(value, null)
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
        title = { Text(appText(R.string.fichiers_ecran_regles_nettoyage)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(appText(R.string.fichiers_ecran_appliquees_apres_nettoyage), style = MaterialTheme.typography.bodySmall)
                list.forEachIndexed { i, r ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("« ${r.find} » → « ${r.replace} »" + if (r.regex) appText(R.string.fichiers_ecran_expression_entre_parentheses) else "", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton({ list = list.filterIndexed { j, _ -> j != i } }) { Text(appText(R.string.fichiers_ecran_retirer)) }
                    }
                }
                OutlinedTextField(find, { find = it }, label = { Text(appText(R.string.fichiers_ecran_chercher)) }, singleLine = true)
                OutlinedTextField(replace, { replace = it }, label = { Text(appText(R.string.fichiers_ecran_remplacer_vide_retirer)) }, singleLine = true)
                Row(Modifier.toggleable(regex, role = Role.Checkbox, onValueChange = { regex = it }), verticalAlignment = Alignment.CenterVertically) { Checkbox(regex, null); Text(appText(R.string.fichiers_ecran_expression_reguliere)) }
                TextButton({ if (find.isNotEmpty()) { list = list + NameRule(find, replace, regex); find = ""; replace = "" } }) { Text(appText(R.string.fichiers_ecran_ajouter_regle)) }
                OutlinedTextField(sample, { sample = it }, label = { Text(appText(R.string.fichiers_ecran_essai)) }, singleLine = true)
                Text(
                    appText(R.string.fichiers_ecran_resultat) +
                        fr.lillite.partage.core.files.NameCleaner.clean(sample, list.map { fr.lillite.partage.core.files.NameCleaner.Rule(it.find, it.replace, it.regex) }),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = { TextButton({ save(list); close() }) { Text(appText(R.string.fichiers_ecran_enregistrer)) } },
        dismissButton = { TextButton(close) { Text(appText(R.string.outils_ecran_annuler)) } },
    )
}

/** The VirusTotal key, with how to get it (verified link: docs.virustotal.com/reference/overview). */
@Composable
private fun VirusTotalKeyDialog(vm: MainViewModel, close: () -> Unit) {
    val c = LocalContext.current
    var key by remember { mutableStateOf(vm.virusTotalKey.orEmpty()) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(appText(R.string.fichiers_ecran_cle_virustotal)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(appText(R.string.fichiers_ecran_comment_obtenir_gratuit), style = MaterialTheme.typography.titleSmall)
                Text(appText(R.string.fichiers_ecran_ouvre_virustotal_com))
                Text(appText(R.string.fichiers_ecran_fois_connecte_ouvre))
                Text(appText(R.string.fichiers_ecran_copie_longue_suite))
                TextButton({ runCatching { c.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, "https://www.virustotal.com/gui/my-apikey".toUri())) } }) { Text(appText(R.string.fichiers_ecran_ouvrir_page_cle)) }
                Text(appText(R.string.fichiers_ecran_cle_gratuite_controles), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(key, { key = it.trim() }, Modifier.fillMaxWidth(), label = { Text(appText(R.string.fichiers_ecran_cle_api)) }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                Text(appText(R.string.fichiers_ecran_elle_chiffree_telephone), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton({ vm.virusTotalKey = key; close() }) { Text(appText(R.string.fichiers_ecran_enregistrer)) } },
        dismissButton = { TextButton(close) { Text(appText(R.string.outils_ecran_annuler)) } },
    )
}
