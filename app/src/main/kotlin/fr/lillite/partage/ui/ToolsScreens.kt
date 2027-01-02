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
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.ui.semantics.Role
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
import fr.lillite.partage.i18n.appText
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
    }, Modifier.padding(vertical = 4.dp)) { Text(appText(R.string.outils_ecran_autoriser_acces_tous)) }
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
    // the app ended by the system meanwhile: the addresses typed are to be checked before anything is created
    var addressesLost by rememberSaveable { mutableStateOf(false) }
    var trackers by rememberTypedAddress(mem.trackers) { addressesLost = true }
    var webSeeds by rememberTypedAddress(mem.webSeeds) { addressesLost = true }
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
    val leftOut: LeftOutModel = viewModel()
    var excluded by rememberSaveable(source, saver = listSaver<MutableState<Set<String>>, String>({ leftOut.saved(it.value) }, { mutableStateOf(leftOut.restored(it)) })) { mutableStateOf<Set<String>>(emptySet()) }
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
        if (LeftOutModel.LOST in excluded) excluded = all.map { it.first }.toSet()
        if (keepApplied) return@LaunchedEffect
        val keep = launch?.keep ?: return@LaunchedEffect
        excluded = CreateRules.excludedFor(all.map { it.first }, keep)
        keepApplied = true
    }
    val isFolder = listing?.isFolder == true
    val kept = remember(files, excluded) { files.orEmpty().filter { it.first !in excluded } }
    val totalSize = remember(kept) { kept.sumOf { it.second } }
    // Nothing may be created before the folder is read and a share's selection applied (no whole folder by mistake).
    val ready = !addressesLost && source != null && listing != null && keepApplied && LeftOutModel.LOST !in excluded && listing?.readable == true && kept.isNotEmpty()
    val creationFiles: TorrentFilesModel = viewModel()

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(appText(R.string.outils_ecran_fichier_dossier_partager), style = MaterialTheme.typography.titleSmall)
        Text(source?.let(::displayPath) ?: appText(R.string.outils_ecran_aucun_choisi), style = MaterialTheme.typography.bodyMedium)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ browsing = true }) { Text(appText(R.string.outils_ecran_parcourir)) }
            OutlinedButton({ runCatching { pickFile.launch(arrayOf("*/*")) } }) { Text(appText(R.string.outils_ecran_fichier_selecteur_android)) }
            OutlinedButton({ runCatching { pickFolder.launch(null) } }) { Text(appText(R.string.outils_ecran_dossier_selecteur_android)) }
        }
        pickError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        if (listing?.readable == false) Text(appText(R.string.outils_ecran_appli_peut_lire), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        AllFilesAccessButton()
        Check(appText(R.string.outils_ecran_ignorer_fichiers_caches), skipHidden) { skipHidden = it }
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
            if (all == null) Text(appText(R.string.outils_ecran_lecture_dossier), style = MaterialTheme.typography.bodySmall)
            else {
                if (listing?.truncated == true) Text(appText(R.string.outils_ecran_dossier_tres_grand, all.size), style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(appText(R.string.outils_ecran_fichier_retenu, kept.size, all.size), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    TextButton({ showList = !showList }) { Text(if (showList) appText(R.string.outils_ecran_masquer_fichiers) else appText(R.string.outils_ecran_choisir_fichiers)) }
                }
                if (showList) {
                    Row {
                        TextButton({ excluded = emptySet() }) { Text(appText(R.string.outils_ecran_tout_cocher)) }
                        TextButton({ excluded = all.map { it.first }.toSet() }) { Text(appText(R.string.outils_ecran_tout_decocher)) }
                    }
                    val root = source.orEmpty().trimEnd('/') + "/"
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                        items(all, key = { it.first }) { (path, size) ->
                            val on = path !in excluded
                            Row(
                                Modifier.fillMaxWidth().toggleable(on, role = Role.Checkbox, onValueChange = { excluded = if (it) excluded - path else excluded + path }),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(on, null)
                                Text(path.removePrefix(root), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                Text(Format.size(size), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }

        CreatePrivacyWarning(remember(kept) { kept.map { it.first } }) { excluded = excluded + it }
        Text(appText(R.string.outils_ecran_version), style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TorrentVersion.entries.forEach { v -> FilterChip(v == version, { version = v }, { Text(v.label.substringBefore(" (")) }) }
        }
        Text(
            when (version) {
                TorrentVersion.HYBRID -> appText(R.string.outils_ecran_lisible_tous_clients)
                TorrentVersion.V1 -> appText(R.string.outils_ecran_tres_vieux_clients)
                TorrentVersion.V2 -> appText(R.string.outils_ecran_plus_leger_plus)
            },
            style = MaterialTheme.typography.bodySmall,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(appText(R.string.outils_ecran_taille_pieces) + if (pieceSize == 0) appText(R.string.outils_ecran_automatique_minuscule) else Format.size(pieceSize.toLong()), Modifier.weight(1f))
            TextButton({ pieceMenu = true }) { Text(appText(R.string.outils_ecran_changer)) }
        }
        // CT-11: what will be created
        if (source != null && files != null) {
            val chosen = if (pieceSize == 0) CreateRules.autoPieceSize(totalSize) else pieceSize
            Text(
                appText(R.string.outils_ecran_fichier_pieces, kept.size, Format.size(totalSize), Format.size(chosen.toLong())) +
                    (if (pieceSize == 0) appText(R.string.outils_ecran_automatique_entre_parentheses) else "") + appText(R.string.outils_ecran_environ_pieces, CreateRules.pieceCount(totalSize, pieceSize)),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (addressesLost) AddressesToCheck { addressesLost = false }
        OutlinedTextField(trackers, { trackers = it }, Modifier.fillMaxWidth().heightIn(min = 96.dp), label = { Text(appText(R.string.outils_ecran_trackers_ligne_ligne)) })
        Invalid(appText(R.string.outils_ecran_trackers_non_reconnus), CreateRules.invalidTrackers(trackers))
        OutlinedTextField(webSeeds, { webSeeds = it }, Modifier.fillMaxWidth(), label = { Text(appText(R.string.outils_ecran_web_seeds_ligne)) })
        Invalid(appText(R.string.outils_ecran_web_seeds_non), CreateRules.invalidWebSeeds(webSeeds))
        OutlinedTextField(comment, { comment = it }, Modifier.fillMaxWidth(), label = { Text(appText(R.string.outils_ecran_commentaire)) })
        OutlinedTextField(sourceTag, { sourceTag = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(appText(R.string.outils_ecran_source_facultatif)) })
        Text(appText(R.string.outils_ecran_etiquette_demandee_certains), style = MaterialTheme.typography.bodySmall)
        Check(appText(R.string.outils_ecran_torrent_prive_dht), private) { private = it }
        if (!private) Check(appText(R.string.outils_ecran_ajouter_tous_trackers), publicTrackers) { publicTrackers = it }
        Check(appText(R.string.outils_ecran_partager_tout_suite), seed) { seed = it }
        if (seed) {
            Check(appText(R.string.outils_ecran_super_seeding_envoi), superSeeding) { superSeeding = it }
            OutlinedTextField(category, { category = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(appText(R.string.outils_ecran_categorie)) })
            val known = vm.bt.meta.categories
            if (known.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState())) { known.forEach { c -> TextButton({ category = c }) { Text(c) } } }
            OutlinedTextField(tags, { tags = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(appText(R.string.outils_ecran_etiquettes_virgules)) })
        }

        // CT-15, CT-16: the rarer libtorrent options, folded
        TextButton({ advanced = !advanced }) { Text(if (advanced) appText(R.string.outils_ecran_masquer_options_avancees) else appText(R.string.outils_ecran_options_avancees)) }
        if (advanced) {
            OutlinedTextField(creator, { creator = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(appText(R.string.outils_ecran_cree)) })
            Check(appText(R.string.outils_ecran_inscrire_date_creation), creationDate) { creationDate = it }
            Check(appText(R.string.outils_ecran_inscrire_date_modification), modTimes) { modTimes = it }
            Check(appText(R.string.outils_ecran_garder_liens_symboliques), symlinks) { symlinks = it }
            Check(appText(R.string.outils_ecran_sans_attributs_fichier), noAttributes) { noAttributes = it }
            if (version == TorrentVersion.V1) Check(appText(R.string.outils_ecran_aligner_fichiers_pieces), canonical) { canonical = it }
            if (!private) {
                OutlinedTextField(nodes, { nodes = it }, Modifier.fillMaxWidth(), label = { Text(appText(R.string.outils_ecran_noeuds_dht_hote)) })
                Invalid(appText(R.string.outils_ecran_noeuds_non_reconnus), CreateRules.invalidNodes(nodes))
            }
            OutlinedTextField(similar, { similar = it }, Modifier.fillMaxWidth(), label = { Text(appText(R.string.outils_ecran_torrents_similaires_empreinte)) })
            Invalid(appText(R.string.outils_ecran_empreintes_non_reconnues), CreateRules.invalidSimilar(similar))
            OutlinedTextField(collections, { collections = it }, Modifier.fillMaxWidth(), label = { Text(appText(R.string.outils_ecran_collections_ligne)) })
        }

        if (state.running) {
            Text(appText(R.string.outils_ecran_calcul_empreintes, state.name) + (if (state.total > 0) appText(R.string.outils_ecran_pieces, state.piece * 100 / state.total, state.piece, state.total) else ""))
            LinearProgressIndicator(progress = { if (state.total == 0) 0f else state.piece.toFloat() / state.total }, modifier = Modifier.fillMaxWidth())
            TextButton({ vm.cancelCreation() }) { Text(appText(R.string.outils_ecran_annuler)) }
            Text(appText(R.string.outils_ecran_peux_fermer_cette), style = MaterialTheme.typography.bodySmall)
        } else {
            if (isFolder && files != null && listing?.readable == true && kept.isEmpty()) Text(appText(R.string.outils_ecran_aucun_fichier_coche), color = MaterialTheme.colorScheme.error)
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
            ) { Text(appText(R.string.outils_ecran_creer_torrent)) }
        }
        state.error?.let { Text(appText(R.string.outils_ecran_echec, it), color = MaterialTheme.colorScheme.error) }
        state.result?.let { bytes ->
            Text(appText(R.string.outils_ecran_torrent_cree) + if (state.seeded) appText(R.string.outils_ecran_mis_partage) else ".")
            // CT-19: what was made, read in the file itself
            val facts = remember(bytes) { runCatching { TorrentFiles.inspect(bytes) to TorrentFiles.layout(bytes) }.getOrNull() }
            facts?.let { (info, layout) ->
                Column {
                    Text(info.name, style = MaterialTheme.typography.titleSmall)
                    Text(
                        appText(R.string.outils_ecran_fichier_pieces2, layout.files, Format.size(layout.totalSize), layout.pieces, Format.size(layout.pieceLength)) +
                            (if (info.privateFlag) appText(R.string.outils_ecran_prive) else "") + (layout.source?.let { appText(R.string.outils_ecran_source, it) } ?: ""),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    info.v1Hash?.let { Text("v1 : $it", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                    info.v2Hash?.let { Text("v2 : $it", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                }
            }
            TorrentFileChips({ creationFiles.fromBytes(bytes, null, it) })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ save.launch(state.name + ".torrent") }) { Text(appText(R.string.outils_ecran_enregistrer_torrent)) }
                TextButton({ vm.resetCreation() }) { Text(appText(R.string.outils_ecran_nouveau)) }
                if (state.seeded && onShowTorrents != null) TextButton(onShowTorrents) { Text(appText(R.string.outils_ecran_voir_torrents)) }
            }
        }
    }
    if (browsing) {
        FolderBrowserDialog(vm, appText(R.string.outils_ecran_fichier_dossier_partager), source ?: vm.defaultSavePath(), close = { browsing = false }, pickFiles = true) {
            source = it.absolutePath; browsing = false; pickError = null
        }
    }
    if (pieceMenu) AlertDialog(
        onDismissRequest = { pieceMenu = false },
        title = { Text(appText(R.string.outils_ecran_taille_pieces2)) },
        text = {
            LazyColumn {
                item { Text(appText(R.string.outils_ecran_automatique), Modifier.fillMaxWidth().clickable { pieceSize = 0; pieceMenu = false }.padding(10.dp)) }
                items(TorrentCreator.pieceSizes) { s ->
                    Text(
                        Format.size(s.toLong()) + if (files != null && totalSize > 0) appText(R.string.outils_ecran_pieces2, CreateRules.pieceCount(totalSize, s)) else "",
                        Modifier.fillMaxWidth().clickable { pieceSize = s; pieceMenu = false }.padding(10.dp),
                    )
                }
            }
        },
        confirmButton = { TextButton({ pieceMenu = false }) { Text(appText(R.string.outils_ecran_fermer)) } },
    )
}

private val NO_PATH: String get() = appText(R.string.outils_ecran_cet_emplacement_chemin)

/** Lines the engine would not use, shown instead of being dropped in silence (CT-14). */
@Composable
private fun Invalid(title: String, lines: List<String>) {
    if (lines.isEmpty()) return
    Text(appText(R.string.outils_ecran_titre_valeurs, title, lines.take(5).joinToString(", ") + if (lines.size > 5) "…" else ""), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
}

/**
 * The full-screen « Créer un torrent » window (CT-2), shown once in the root above any tab. Back or
 * the close button hides it; a creation in progress goes on (the Torrents tab shows it, CT-7).
 */
@Composable
fun CreateTorrentHost(vm: MainViewModel) {
    val launch by vm.createWindow.open.collectAsState()
    val l = fr.lillite.partage.security.heldWhileLocked(launch) ?: return
    androidx.compose.ui.window.Dialog(
        onDismissRequest = vm::closeCreateTorrent,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.IconButton(vm::closeCreateTorrent) {
                        androidx.compose.material3.Icon(Icons.Default.Close, appText(R.string.outils_ecran_fermer))
                    }
                    Text(appText(R.string.outils_ecran_creer_torrent2), style = MaterialTheme.typography.titleLarge)
                }
                // what is typed for a file never comes back under another one shared later
                androidx.compose.runtime.key(l.source) {
                    CreateTorrentScreen(vm, l) {
                        vm.closeCreateTorrent()
                        vm.goTo(fr.lillite.partage.Tabs.TORRENTS)
                    }
                }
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
            appText(R.string.outils_ecran_creation, state.name) + (if (state.total > 0) "${state.piece * 100 / state.total} %" else appText(R.string.outils_ecran_preparation)),
            Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
        )
        Text(appText(R.string.outils_ecran_ouvrir), color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun Check(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(value, role = Role.Checkbox, onValueChange = onChange), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(value, null)
        Text(label)
    }
}

// ---- IP filter ----

@Composable
fun IpFilterScreen(vm: MainViewModel) {
    val prefs by vm.settings.collectAsState()
    val bt = prefs.bt ?: vm.btSettings()
    var urlLost by rememberSaveable { mutableStateOf(false) }
    var url by rememberTypedAddress(bt.ipFilterUrl) { urlLost = true }
    var paste by rememberTypedAddress()
    var size by remember { mutableIntStateOf(0) }
    var bans by remember { mutableStateOf(emptyList<String>()) }
    var forNow by remember { mutableStateOf(emptyList<fr.lillite.partage.bittorrent.TemporaryBan>()) }
    WhileVisible {
        while (true) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { Triple(vm.bt.ipFilterSize(), vm.bt.bannedPeers(), vm.bt.temporaryBans()) }.getOrNull()
            }?.let { (s, b, t) -> size = s; bans = b; forNow = t }
            delay(2000)
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.switchRow(bt.ipFilterEnabled) { v -> vm.updateBt { it.copy(ipFilterEnabled = v) } }, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(appText(R.string.outils_ecran_filtre_actif), style = MaterialTheme.typography.titleMedium)
                Text(appText(R.string.outils_ecran_plages_liste, size), style = MaterialTheme.typography.bodySmall)
            }
            Switch(bt.ipFilterEnabled, null, RowControl)
        }
        Text(appText(R.string.outils_ecran_formats_acceptes_emule), style = MaterialTheme.typography.bodySmall)
        if (urlLost) AddressesToCheck { urlLost = false }
        OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(appText(R.string.outils_ecran_adresse_https_liste)) })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val load = {
                vm.updateBt { it.copy(ipFilterUrl = url.trim()) }
                vm.loadIpFilter(url.trim())
            }
            Button(load, enabled = !urlLost && url.startsWith("https://")) { Text(appText(R.string.outils_ecran_telecharger)) }
            OutlinedButton({ vm.setIpFilterText("") }) { Text(appText(R.string.outils_ecran_vider_liste)) }
        }
        HorizontalDivider()
        OutlinedTextField(paste, { paste = it }, Modifier.fillMaxWidth().heightIn(min = 120.dp), label = { Text(appText(R.string.outils_ecran_colle_plages_ici)) })
        OutlinedButton({ vm.setIpFilterText(paste); paste = "" }, enabled = paste.isNotBlank()) { Text(appText(R.string.outils_ecran_remplacer_liste_texte)) }
        HorizontalDivider()
        Text(appText(R.string.outils_ecran_pairs_bannis_toujours), style = MaterialTheme.typography.titleSmall)
        if (bans.isEmpty()) Text(appText(R.string.outils_ecran_aucun_bannis_pair), style = MaterialTheme.typography.bodySmall)
        bans.forEach { ip ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(ip, Modifier.weight(1f), fontFamily = FontFamily.Monospace)
                TextButton({ vm.background { vm.bt.unbanPeer(ip) } }) { Text(appText(R.string.outils_ecran_debannir)) }
            }
        }
        // LD-45: those our own rules keep out for a while
        Text(appText(R.string.outils_ecran_pairs_bannis_moment), style = MaterialTheme.typography.titleSmall)
        Text(
            appText(if (forNow.isEmpty()) R.string.outils_ecran_aucun_banni_moment else R.string.outils_ecran_banni_moment_aide),
            style = MaterialTheme.typography.bodySmall,
        )
        val time = remember { java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT) }
        forNow.forEach { b ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(b.address, fontFamily = FontFamily.Monospace)
                    Text(appText(R.string.outils_ecran_banni_jusqu, time.format(java.util.Date(b.until)), b.reason), style = MaterialTheme.typography.bodySmall)
                }
                TextButton({ forNow = forNow - b; vm.background { vm.bt.liftTemporaryBan(b.address) } }) { Text(appText(R.string.outils_ecran_debannir)) }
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
        Row(Modifier.switchRow(bt.altSpeed) { v -> vm.updateBt { it.copy(altSpeed = v) } }, verticalAlignment = Alignment.CenterVertically) {
            Text(appText(R.string.outils_ecran_vitesse_reduite_maintenant), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Switch(bt.altSpeed, null, RowControl)
        }
        Text(
            appText(R.string.outils_ecran_limites_reduites, rateLabel(bt.altDownloadLimit), rateLabel(bt.altUploadLimit)),
            style = MaterialTheme.typography.bodySmall,
        )
        HorizontalDivider()
        Row(Modifier.switchRow(sch.enabled) { set(sch.copy(enabled = it)) }, verticalAlignment = Alignment.CenterVertically) {
            Text(appText(R.string.outils_ecran_planifier_vitesse_reduite), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Switch(sch.enabled, null, RowControl)
        }
        TimeRow(appText(R.string.outils_ecran_de), sch.fromMinute) { set(sch.copy(fromMinute = it)) }
        TimeRow(appText(R.string.outils_ecran_a), sch.toMinute) { set(sch.copy(toMinute = it)) }
        if (sch.toMinute < sch.fromMinute) Text(appText(R.string.outils_ecran_plage_passe_minuit), style = MaterialTheme.typography.bodySmall)
        DayChips(sch.days) { set(sch.copy(days = it)) }
    }
}

private fun rateLabel(v: Int) = if (v <= 0) appText(R.string.outils_ecran_illimitee) else Format.rate(v.toLong())

@Composable
private fun TimeRow(label: String, minute: Int, onChange: (Int) -> Unit) {
    TextAndButtons(buttons = {
        TextButton({ onChange((minute - 60 + 1440) % 1440) }) { Text("−1 h") }
        TextButton({ onChange((minute - 15 + 1440) % 1440) }) { Text("−15") }
        TextButton({ onChange((minute + 15) % 1440) }) { Text("+15") }
        TextButton({ onChange((minute + 60) % 1440) }) { Text("+1 h") }
    }) { Text("$label  %02d:%02d".format(minute / 60, minute % 60), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge) }
}

// ---- Statistics ----

@Composable
fun StatsScreen(vm: MainViewModel) {
    val s by vm.stats.collectAsState()
    val torrents by vm.torrents.collectAsState()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(appText(R.string.outils_ecran_depuis_toujours), style = MaterialTheme.typography.titleMedium)
        Stat(appText(R.string.outils_ecran_recu), Format.size(s.allTimeDownload))
        Stat(appText(R.string.outils_ecran_envoye), Format.size(s.allTimeUpload))
        Stat(appText(R.string.outils_ecran_ratio), "%.2f".format(s.allTimeRatio))
        HorizontalDivider()
        Text(appText(R.string.outils_ecran_cette_session), style = MaterialTheme.typography.titleMedium)
        Stat(appText(R.string.outils_ecran_recu), Format.size(s.sessionDownload))
        Stat(appText(R.string.outils_ecran_envoye), Format.size(s.sessionUpload))
        Stat(appText(R.string.outils_ecran_debit), "↓ ${Format.rate(s.downloadRate)} · ↑ ${Format.rate(s.uploadRate)}")
        Stat(appText(R.string.outils_ecran_vitesse_reduite), if (s.altSpeedActive) appText(R.string.outils_ecran_active) else appText(R.string.outils_ecran_non))
        HorizontalDivider()
        Text(appText(R.string.outils_ecran_reseau), style = MaterialTheme.typography.titleMedium)
        Stat(appText(R.string.outils_ecran_pairs_connectes), s.peers.toString())
        Stat(appText(R.string.outils_ecran_noeuds_dht), s.dhtNodes.toString())
        Stat(appText(R.string.outils_ecran_torrents), appText(R.string.outils_ecran_actifs, torrents.size, torrents.count { it.isActive }))
        Stat(appText(R.string.outils_ecran_trafic_trackers_session), "↓ ${Format.size(s.trackerReceived)} · ↑ ${Format.size(s.trackerSent)}")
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
        Text(appText(R.string.outils_ecran_index_dht_local), style = MaterialTheme.typography.titleMedium)
        Stat(appText(R.string.outils_ecran_exploration), if (crawl.running) appText(R.string.outils_ecran_cours) else appText(R.string.outils_ecran_arretee_reglages_decouverte))
        Stat(appText(R.string.outils_ecran_torrents_indexes), crawl.indexed.toString())
        // RS-64/RS-70: the index's storage and room.
        if (crawl.store.isNotEmpty()) Stat(appText(R.string.outils_ecran_stockage_index), appText(R.string.outils_ecran_mio_jusqu_torrents, crawl.store, crawl.storeBytes / 1_048_576, crawl.capacity))
        Stat(appText(R.string.outils_ecran_empreintes_vues), crawl.sampled.toString())
        Stat(appText(R.string.outils_ecran_nouveaux_torrents_entendus), crawl.passive.toString())
        Stat(appText(R.string.outils_ecran_rythme), when {
            crawl.fullPower && crawl.boosted -> appText(R.string.outils_ecran_pleine_puissance_secteur)
            crawl.fullPower -> appText(R.string.outils_ecran_pleine_puissance_appli)
            else -> appText(R.string.outils_ecran_normal)
        })
        Stat(appText(R.string.outils_ecran_noeuds_interroges_seconde), crawl.rate.toString())
        Stat(appText(R.string.outils_ecran_torrents_lus_fois), crawl.workers.toString())
        Stat(appText(R.string.outils_ecran_metadonnees_recues), crawl.fetched.toString())
        Stat(appText(R.string.outils_ecran_noeuds_attente), crawl.nodes.toString())
        Stat(appText(R.string.outils_ecran_torrents_attente_lecture), crawl.waiting.toString())
        // RS-49: where the torrents heard are lost, step by step.
        val f = crawl.funnel
        Text(appText(R.string.outils_ecran_entonnoir_index), style = MaterialTheme.typography.titleSmall)
        Stat(appText(R.string.outils_ecran_nouveaux_torrents_mis), f.queued.toString())
        Stat(appText(R.string.outils_ecran_lectures_essayees), f.tried.toString())
        Stat(appText(R.string.outils_ecran_recherches_pairs_sans), "${f.peerSearches} (${f.withPeers} / ${f.noPeers})")
        Stat(appText(R.string.outils_ecran_lus_appli_libtorrent), appText(R.string.outils_ecran_text, f.fastOk, f.slowOk, f.slowTried))
        Stat(appText(R.string.outils_ecran_pairs_trouves_nud), "${f.fromSource} / ${f.fromAnnouncer}")
        Stat(appText(R.string.outils_ecran_recherches_completes_dht), f.fullSearches.toString())
        Stat(appText(R.string.outils_ecran_sans_pairs_remis), "${f.parked} / ${f.retried}")
        Stat(appText(R.string.outils_ecran_messages_dht_envoyes), "${f.dhtOut} / ${f.dhtIn} / ${f.dhtInDropped}")
        if (f.alertsDropped > 0) Stat(appText(R.string.outils_ecran_pertes_alertes_signalees), f.alertsDropped.toString())
        if (f.failures.isNotEmpty()) Stat(appText(R.string.outils_ecran_echecs_lecture), f.failures.entries.sortedByDescending { it.value }.joinToString(" · ") { "${failureLabel(it.key)} ${it.value}" })
        // RS-56 to RS-58: what else feeds the index.
        Stat(appText(R.string.outils_ecran_vus_ailleurs_appli), f.seenElsewhere.toString())
        Stat(appText(R.string.outils_ecran_tes_propres_torrents), f.ownTorrents.toString())
        Stat(appText(R.string.outils_ecran_donnes_scrape_complet), f.fromFullScrape.toString())
        Stat(appText(R.string.outils_ecran_gardes_leur_nom), "${f.nameOnly} / ${f.nameCompleted}")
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
    Text(appText(R.string.outils_ecran_jeux_donnees_publics), style = MaterialTheme.typography.titleSmall)
    Text(
        appText(R.string.outils_ecran_ajoute_coup_millions),
        style = MaterialTheme.typography.bodySmall,
    )
    running?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    // RS-99: an import paused by the battery rule goes on at once if the user asks
    val paused by vm.importPaused.collectAsState()
    if (paused) OutlinedButton(onClick = { vm.importAnywayNow() }) { Text(appText(R.string.outils_ecran_importer_quand_meme)) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { pick.launch(arrayOf("*/*")) }, enabled = running == null) { Text(appText(R.string.outils_ecran_choisir_fichier)) }
        OutlinedButton(onClick = { vm.importTorrentsCsv() }, enabled = running == null) { Text(appText(R.string.outils_ecran_telecharger_torrents_csv)) }
    }
    // RS-100, RS-108: the other lists of the catalogue, here too (torrents-csv has its button above)
    PublicListsSection(vm, running, skip = setOf("torrents-csv"))
}

/** RS-49: the causes of a failed metadata read, in words. */
private fun failureLabel(name: String) = when (name) {
    "CONNECT" -> appText(R.string.outils_ecran_echec_injoignable)
    "HANDSHAKE" -> appText(R.string.outils_ecran_poignee_refusee)
    "NO_EXTENSION", "NO_METADATA" -> appText(R.string.outils_ecran_sans_partage_metadonnees)
    "REJECTED" -> appText(R.string.outils_ecran_refus)
    "TOO_BIG" -> appText(R.string.outils_ecran_trop_gros)
    "BAD_HASH" -> appText(R.string.outils_ecran_faux_contenu)
    "TIMEOUT" -> appText(R.string.outils_ecran_trop_lent)
    else -> appText(R.string.outils_ecran_protocole)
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
            appText(R.string.outils_ecran_chaque_torrent_public),
            style = MaterialTheme.typography.bodyMedium,
        )
        val s = status
        if (s == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else {
            val date = if (s.generatedAt > 0) java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(s.generatedAt * 1000)) else appText(R.string.outils_ecran_inconnue)
            Stat(
                appText(R.string.outils_ecran_liste),
                when (s.origin) {
                    "robot" -> appText(R.string.outils_ecran_verifiee_robot_projet)
                    "telephone" -> appText(R.string.outils_ecran_listes_publiques_lues)
                    "vide" -> appText(R.string.outils_ecran_aucune)
                    else -> appText(R.string.outils_ecran_integree_appli)
                },
            )
            Stat(appText(R.string.outils_ecran_mise_jour), date)
            Stat(appText(R.string.outils_ecran_trackers_utilises), s.usable.toString())
            Stat(appText(R.string.outils_ecran_trackers_connus), s.known.toString())
            Stat(appText(R.string.outils_ecran_ecartes_morts_faux), s.refused.toString())
            if (s.listsRead > 0) Stat(appText(R.string.outils_ecran_listes_lues), s.listsRead.toString() + if (s.listsFailed.isNotEmpty()) appText(R.string.outils_ecran_injoignable, s.listsFailed.size) else "")
            Stat(appText(R.string.outils_ecran_trackers_recoltes), appText(R.string.outils_ecran_service, s.harvestedAlive, s.harvested))
            Stat(appText(R.string.outils_ecran_pause_telephone), s.paused.toString())
            val st by vm.stats.collectAsState()
            Stat(appText(R.string.outils_ecran_trafic_trackers_session), "↓ ${Format.size(st.trackerReceived)} · ↑ ${Format.size(st.trackerSent)}")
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
            ) { Text(if (busy) appText(R.string.outils_ecran_actualisation) else appText(R.string.outils_ecran_actualiser_maintenant)) }
        }
        Text(
            appText(R.string.outils_ecran_familles_http_ipv),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** LF-7: the pause after the last key before the patterns are counted again. */
private const val PATTERNS_PAUSE_MS = 300L
