package fr.lillite.partage.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.TorrentFilesModel
import fr.lillite.partage.bittorrent.CreateRequest
import fr.lillite.partage.bittorrent.CreateRules
import fr.lillite.partage.bittorrent.RateSchedule
import fr.lillite.partage.bittorrent.TorrentCreator
import fr.lillite.partage.bittorrent.TorrentVersion
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.TorrentFiles
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/** Whether the app may read any folder of shared storage (needed to share files from anywhere). */
fun hasAllFilesAccess(): Boolean = Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()

@Composable
fun AllFilesAccessButton() {
    val ctx = LocalContext.current
    if (hasAllFilesAccess()) return
    OutlinedButton({
        runCatching {
            ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + ctx.packageName)))
        }
    }, Modifier.padding(vertical = 4.dp)) { Text("Autoriser l'accès à tous les fichiers") }
}

// ---- Create a torrent ----

/**
 * The « Créer un torrent » screen: Réglages › Outils, and the window opened from the Torrents tab,
 * the home screen, the app icon and the share menu (CT-1 to CT-23). [launch] brings a file or
 * folder already chosen (and, for a folder, the only files to check). [onShowTorrents] adds
 * « Voir dans Torrents » once the new torrent is shared.
 */
@Composable
fun CreateTorrentScreen(vm: MainViewModel, launch: fr.lillite.partage.CreateTorrentWindow.Launch? = null, onShowTorrents: (() -> Unit)? = null) {
    val state by vm.creation.collectAsState()
    val mem = remember { vm.createMemory() }
    var source by rememberSaveable(launch?.serial) { mutableStateOf(launch?.source) }
    var browsing by remember { mutableStateOf(false) }
    var trackers by rememberSaveable { mutableStateOf(mem.trackers) }
    var webSeeds by rememberSaveable { mutableStateOf(mem.webSeeds) }
    var comment by rememberSaveable { mutableStateOf("") }
    var private by rememberSaveable { mutableStateOf(mem.isPrivate) }
    var version by rememberSaveable { mutableStateOf(TorrentVersion.entries.firstOrNull { it.name == mem.version } ?: TorrentVersion.HYBRID) }
    var pieceSize by rememberSaveable { mutableIntStateOf(mem.pieceSize.takeIf { it == 0 || it in TorrentCreator.pieceSizes } ?: 0) }
    var seed by rememberSaveable { mutableStateOf(mem.seed) }
    var publicTrackers by rememberSaveable { mutableStateOf(mem.publicTrackers) }
    var pieceMenu by remember { mutableStateOf(false) }
    // CT-15, CT-16, CT-18: what libtorrent can write, and how the new torrent is shared
    var sourceTag by rememberSaveable { mutableStateOf(mem.sourceTag) }
    var creator by rememberSaveable { mutableStateOf(mem.creator) }
    var creationDate by rememberSaveable { mutableStateOf(mem.creationDate) }
    var skipHidden by rememberSaveable { mutableStateOf(mem.skipHidden) }
    var patterns by rememberSaveable { mutableStateOf(mem.excludePatterns) }
    var modTimes by rememberSaveable { mutableStateOf(mem.modificationTimes) }
    var symlinks by rememberSaveable { mutableStateOf(mem.symlinks) }
    var canonical by rememberSaveable { mutableStateOf(mem.canonicalFiles) }
    var noAttributes by rememberSaveable { mutableStateOf(mem.noAttributes) }
    var nodes by rememberSaveable { mutableStateOf(mem.dhtNodes) }
    var similar by rememberSaveable { mutableStateOf(mem.similar) }
    var collections by rememberSaveable { mutableStateOf(mem.collections) }
    var superSeeding by rememberSaveable { mutableStateOf(mem.superSeeding) }
    var category by rememberSaveable { mutableStateOf(mem.category) }
    var tags by rememberSaveable { mutableStateOf(mem.tags) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var pickError by remember { mutableStateOf<String?>(null) }
    // CT-9: files of the chosen folder, and those left out (unchecked); kept across a rotation
    var excluded by rememberSaveable(source, saver = listSaver<MutableState<Set<String>>, String>({ it.value.toList() }, { mutableStateOf(it.toSet()) })) { mutableStateOf<Set<String>>(emptySet()) }
    // a share's files are checked once, when the folder is first listed (not again on later changes)
    var keepApplied by rememberSaveable(source) { mutableStateOf(launch?.keep == null || source != launch?.source) }
    var showList by remember { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-bittorrent")) { uri -> uri?.let { vm.saveCreated(it) } }
    // CT-8: Android's own pickers, turned into a real path of the phone
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        vm.resolvePath(uri) { p -> if (p != null) { source = p; pickError = null } else pickError = NO_PATH }
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        vm.resolvePath(uri) { p -> if (p != null) { source = p; pickError = null } else pickError = NO_PATH }
    }
    val listing by produceState<fr.lillite.partage.CreationListing?>(null, source, skipHidden) {
        value = null
        val s = source ?: return@produceState
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { fr.lillite.partage.listForCreationEx(File(s), skipHidden) }
    }
    val files = listing?.files
    // Shared from another app: only the shared files of their folder are checked (CT-6).
    LaunchedEffect(files) {
        val all = files ?: return@LaunchedEffect
        if (keepApplied) return@LaunchedEffect
        val keep = launch?.keep ?: return@LaunchedEffect
        excluded = CreateRules.excludedFor(all.map { it.first }, keep)
        keepApplied = true
    }
    val isFolder = listing?.isFolder == true
    val kept = remember(files, excluded) { files.orEmpty().filter { it.first !in excluded } }
    val totalSize = remember(kept) { kept.sumOf { it.second } }
    // Nothing may be created before the folder is read and a share's selection applied (no whole folder by mistake).
    val ready = source != null && listing != null && keepApplied && listing?.readable == true && kept.isNotEmpty()
    val creationFiles: TorrentFilesModel = viewModel()

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Fichier ou dossier à partager", style = MaterialTheme.typography.titleSmall)
        Text(source?.let(::displayPath) ?: "Aucun choisi", style = MaterialTheme.typography.bodyMedium)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ browsing = true }) { Text("Parcourir…") }
            OutlinedButton({ runCatching { pickFile.launch(arrayOf("*/*")) } }) { Text("Fichier (sélecteur d'Android)") }
            OutlinedButton({ runCatching { pickFolder.launch(null) } }) { Text("Dossier (sélecteur d'Android)") }
        }
        pickError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        if (listing?.readable == false) Text("L'appli ne peut pas lire cet emplacement : autorise l'accès à tous les fichiers ci-dessous.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        AllFilesAccessButton()
        Check("Ignorer les fichiers cachés", skipHidden) { skipHidden = it }
        // LF-7: name patterns left out, with how many files of the listing they leave out
        androidx.compose.material3.OutlinedTextField(
            patterns, { patterns = it }, Modifier.fillMaxWidth().testTag("creer-motifs"), minLines = 2,
            label = { Text(androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.lf_motifs)) },
            supportingText = {
                val root = source?.trimEnd('/')
                // counted off the main thread, a short moment after the last key (50 000 files at most)
                val left by androidx.compose.runtime.produceState(0, listing, patterns, root) {
                    kotlinx.coroutines.delay(PATTERNS_PAUSE_MS)
                    value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                        val rel = listing?.files.orEmpty().map { it.first.removePrefix("$root/") }
                        fr.lillite.partage.bittorrent.CreateRules.excludedByPatterns(rel, patterns.lines()).size
                    }
                }
                Text(
                    if (patterns.isBlank()) androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.lf_motifs_aide)
                    else androidx.compose.ui.res.pluralStringResource(fr.lillite.partage.R.plurals.lf_motifs_apercu, left, left),
                    Modifier.testTag("creer-motifs-apercu"),
                )
            },
        )

        // CT-9: file by file selection
        if (isFolder) {
            val all = files
            if (all == null) Text("Lecture du dossier…", style = MaterialTheme.typography.bodySmall)
            else {
                if (listing?.truncated == true) Text("Dossier très grand : seuls les ${all.size} premiers fichiers sont listés, et seuls ceux cochés iront dans le torrent.", style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${kept.size} fichier(s) sur ${all.size} retenu(s)", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    TextButton({ showList = !showList }) { Text(if (showList) "Masquer les fichiers" else "Choisir les fichiers") }
                }
                if (showList) {
                    Row {
                        TextButton({ excluded = emptySet() }) { Text("Tout cocher") }
                        TextButton({ excluded = all.map { it.first }.toSet() }) { Text("Tout décocher") }
                    }
                    val root = source.orEmpty().trimEnd('/') + "/"
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                        items(all, key = { it.first }) { (path, size) ->
                            val on = path !in excluded
                            Row(Modifier.fillMaxWidth().clickable { excluded = if (on) excluded + path else excluded - path }, verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(on, { excluded = if (it) excluded - path else excluded + path })
                                Text(path.removePrefix(root), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                Text(Format.size(size), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }

        Text("Version", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TorrentVersion.entries.forEach { v -> FilterChip(v == version, { version = v }, { Text(v.label.substringBefore(" (")) }) }
        }
        Text(
            when (version) {
                TorrentVersion.HYBRID -> "Lisible par tous les clients, avec les garanties de v2 (fichiers vérifiés un par un)."
                TorrentVersion.V1 -> "Pour les très vieux clients."
                TorrentVersion.V2 -> "Plus léger et plus sûr, mais ignoré par les clients anciens."
            },
            style = MaterialTheme.typography.bodySmall,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Taille des pièces : " + if (pieceSize == 0) "automatique" else Format.size(pieceSize.toLong()), Modifier.weight(1f))
            TextButton({ pieceMenu = true }) { Text("Changer") }
        }
        // CT-11: what will be created
        if (source != null && files != null) {
            val chosen = if (pieceSize == 0) CreateRules.autoPieceSize(totalSize) else pieceSize
            Text(
                "${kept.size} fichier(s), ${Format.size(totalSize)} · pièces de ${Format.size(chosen.toLong())}" +
                    (if (pieceSize == 0) " (automatique)" else "") + " · environ ${CreateRules.pieceCount(totalSize, pieceSize)} pièces",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        OutlinedTextField(trackers, { trackers = it }, Modifier.fillMaxWidth().heightIn(min = 96.dp), label = { Text("Trackers (un par ligne, ligne vide = niveau suivant)") })
        Invalid("Trackers non reconnus (udp, http, https ou wss attendus)", CreateRules.invalidTrackers(trackers))
        OutlinedTextField(webSeeds, { webSeeds = it }, Modifier.fillMaxWidth(), label = { Text("Web seeds (un par ligne)") })
        Invalid("Web seeds non reconnus (adresses http ou https attendues)", CreateRules.invalidWebSeeds(webSeeds))
        OutlinedTextField(comment, { comment = it }, Modifier.fillMaxWidth(), label = { Text("Commentaire") })
        OutlinedTextField(sourceTag, { sourceTag = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Source (facultatif)") })
        Text("Étiquette demandée par certains trackers privés : les mêmes fichiers donnent alors un torrent qui leur est propre.", style = MaterialTheme.typography.bodySmall)
        Check("Torrent privé (DHT, PEX et LSD désactivés pour lui)", private) { private = it }
        if (!private) Check("Ajouter tous les trackers publics en service (un par niveau)", publicTrackers) { publicTrackers = it }
        Check("Partager tout de suite depuis cet emplacement", seed) { seed = it }
        if (seed) {
            Check("Super-seeding (envoi initial : chaque pièce part vers un seul pair à la fois)", superSeeding) { superSeeding = it }
            OutlinedTextField(category, { category = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Catégorie") })
            val known = vm.bt.meta.categories
            if (known.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState())) { known.forEach { c -> TextButton({ category = c }) { Text(c) } } }
            OutlinedTextField(tags, { tags = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Étiquettes (virgules)") })
        }

        // CT-15, CT-16: the rarer libtorrent options, folded
        TextButton({ advanced = !advanced }) { Text(if (advanced) "Masquer les options avancées" else "Options avancées") }
        if (advanced) {
            OutlinedTextField(creator, { creator = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Créé par") })
            Check("Inscrire la date de création", creationDate) { creationDate = it }
            Check("Inscrire la date de modification des fichiers", modTimes) { modTimes = it }
            Check("Garder les liens symboliques comme liens", symlinks) { symlinks = it }
            Check("Sans attributs de fichier (exécutable, caché)", noAttributes) { noAttributes = it }
            if (version == TorrentVersion.V1) Check("Aligner les fichiers sur les pièces (comme v2)", canonical) { canonical = it }
            if (!private) {
                OutlinedTextField(nodes, { nodes = it }, Modifier.fillMaxWidth(), label = { Text("Nœuds DHT (hôte:port, un par ligne)") })
                Invalid("Nœuds non reconnus", CreateRules.invalidNodes(nodes))
            }
            OutlinedTextField(similar, { similar = it }, Modifier.fillMaxWidth(), label = { Text("Torrents similaires (empreinte v1, un par ligne)") })
            Invalid("Empreintes non reconnues (40 caractères hexadécimaux)", CreateRules.invalidSimilar(similar))
            OutlinedTextField(collections, { collections = it }, Modifier.fillMaxWidth(), label = { Text("Collections (une par ligne)") })
        }

        if (state.running) {
            Text("Calcul des empreintes de ${state.name}… " + (if (state.total > 0) "${state.piece * 100 / state.total} % (${state.piece} / ${state.total} pièces)" else ""))
            LinearProgressIndicator(progress = { if (state.total == 0) 0f else state.piece.toFloat() / state.total }, modifier = Modifier.fillMaxWidth())
            TextButton({ vm.cancelCreation() }) { Text("Annuler") }
            Text("Tu peux fermer cette fenêtre : le calcul continue.", style = MaterialTheme.typography.bodySmall)
        } else {
            if (isFolder && files != null && listing?.readable == true && kept.isEmpty()) Text("Aucun fichier coché : coche au moins un fichier.", color = MaterialTheme.colorScheme.error)
            Button(
                {
                    vm.saveCreateMemory(
                        fr.lillite.partage.CreateTorrentMemory(
                            trackers = trackers, webSeeds = webSeeds, version = version.name, pieceSize = pieceSize, isPrivate = private,
                            publicTrackers = publicTrackers, seed = seed, sourceTag = sourceTag, creator = creator, creationDate = creationDate,
                            skipHidden = skipHidden, modificationTimes = modTimes, symlinks = symlinks, canonicalFiles = canonical,
                            noAttributes = noAttributes, dhtNodes = nodes, similar = similar, collections = collections,
                            superSeeding = superSeeding, category = category, tags = tags, excludePatterns = patterns,
                        ),
                    )
                    vm.createTorrent(
                        CreateRequest(
                            source = File(source!!),
                            trackers = TorrentCreator.tiers(trackers),
                            webSeeds = webSeeds.lines(),
                            comment = comment.trim(),
                            creator = creator.trim().ifEmpty { "Partage P2P" },
                            isPrivate = private,
                            version = version,
                            pieceSize = pieceSize,
                            includeModificationTimes = modTimes,
                            skipHidden = skipHidden,
                            addPublicTrackers = publicTrackers,
                            sourceTag = sourceTag.trim(),
                            includeCreationDate = creationDate,
                            symlinks = symlinks,
                            canonicalFiles = canonical,
                            noAttributes = noAttributes,
                            dhtNodes = if (private) emptyList() else nodes.lines().filter { it.isNotBlank() },
                            similar = similar.lines().filter { it.isNotBlank() },
                            collections = collections.lines().filter { it.isNotBlank() },
                            excluded = if (isFolder) excluded else emptySet(),
                            excludePatterns = patterns.lines().map { it.trim() }.filter { it.isNotEmpty() },
                            // a cut listing or a share: only what the screen listed and checked
                            included = if (isFolder && (listing?.truncated == true || launch?.keep != null && source == launch?.source)) kept.map { it.first }.toSet() else null,
                            seedSuperSeeding = superSeeding,
                            seedCategory = category,
                            seedTags = tags.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet(),
                        ),
                        seed,
                    )
                },
                enabled = ready,
            ) { Text("Créer le torrent") }
        }
        state.error?.let { Text("Échec : $it", color = MaterialTheme.colorScheme.error) }
        state.result?.let { bytes ->
            Text("Torrent créé" + if (state.seeded) " et mis en partage." else ".")
            // CT-19: what was made, read in the file itself
            val facts = remember(bytes) { runCatching { TorrentFiles.inspect(bytes) to TorrentFiles.layout(bytes) }.getOrNull() }
            facts?.let { (info, layout) ->
                Column {
                    Text(info.name, style = MaterialTheme.typography.titleSmall)
                    Text(
                        "${layout.files} fichier(s), ${Format.size(layout.totalSize)} · ${layout.pieces} pièces de ${Format.size(layout.pieceLength)}" +
                            (if (info.privateFlag) " · privé" else "") + (layout.source?.let { " · source $it" } ?: ""),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    info.v1Hash?.let { Text("v1 : $it", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                    info.v2Hash?.let { Text("v2 : $it", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                }
            }
            TorrentFileChips({ creationFiles.fromBytes(bytes, null, it) })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ save.launch(state.name + ".torrent") }) { Text("Enregistrer le .torrent") }
                TextButton({ vm.resetCreation() }) { Text("Nouveau") }
                if (state.seeded && onShowTorrents != null) TextButton(onShowTorrents) { Text("Voir dans Torrents") }
            }
        }
    }
    if (browsing) {
        FolderBrowserDialog(vm, "Fichier ou dossier à partager", source ?: vm.defaultSavePath(), close = { browsing = false }, pickFiles = true) {
            source = it.absolutePath; browsing = false; pickError = null
        }
    }
    if (pieceMenu) AlertDialog(
        onDismissRequest = { pieceMenu = false },
        title = { Text("Taille des pièces") },
        text = {
            LazyColumn {
                item { Text("Automatique", Modifier.fillMaxWidth().clickable { pieceSize = 0; pieceMenu = false }.padding(10.dp)) }
                items(TorrentCreator.pieceSizes) { s ->
                    Text(
                        Format.size(s.toLong()) + if (files != null && totalSize > 0) " · ${CreateRules.pieceCount(totalSize, s)} pièces" else "",
                        Modifier.fillMaxWidth().clickable { pieceSize = s; pieceMenu = false }.padding(10.dp),
                    )
                }
            }
        },
        confirmButton = { TextButton({ pieceMenu = false }) { Text("Fermer") } },
    )
}

private const val NO_PATH = "Cet emplacement n'a pas de chemin sur le téléphone (stockage en ligne ?) : choisis-le avec « Parcourir… »."

/** Lines the engine would not use, shown instead of being dropped in silence (CT-14). */
@Composable
private fun Invalid(title: String, lines: List<String>) {
    if (lines.isEmpty()) return
    Text(title + " : " + lines.take(5).joinToString(", ") + if (lines.size > 5) "…" else "", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
}

/**
 * The full-screen « Créer un torrent » window (CT-2), shown once in the root above any tab. Back or
 * the close button hides it; a creation in progress goes on (the Torrents tab shows it, CT-7).
 */
@Composable
fun CreateTorrentHost(vm: MainViewModel) {
    val launch by vm.createWindow.open.collectAsState()
    val l = launch ?: return
    androidx.compose.ui.window.Dialog(
        onDismissRequest = vm::closeCreateTorrent,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.IconButton(vm::closeCreateTorrent) {
                        androidx.compose.material3.Icon(Icons.Default.Close, "Fermer")
                    }
                    Text("Créer un torrent", style = MaterialTheme.typography.titleLarge)
                }
                CreateTorrentScreen(vm, l) { vm.closeCreateTorrent(); vm.goTo(fr.lillite.partage.Tabs.TORRENTS) }
            }
        }
    }
}

/** While a torrent is being created, a line at the top of the Torrents tab; a touch reopens the window (CT-7). */
@Composable
fun CreationBanner(vm: MainViewModel) {
    val state by vm.creation.collectAsState()
    if (!state.running) return
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.tertiaryContainer).clickable { vm.openCreateTorrent(resume = true) }.padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "Création de ${state.name} : " + (if (state.total > 0) "${state.piece * 100 / state.total} %" else "préparation…"),
            Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
        )
        Text("Ouvrir", color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun Check(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!value) }, verticalAlignment = Alignment.CenterVertically) {
        Checkbox(value, onChange)
        Text(label)
    }
}

// ---- IP filter ----

@Composable
fun IpFilterScreen(vm: MainViewModel) {
    val prefs by vm.settings.collectAsState()
    val bt = prefs.bt ?: vm.btSettings()
    var url by rememberSaveable { mutableStateOf(bt.ipFilterUrl) }
    var paste by rememberSaveable { mutableStateOf("") }
    var size by remember { mutableIntStateOf(0) }
    var bans by remember { mutableStateOf(emptyList<String>()) }
    WhileVisible {
        while (true) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { vm.bt.ipFilterSize() to vm.bt.bannedPeers() }.getOrNull()
            }?.let { (s, b) -> size = s; bans = b }
            delay(2000)
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Filtre IP actif", style = MaterialTheme.typography.titleMedium)
                Text("$size plages dans la liste", style = MaterialTheme.typography.bodySmall)
            }
            Switch(bt.ipFilterEnabled, { v -> vm.updateBt { it.copy(ipFilterEnabled = v) } })
        }
        Text("Formats acceptés : eMule ipfilter.dat, PeerGuardian .p2p, CIDR (IPv4 et IPv6), une adresse par ligne. Fichiers gzip acceptés.", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Adresse HTTPS de la liste") })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ vm.updateBt { it.copy(ipFilterUrl = url.trim()) }; vm.loadIpFilter(url.trim()) }, enabled = url.startsWith("https://")) { Text("Télécharger") }
            OutlinedButton({ vm.setIpFilterText("") }) { Text("Vider la liste") }
        }
        HorizontalDivider()
        OutlinedTextField(paste, { paste = it }, Modifier.fillMaxWidth().heightIn(min = 120.dp), label = { Text("Ou colle des plages ici") })
        OutlinedButton({ vm.setIpFilterText(paste); paste = "" }, enabled = paste.isNotBlank()) { Text("Remplacer la liste par ce texte") }
        HorizontalDivider()
        Text("Pairs bannis (toujours bloqués)", style = MaterialTheme.typography.titleSmall)
        if (bans.isEmpty()) Text("Aucun. Bannis un pair depuis l'onglet Pairs d'un torrent.", style = MaterialTheme.typography.bodySmall)
        bans.forEach { ip ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(ip, Modifier.weight(1f), fontFamily = FontFamily.Monospace)
                TextButton({ vm.background { vm.bt.unbanPeer(ip) } }) { Text("Débannir") }
            }
        }
    }
}

// ---- Scheduler ----

@Composable
fun SchedulerScreen(vm: MainViewModel) {
    val prefs by vm.settings.collectAsState()
    val bt = prefs.bt ?: vm.btSettings()
    val sch = bt.schedule
    fun set(s: RateSchedule) = vm.updateBt { it.copy(schedule = s) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Vitesse réduite maintenant", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Switch(bt.altSpeed, { v -> vm.updateBt { it.copy(altSpeed = v) } })
        }
        Text(
            "Limites réduites : réception " + rateLabel(bt.altDownloadLimit) + ", envoi " + rateLabel(bt.altUploadLimit) +
                ". Modifiables dans Réglages › Débits.",
            style = MaterialTheme.typography.bodySmall,
        )
        HorizontalDivider()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Planifier la vitesse réduite", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Switch(sch.enabled, { set(sch.copy(enabled = it)) })
        }
        TimeRow("De", sch.fromMinute) { set(sch.copy(fromMinute = it)) }
        TimeRow("À", sch.toMinute) { set(sch.copy(toMinute = it)) }
        if (sch.toMinute < sch.fromMinute) Text("La plage passe minuit : elle continue le lendemain matin.", style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            (1..7).forEach { d ->
                FilterChip(d in sch.days, { set(sch.copy(days = if (d in sch.days) sch.days - d else sch.days + d)) }, { Text(RateSchedule.dayLabel(d)) })
            }
        }
    }
}

private fun rateLabel(v: Int) = if (v <= 0) "illimitée" else Format.rate(v.toLong())

@Composable
private fun TimeRow(label: String, minute: Int, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("$label  %02d:%02d".format(minute / 60, minute % 60), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        TextButton({ onChange((minute - 60 + 1440) % 1440) }) { Text("−1 h") }
        TextButton({ onChange((minute - 15 + 1440) % 1440) }) { Text("−15") }
        TextButton({ onChange((minute + 15) % 1440) }) { Text("+15") }
        TextButton({ onChange((minute + 60) % 1440) }) { Text("+1 h") }
    }
}

// ---- Statistics ----

@Composable
fun StatsScreen(vm: MainViewModel) {
    val s by vm.stats.collectAsState()
    val torrents by vm.torrents.collectAsState()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Depuis toujours", style = MaterialTheme.typography.titleMedium)
        Stat("Reçu", Format.size(s.allTimeDownload))
        Stat("Envoyé", Format.size(s.allTimeUpload))
        Stat("Ratio", "%.2f".format(s.allTimeRatio))
        HorizontalDivider()
        Text("Cette session", style = MaterialTheme.typography.titleMedium)
        Stat("Reçu", Format.size(s.sessionDownload))
        Stat("Envoyé", Format.size(s.sessionUpload))
        Stat("Débit", "↓ ${Format.rate(s.downloadRate)} · ↑ ${Format.rate(s.uploadRate)}")
        Stat("Vitesse réduite", if (s.altSpeedActive) "active" else "non")
        HorizontalDivider()
        Text("Réseau", style = MaterialTheme.typography.titleMedium)
        Stat("Pairs connectés", s.peers.toString())
        Stat("Nœuds DHT", s.dhtNodes.toString())
        Stat("Torrents", "${torrents.size} (${torrents.count { it.isActive }} actifs)")
        Stat("Trafic des trackers (session)", "↓ ${Format.size(s.trackerReceived)} · ↑ ${Format.size(s.trackerSent)}")
        HorizontalDivider()
        DhtIndexDetails(vm)
    }
}

/**
 * The local DHT index in detail (RS-49, RS-56 to RS-58, RS-64, RS-70) and the import of public
 * data sets (RS-30). Shown in BitTorrent › Statistiques, the single place of the statistics
 * since lot 3b of the cahier OA (OA-23), and in the page of the « stats » route.
 */
@Composable
internal fun DhtIndexDetails(vm: MainViewModel) {
    val crawl by vm.bt.crawl.collectAsState()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Index DHT local", style = MaterialTheme.typography.titleMedium)
        Stat("Exploration", if (crawl.running) "en cours" else "arrêtée (Réglages › Découverte)")
        Stat("Torrents indexés", crawl.indexed.toString())
        // RS-64/RS-70: the index's storage and room.
        if (crawl.store.isNotEmpty()) Stat("Stockage de l'index", "${crawl.store} · ${crawl.storeBytes / 1_048_576} Mio · jusqu'à ${crawl.capacity} torrents")
        Stat("Empreintes vues", crawl.sampled.toString())
        Stat("Nouveaux torrents entendus (demandes des autres)", crawl.passive.toString())
        Stat("Rythme", when {
            crawl.fullPower && crawl.boosted -> "pleine puissance (sur secteur)"
            crawl.fullPower -> "pleine puissance (appli ouverte)"
            else -> "normal"
        })
        Stat("Nœuds interrogés par seconde", crawl.rate.toString())
        Stat("Torrents lus à la fois", crawl.workers.toString())
        Stat("Métadonnées reçues", crawl.fetched.toString())
        Stat("Nœuds en attente", crawl.nodes.toString())
        Stat("Torrents en attente de lecture", crawl.waiting.toString())
        // RS-49: where the torrents heard are lost, step by step.
        val f = crawl.funnel
        Text("Entonnoir de l'index", style = MaterialTheme.typography.titleSmall)
        Stat("Nouveaux torrents mis en file", f.queued.toString())
        Stat("Lectures essayées", f.tried.toString())
        Stat("Recherches de pairs (avec / sans pairs)", "${f.peerSearches} (${f.withPeers} / ${f.noPeers})")
        Stat("Lus par l'appli / par libtorrent", "${f.fastOk} / ${f.slowOk} sur ${f.slowTried}")
        Stat("Pairs trouvés par le nœud source / lus chez l'annonceur", "${f.fromSource} / ${f.fromAnnouncer}")
        Stat("Recherches complètes dans la DHT", f.fullSearches.toString())
        Stat("Sans pairs, remis à plus tard / revenus", "${f.parked} / ${f.retried}")
        Stat("Messages DHT envoyés / reçus / ignorés", "${f.dhtOut} / ${f.dhtIn} / ${f.dhtInDropped}")
        if (f.alertsDropped > 0) Stat("Pertes d'alertes signalées par libtorrent", f.alertsDropped.toString())
        if (f.failures.isNotEmpty()) Stat("Échecs de lecture", f.failures.entries.sortedByDescending { it.value }.joinToString(" · ") { "${failureLabel(it.key)} ${it.value}" })
        // RS-56 to RS-58: what else feeds the index.
        Stat("Vus ailleurs dans l'appli (sites, flux, index partagés)", f.seenElsewhere.toString())
        Stat("Tes propres torrents publics", f.ownTorrents.toString())
        Stat("Donnés par le scrape complet des trackers", f.fromFullScrape.toString())
        Stat("Gardés par leur nom seulement / complétés depuis", "${f.nameOnly} / ${f.nameCompleted}")
        // RS-72: the whole index on its own page
        OutlinedButton(onClick = { vm.openSettings(INDEX_PAGE) }) { Text(stringResource(R.string.index_ouvrir)) }
        HorizontalDivider()
        DataSetImport(vm)
    }
}

/** RS-30: public data sets imported into the index, only when the user asks. */
@Composable
private fun DataSetImport(vm: MainViewModel) {
    val running by vm.indexImport.collectAsState()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.importIndex(it) } }
    Text("Jeux de données publics", style = MaterialTheme.typography.titleSmall)
    Text(
        "Ajoute d'un coup des millions de torrents à l'index, pour chercher hors ligne dès maintenant. " +
            "Formats lus : fichier torrents-csv, CSV avec en-tête (par exemple un export bitmagnet), base SQLite de magnetico, compressés en .gz ou non. " +
            "Les noms interdits sont écartés comme toujours. Le téléchargement de torrents-csv est lourd (plusieurs centaines de Mo) : en Wi-Fi de préférence.",
        style = MaterialTheme.typography.bodySmall,
    )
    running?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { pick.launch(arrayOf("*/*")) }, enabled = running == null) { Text("Choisir un fichier") }
        OutlinedButton(onClick = { vm.importTorrentsCsv() }, enabled = running == null) { Text("Télécharger torrents-csv") }
    }
}

