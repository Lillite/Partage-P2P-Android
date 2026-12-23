package fr.lillite.partage.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.importer.DiskImportFolder
import fr.lillite.partage.bittorrent.importer.ImportClient
import fr.lillite.partage.bittorrent.importer.ImportFolder
import fr.lillite.partage.bittorrent.importer.ImportScan
import fr.lillite.partage.bittorrent.importer.PathMapping
import fr.lillite.partage.bittorrent.importer.QbtBackup
import fr.lillite.partage.bittorrent.importer.TransmissionImport
import fr.lillite.partage.bittorrent.importer.UTorrentImport
import fr.lillite.partage.bittorrent.importer.ZipImportFolder
import fr.lillite.partage.core.TorrentFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Route of the page (LF-4, LF-5): BitTorrent › Outils. */
internal const val BT_IMPORT_PAGE = "bt-import"

/** What an import did, for the report (LF-4). */
internal data class ImportReport(val imported: Int, val already: Int, val missingFiles: Int, val errors: List<String>)

/** LF-1 to LF-5: take over another client's list, or export ours in qBittorrent's format. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BtImportScreen(vm: MainViewModel) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var client by rememberSaveable { mutableStateOf(ImportClient.QBITTORRENT) }
    var folderPath by rememberSaveable { mutableStateOf<String?>(null) }
    var zip by remember { mutableStateOf<ImportFolder?>(null) }
    var unreadable by remember { mutableStateOf(false) }
    var scan by remember { mutableStateOf<ImportScan?>(null) }
    var reading by remember { mutableStateOf(false) }
    var recheck by rememberSaveable { mutableStateOf(false) }
    val targets = remember { mutableStateMapOf<String, String>() }
    var pickingFor by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var report by remember { mutableStateOf<ImportReport?>(null) }
    var exported by remember { mutableStateOf<Int?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        vm.resolvePath(uri) { p ->
            unreadable = p == null
            zip = null
            folderPath = p
        }
    }
    val pickZip = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            reading = true
            val f = withContext(Dispatchers.IO) { runCatching { ctx.contentResolver.openInputStream(uri)!!.use { ZipImportFolder.read(it) } } }
            reading = false
            f.onSuccess {
                folderPath = null
                client = ImportClient.QBITTORRENT
                zip = it
            }.onFailure { error = it.message ?: it.javaClass.simpleName }
        }
    }
    val pickTarget = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val root = pickingFor
        pickingFor = null
        if (uri == null || root == null) return@rememberLauncherForActivityResult
        vm.resolvePath(uri) { p -> if (p != null) targets[root] = p else unreadable = true }
    }
    val exportTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    val entries = vm.bt.exportAllForQbittorrent()
                    ctx.contentResolver.openOutputStream(uri, "wt")!!.use { ZipImportFolder.write(entries, it) }
                    entries.keys.count { it.endsWith(".fastresume") }
                }
            }
            r.onSuccess { exported = it }.onFailure { error = it.message ?: it.javaClass.simpleName }
        }
    }

    LaunchedEffect(folderPath, zip, client) {
        scan = null
        report = null
        val source = zip ?: folderPath?.let { DiskImportFolder(File(it)) } ?: return@LaunchedEffect
        reading = true
        scan = withContext(Dispatchers.IO) {
            runCatching {
                when (client) {
                    ImportClient.QBITTORRENT -> QbtBackup.scan(source)
                    ImportClient.TRANSMISSION -> TransmissionImport.scan(source)
                    ImportClient.UTORRENT -> UTorrentImport.scan(source)
                }
            }.getOrElse { ImportScan(emptyList(), listOf(fr.lillite.partage.bittorrent.importer.ImportProblem("", it.message ?: it.javaClass.simpleName))) }
        }
        reading = false
        targets.clear()
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).testTag("bt-import"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.lf_import_intro), style = MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ImportClient.entries.forEach { c ->
                FilterChip(client == c, { client = c }, label = { Text(stringResource(clientName(c))) }, modifier = Modifier.testTag("import-client-${c.name.lowercase()}"))
            }
        }
        Text(stringResource(clientHint(client)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ pickFolder.launch(null) }) { Text(stringResource(R.string.lf_choisir_dossier)) }
            if (client == ImportClient.QBITTORRENT) OutlinedButton({ pickZip.launch(arrayOf("application/zip", "application/x-zip-compressed", "*/*")) }) { Text(stringResource(R.string.lf_choisir_zip)) }
        }
        if (unreadable) Text(stringResource(R.string.lf_dossier_illisible), color = MaterialTheme.colorScheme.error)
        folderPath?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
        if (reading) {
            Text(stringResource(R.string.lf_lecture))
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        scan?.let { s ->
            ScanCard(s, targets, recheck, { recheck = it }) { root ->
                pickingFor = root
                pickTarget.launch(null)
            }
            val p = progress
            if (p != null) {
                Text(stringResource(R.string.lf_import_en_cours, p.first, p.second))
                LinearProgressIndicator({ if (p.second == 0) 0f else p.first.toFloat() / p.second }, Modifier.fillMaxWidth())
            } else if (s.torrents.isNotEmpty()) {
                Button({
                    scope.launch {
                        val maps = targets.map { (from, to) -> PathMapping(from, to) }
                        report = runImport(vm, s, maps, recheck) { done -> progress = done to s.torrents.size }
                        progress = null
                    }
                }, Modifier.testTag("import-lancer")) { Text(stringResource(R.string.lf_importer_tout) + " (" + s.torrents.size + ")") }
            }
        }
        report?.let { ReportCard(it) }
        error?.let { Text(stringResource(R.string.lf_erreur, it), color = MaterialTheme.colorScheme.error) }

        HorizontalDivider()
        Text(stringResource(R.string.lf_exporter_titre), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.lf_exporter_aide), style = MaterialTheme.typography.bodySmall)
        OutlinedButton({ exportTo.launch("BT_backup.zip") }, Modifier.testTag("export-qbt")) { Text(stringResource(R.string.lf_exporter)) }
        exported?.let { Text(pluralStringResource(R.plurals.lf_exporte, it, it)) }
    }
}

