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
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.importer.ClientCatalog
import fr.lillite.partage.bittorrent.importer.DiskImportFolder
import fr.lillite.partage.bittorrent.importer.ImportClient
import fr.lillite.partage.bittorrent.importer.ImportFolder
import fr.lillite.partage.bittorrent.importer.ImportScan
import fr.lillite.partage.bittorrent.importer.LibtorrentResumeImport
import fr.lillite.partage.bittorrent.importer.PathMapping
import fr.lillite.partage.bittorrent.importer.QbtBackup
import fr.lillite.partage.bittorrent.importer.TransmissionImport
import fr.lillite.partage.bittorrent.importer.UTorrentImport
import fr.lillite.partage.bittorrent.importer.ZipImportFolder
import fr.lillite.partage.core.TorrentFiles
import fr.lillite.partage.files.openToReplace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Route of the page (LF-4, LF-5): BitTorrent › Outils. */
internal const val BT_IMPORT_PAGE = "bt-import"

/** What an import did, for the report (LF-4). */
internal data class ImportReport(val imported: Int, val already: Int, val missingFiles: Int, val errors: List<String>)

/**
 * LF-4, LF-5: the page's state and work, kept by a ViewModel so that turning the phone or leaving
 * the page neither loses the list read nor stops an import halfway.
 */
internal class BtImportModel : androidx.lifecycle.ViewModel() {
    var client by mutableStateOf(ImportClient.QBITTORRENT)
        private set
    var folderPath by mutableStateOf<String?>(null)
        private set
    var zip by mutableStateOf<ImportFolder?>(null)
        private set
    var unreadable by mutableStateOf(false)
    var scan by mutableStateOf<ImportScan?>(null)
        private set

    /** Shown name of each torrent read (by its origin), worked out with the scan, off the main thread. */
    var names by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    var reading by mutableStateOf(false)
        private set
    var recheck by mutableStateOf(false)
    val targets = mutableStateMapOf<String, String>()
    var progress by mutableStateOf<Pair<Int, Int>?>(null)
        private set
    var report by mutableStateOf<ImportReport?>(null)
        private set
    var exported by mutableStateOf<fr.lillite.partage.bittorrent.TorrentEngine.QbtExport?>(null)
        private set
    var error by mutableStateOf<String?>(null)

    /** RS-113: the files the catalogue would read in the folder chosen (.torrent, resume data). */
    var catalogFiles by mutableStateOf(0)
        private set

    /** RS-113: the list the folder becomes, by what it holds (the client chosen when nothing tells). */
    var catalogOrigin by mutableStateOf(ClientCatalog.QBITTORRENT)
        private set

    /** RS-113: the folder's torrents into the catalogue (the index), under the client's name; nothing downloaded. */
    fun catalog(vm: MainViewModel) {
        val source = zip ?: folderPath?.let { DiskImportFolder(File(it)) } ?: return
        // the same folder chosen again after a cut resumes at its file
        val key = fr.lillite.partage.core.index.ImportResume.keyOf("$catalogOrigin|${folderPath ?: "zip"}", catalogFiles.toLong(), 0L)
        vm.catalogClientFolder(source, catalogOrigin, key)
    }

    fun choose(c: ImportClient) {
        if (c == client) return
        client = c
        // a .zip is only ever a qBittorrent BT_backup
        if (c != ImportClient.QBITTORRENT) zip = null
        rescan()
    }

    fun folder(path: String?) {
        error = null
        unreadable = path == null
        zip = null
        folderPath = path
        rescan()
    }

    fun zipFrom(open: () -> java.io.InputStream?) {
        error = null
        unreadable = false
        val g = ++generation
        reading = true
        viewModelScope.launch {
            val f = withContext(Dispatchers.IO) { runCatching { open()!!.use { ZipImportFolder.read(it) } } }
            // a folder chosen meanwhile wins
            if (g != generation) return@launch
            reading = false
            f.onSuccess {
                folderPath = null
                client = ImportClient.QBITTORRENT
                zip = it
                rescan()
            }.onFailure { error = it.message ?: it.javaClass.simpleName }
        }
    }

    /** Each reading has its number: only the last one asked shows its result. */
    private var generation = 0