/** RS-49: the causes of a failed metadata read, in words. */
private fun failureLabel(name: String) = when (name) {
    "CONNECT" -> "injoignable"
    "HANDSHAKE" -> "poignée refusée"
    "NO_EXTENSION", "NO_METADATA" -> "sans partage des métadonnées"
    "REJECTED" -> "refus"
    "TOO_BIG" -> "trop gros"
    "BAD_HASH" -> "faux contenu"
    "TIMEOUT" -> "trop lent"
    else -> "protocole"
}

@Composable
private fun Stat(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, Modifier.weight(1f))
        Text(value, fontFamily = FontFamily.Monospace)
    }
}

/** The public trackers the app adds to public torrents: where the list comes from, how many, a refresh button. */
@Composable
fun PublicTrackersScreen(vm: MainViewModel) {
    var status by remember { mutableStateOf<fr.lillite.partage.bittorrent.PublicTrackers.Status?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    androidx.compose.runtime.LaunchedEffect(Unit) {
        status = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { vm.bt.publicTrackersStatus() }.getOrNull() }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Chaque torrent public reçoit dès son ajout tous les trackers publics en service : toutes les listes publiques " +
                "(ngosang, newTrackon, XIU2, adysec et les autres), réunies et vérifiées chaque jour par notre robot, puis par le téléphone. " +
                "Un torrent privé n'en reçoit jamais.",
            style = MaterialTheme.typography.bodyMedium,
        )
        val s = status
        if (s == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else {
            val date = if (s.generatedAt > 0) java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(s.generatedAt * 1000)) else "inconnue"
            Stat("Liste", when (s.origin) { "robot" -> "vérifiée par le robot du projet"; "telephone" -> "listes publiques lues par le téléphone"; "vide" -> "aucune"; else -> "intégrée à l'appli" })
            Stat("Mise à jour", date)
            Stat("Trackers utilisés", s.usable.toString())
            Stat("Trackers connus", s.known.toString())
            Stat("Écartés (morts, faux pairs, nuisibles…)", s.refused.toString())
            if (s.listsRead > 0) Stat("Listes lues", s.listsRead.toString() + if (s.listsFailed.isNotEmpty()) " (${s.listsFailed.size} injoignable(s))" else "")
            Stat("Trackers récoltés", "${s.harvestedAlive} en service sur ${s.harvested}")
            Stat("En pause sur ce téléphone", s.paused.toString())
            val st by vm.stats.collectAsState()
            Stat("Trafic des trackers (session)", "↓ ${Format.size(st.trackerReceived)} · ↑ ${Format.size(st.trackerSent)}")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                {
                    busy = true
                    scope.launch {
                        status = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { vm.bt.refreshPublicTrackers() }.getOrNull() } ?: status
                        busy = false
                    }
                },
                enabled = !busy,
            ) { Text(if (busy) "Actualisation…" else "Actualiser maintenant") }
        }
        Text(
            "Les familles (HTTP, I2P, IPv6, Yggdrasil, WebTorrent), la mise au repos et la récolte se règlent dans Découverte de pairs.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** LF-7: the pause after the last key before the patterns are counted again. */
private const val PATTERNS_PAUSE_MS = 300L