@Composable
private fun ScanCard(s: ImportScan, targets: MutableMap<String, String>, recheck: Boolean, setRecheck: (Boolean) -> Unit, pick: (String) -> Unit) {
    Card(Modifier.fillMaxWidth().testTag("import-apercu")) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val roots = PathMapping.commonRoots(s.torrents.map { it.savePath })
            if (roots.isNotEmpty()) {
                Text(stringResource(R.string.lf_chemins), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.lf_chemins_aide), style = MaterialTheme.typography.bodySmall)
                roots.forEach { root ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(root, style = MaterialTheme.typography.bodySmall)
                            Text("→ " + (targets[root] ?: stringResource(R.string.lf_chemin_garde)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        }
                        TextButton({ pick(root) }) { Text(stringResource(R.string.lf_chemin_choisir)) }
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.lf_reverifier))
                    Text(stringResource(R.string.lf_reverifier_aide), style = MaterialTheme.typography.bodySmall)
                }
                Switch(recheck, setRecheck)
            }
            HorizontalDivider()
            s.torrents.take(PREVIEW_MAX).forEach { t ->
                val name = t.name.ifBlank { runCatching { TorrentFiles.inspect(t.torrentBytes).name }.getOrDefault(t.origin) }
                Text(name + if (t.paused) " · " + stringResource(R.string.lf_en_pause) else "", style = MaterialTheme.typography.bodyMedium)
                Text(listOf(t.category, t.savePath).filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (s.torrents.size > PREVIEW_MAX) Text("… +" + (s.torrents.size - PREVIEW_MAX), style = MaterialTheme.typography.labelSmall)
            if (s.problems.isNotEmpty()) {
                HorizontalDivider()
                Text(stringResource(R.string.lf_problemes), style = MaterialTheme.typography.titleSmall)
                s.problems.take(PREVIEW_MAX).forEach { Text(it.origin + " : " + it.reason, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
            }
        }
    }
}

@Composable
private fun ReportCard(r: ImportReport) {
    Card(Modifier.fillMaxWidth().testTag("import-rapport")) {
        Column(Modifier.padding(12.dp)) {
            Text(stringResource(R.string.lf_rapport), style = MaterialTheme.typography.titleSmall)
            Text(pluralStringResource(R.plurals.lf_rapport_importes, r.imported, r.imported))
            Text(pluralStringResource(R.plurals.lf_rapport_deja, r.already, r.already))
            if (r.missingFiles > 0) Text(pluralStringResource(R.plurals.lf_rapport_absents, r.missingFiles, r.missingFiles), color = MaterialTheme.colorScheme.error)
            r.errors.forEach { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
        }
    }
}

/** Adds every torrent one after the other, in the other client's order; nothing already there is replaced. */
private suspend fun runImport(vm: MainViewModel, s: ImportScan, maps: List<PathMapping>, recheck: Boolean, progress: (Int) -> Unit): ImportReport {
    var imported = 0
    var already = 0
    var missing = 0
    val errors = ArrayList<String>()
    s.torrents.forEachIndexed { i, t ->
        progress(i)
        val target = PathMapping.apply(t.savePath, maps)
        runCatching {
            val absent = withContext(Dispatchers.IO) { !File(target, t.rootName.ifBlank { TorrentFiles.inspect(t.torrentBytes).name }).exists() }
            if (absent) missing++
            vm.bt.importTorrent(t, target, recheck)
        }.onSuccess { if (it.duplicate) already++ else imported++ }
            .onFailure { errors += t.origin + " : " + (it.message ?: it.javaClass.simpleName) }
    }
    progress(s.torrents.size)
    return ImportReport(imported, already, missing, errors)
}

private const val PREVIEW_MAX = 200

private fun clientName(c: ImportClient) = when (c) {
    ImportClient.QBITTORRENT -> R.string.lf_client_qbt
    ImportClient.TRANSMISSION -> R.string.lf_client_transmission
    ImportClient.UTORRENT -> R.string.lf_client_utorrent
}

private fun clientHint(c: ImportClient) = when (c) {
    ImportClient.QBITTORRENT -> R.string.lf_ou_qbt
    ImportClient.TRANSMISSION -> R.string.lf_ou_transmission
    ImportClient.UTORRENT -> R.string.lf_ou_utorrent
}