    private fun rescan() {
        val g = ++generation
        scan = null
        report = null
        catalogFiles = 0
        targets.clear()
        val source = zip ?: folderPath?.let { DiskImportFolder(File(it)) }
        if (source == null) {
            reading = false
            return
        }
        val c = client
        reading = true
        viewModelScope.launch {
            var counted = 0
            var origin = ClientCatalog.nameOf(c)
            val (read, shown) = withContext(Dispatchers.IO) {
                val r = runCatching {
                    when (c) {
                        ImportClient.QBITTORRENT -> QbtBackup.scan(source)
                        ImportClient.TRANSMISSION -> TransmissionImport.scan(source)
                        ImportClient.UTORRENT -> UTorrentImport.scan(source)
                        ImportClient.LIBTORRENT -> LibtorrentResumeImport.scan(source)
                    }
                }.getOrElse { ImportScan(emptyList(), listOf(fr.lillite.partage.bittorrent.importer.ImportProblem("", it.message ?: it.javaClass.simpleName))) }
                // RS-113: what the catalogue would read there (names only: nothing is read yet)
                counted = runCatching { ClientCatalog.files(source).count() }.getOrDefault(0)
                origin = runCatching { ClientCatalog.originOf(source, c) }.getOrDefault(origin)
                r to r.torrents.associate { t -> t.origin to t.name.ifBlank { runCatching { TorrentFiles.inspect(t.torrentBytes).name }.getOrDefault(t.origin) } }
            }
            // a later choice already started its own reading
            if (g == generation) {
                names = shown
                catalogFiles = counted
                catalogOrigin = origin
                scan = read
                reading = false
            }
        }
    }

    fun import(vm: MainViewModel, unknownFolder: (String) -> String) {
        val s = scan ?: return
        if (progress != null) return
        val maps = targets.map { (from, to) -> PathMapping(from, to) }
        val again = recheck
        progress = 0 to s.torrents.size
        viewModelScope.launch {
            report = runImport(vm, s, maps, again, unknownFolder) { done -> progress = done to s.torrents.size }
            progress = null
        }
    }

    var exporting by mutableStateOf(false)
        private set

    fun export(vm: MainViewModel, out: () -> java.io.OutputStream?) {
        if (exporting) return
        error = null
        exporting = true
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                runCatching {
                    val e = vm.bt.exportAllForQbittorrent()
                    out()!!.use { ZipImportFolder.write(e.files, it) }
                    e
                }
            }.onSuccess { exported = it }.onFailure { error = it.message ?: it.javaClass.simpleName }
            exporting = false
        }
    }
}

/** LF-1 to LF-5: take over another client's list, or export ours in qBittorrent's format. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BtImportScreen(vm: MainViewModel) {
    // the application's context: the work goes on in the ViewModel past a rotation
    val ctx = LocalContext.current.applicationContext
    val m: BtImportModel = androidx.lifecycle.viewmodel.compose.viewModel()
    var pickingFor by rememberSaveable { mutableStateOf<String?>(null) }

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        vm.resolvePath(uri) { p -> m.folder(p) }
    }
    val pickZip = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        m.zipFrom { ctx.contentResolver.openInputStream(uri) }
    }
    val pickTarget = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val root = pickingFor
        pickingFor = null
        if (uri == null || root == null) return@rememberLauncherForActivityResult
        vm.resolvePath(uri) { p ->
            if (p != null) {
                m.targets[root] = p
                m.unreadable = false
            } else {
                m.unreadable = true
            }
        }
    }
    val exportTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        m.export(vm) { ctx.contentResolver.openToReplace(uri) }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).testTag("bt-import"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.lf_import_intro), style = MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ImportClient.entries.forEach { c ->
                FilterChip(m.client == c, { m.choose(c) }, label = { Text(stringResource(clientName(c))) }, modifier = Modifier.testTag("import-client-${c.name.lowercase()}"))
            }
        }
        Text(stringResource(clientHint(m.client)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ pickFolder.launch(null) }) { Text(stringResource(R.string.lf_choisir_dossier)) }
            if (m.client == ImportClient.QBITTORRENT) OutlinedButton({ pickZip.launch(arrayOf("application/zip", "application/x-zip-compressed", "*/*")) }) { Text(stringResource(R.string.lf_choisir_zip)) }
        }
        if (m.unreadable) Text(stringResource(R.string.lf_dossier_illisible), color = MaterialTheme.colorScheme.error)
        m.folderPath?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
        if (m.reading) {
            Text(stringResource(R.string.lf_lecture))
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        m.scan?.let { s ->
            ScanCard(s, m.names, m.targets, m.recheck, { m.recheck = it }) { root ->
                pickingFor = root
                pickTarget.launch(null)
            }
            val p = m.progress
            if (p != null) {
                Text(stringResource(R.string.lf_import_en_cours, p.first, p.second))
                LinearProgressIndicator({ if (p.second == 0) 0f else p.first.toFloat() / p.second }, Modifier.fillMaxWidth())
            } else if (s.torrents.isNotEmpty()) {
                Button({ m.import(vm) { path -> ctx.getString(R.string.lf_chemin_absent, path) } }, Modifier.testTag("import-lancer")) {
                    Text(stringResource(R.string.lf_importer_tout) + " (" + s.torrents.size + ")")
                }
            }
            CatalogChoice(vm, m)
        }
        m.report?.let { ReportCard(it) }
        m.error?.let { Text(stringResource(R.string.lf_erreur, it), color = MaterialTheme.colorScheme.error) }

        HorizontalDivider()
        Text(stringResource(R.string.lf_exporter_titre), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.lf_exporter_aide), style = MaterialTheme.typography.bodySmall)
        OutlinedButton({ exportTo.launch("BT_backup.zip") }, Modifier.testTag("export-qbt"), enabled = !m.exporting) { Text(stringResource(R.string.lf_exporter)) }
        if (m.exporting) LinearProgressIndicator(Modifier.fillMaxWidth())
        m.exported?.let { e ->
            Text(pluralStringResource(R.plurals.lf_exporte, e.exported, e.exported))
            if (e.skipped.isNotEmpty()) Text(pluralStringResource(R.plurals.lf_export_ignores, e.skipped.size, e.skipped.size), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun ScanCard(s: ImportScan, names: Map<String, String>, targets: MutableMap<String, String>, recheck: Boolean, setRecheck: (Boolean) -> Unit, pick: (String) -> Unit) {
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
            Row(Modifier.fillMaxWidth().toggleable(recheck, role = Role.Switch, onValueChange = setRecheck), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.lf_reverifier))
                    Text(stringResource(R.string.lf_reverifier_aide), style = MaterialTheme.typography.bodySmall)
                }
                Switch(recheck, null)
            }
            HorizontalDivider()
            s.torrents.take(PREVIEW_MAX).forEach { t ->
                val name = names[t.origin] ?: t.origin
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
private suspend fun runImport(vm: MainViewModel, s: ImportScan, maps: List<PathMapping>, recheck: Boolean, unknownFolder: (String) -> String, progress: (Int) -> Unit): ImportReport {
    var imported = 0
    var already = 0
    var missing = 0
    val errors = ArrayList<String>()
    s.torrents.forEachIndexed { i, t ->
        progress(i)
        val target = PathMapping.apply(t.savePath, maps)
        // a folder of the other computer (« C:/… », « /home/… ») that no choice led to a folder of the phone
        val (there, inList) = withContext(Dispatchers.IO) {
            val id = runCatching { vm.bt.preview(t.torrentBytes).id }.getOrNull()
            File(target).let { it.isAbsolute && it.isDirectory } to (id != null && vm.torrents.value.any { it.id == id })
        }
        if (inList) {
            already++
            return@forEachIndexed
        }
        if (!there) {
            errors += t.origin + " : " + unknownFolder(target)
            return@forEachIndexed
        }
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
    ImportClient.LIBTORRENT -> R.string.lf_client_libtorrent
}

private fun clientHint(c: ImportClient) = when (c) {
    ImportClient.QBITTORRENT -> R.string.lf_ou_qbt
    ImportClient.TRANSMISSION -> R.string.lf_ou_transmission
    ImportClient.UTORRENT -> R.string.lf_ou_utorrent
    ImportClient.LIBTORRENT -> R.string.lf_ou_libtorrent
}

/** RS-113: the torrents of the folder into the catalogue, as a list of their own, without downloading them. */
@Composable
private fun CatalogChoice(vm: MainViewModel, m: BtImportModel) {
    if (m.catalogFiles == 0) return
    val running by vm.indexImport.collectAsState()
    Text(stringResource(R.string.lf_catalogue_aide, m.catalogOrigin), style = MaterialTheme.typography.bodySmall)
    OutlinedButton({ m.catalog(vm) }, Modifier.testTag("import-catalogue"), enabled = running == null) {
        Text(pluralStringResource(R.plurals.lf_catalogue_ajouter, m.catalogFiles, m.catalogFiles))
    }
    running?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
}
