package fr.lillite.partage.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.bittorrent.CreateRequest
import fr.lillite.partage.bittorrent.RateSchedule
import fr.lillite.partage.bittorrent.TorrentCreator
import fr.lillite.partage.bittorrent.TorrentVersion
import fr.lillite.partage.core.Format
import kotlinx.coroutines.delay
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

@Composable
fun CreateTorrentScreen(vm: MainViewModel) {
    val state by vm.creation.collectAsState()
    var source by rememberSaveable { mutableStateOf<String?>(null) }
    var browsing by remember { mutableStateOf(false) }
    var trackers by rememberSaveable { mutableStateOf("") }
    var webSeeds by rememberSaveable { mutableStateOf("") }
    var comment by rememberSaveable { mutableStateOf("") }
    var private by rememberSaveable { mutableStateOf(false) }
    var version by rememberSaveable { mutableStateOf(TorrentVersion.HYBRID) }
    var pieceSize by rememberSaveable { mutableIntStateOf(0) }
    var seed by rememberSaveable { mutableStateOf(true) }
    var pieceMenu by remember { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-bittorrent")) { uri -> uri?.let { vm.saveCreated(it) } }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Fichier ou dossier à partager", style = MaterialTheme.typography.titleSmall)
        Text(source ?: "Aucun choisi", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        Row { OutlinedButton({ browsing = true }) { Text("Choisir…") } }
        AllFilesAccessButton()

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
        OutlinedTextField(trackers, { trackers = it }, Modifier.fillMaxWidth().heightIn(min = 96.dp), label = { Text("Trackers (un par ligne, ligne vide = niveau suivant)") })
        OutlinedTextField(webSeeds, { webSeeds = it }, Modifier.fillMaxWidth(), label = { Text("Web seeds (un par ligne)") })
        OutlinedTextField(comment, { comment = it }, Modifier.fillMaxWidth(), label = { Text("Commentaire") })
        Check("Torrent privé (DHT, PEX et LSD désactivés pour lui)", private) { private = it }
        Check("Partager tout de suite depuis cet emplacement", seed) { seed = it }

        if (state.running) {
            Text("Calcul des empreintes de ${state.name}…")
            LinearProgressIndicator(progress = { if (state.total == 0) 0f else state.piece.toFloat() / state.total }, modifier = Modifier.fillMaxWidth())
            TextButton({ vm.cancelCreation() }) { Text("Annuler") }
        } else {
            Button(
                {
                    vm.createTorrent(
                        CreateRequest(
                            source = File(source!!),
                            trackers = TorrentCreator.tiers(trackers),
                            webSeeds = webSeeds.lines(),
                            comment = comment.trim(),
                            isPrivate = private,
                            version = version,
                            pieceSize = pieceSize,
                        ),
                        seed,
                    )
                },
                enabled = source != null,
            ) { Text("Créer le torrent") }
        }
        state.error?.let { Text("Échec : $it", color = MaterialTheme.colorScheme.error) }
        if (state.result != null) {
            Text("Torrent créé" + if (seed) " et mis en partage." else ".")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ save.launch(state.name + ".torrent") }) { Text("Enregistrer le .torrent") }
                TextButton({ vm.resetCreation() }) { Text("Nouveau") }
            }
        }
    }
    if (browsing) FolderPicker(vm, pickFiles = true, close = { browsing = false }) { source = it.absolutePath; browsing = false }
    if (pieceMenu) AlertDialog(
        onDismissRequest = { pieceMenu = false },
        title = { Text("Taille des pièces") },
        text = {
            LazyColumn {
                item { Text("Automatique", Modifier.fillMaxWidth().clickable { pieceSize = 0; pieceMenu = false }.padding(10.dp)) }
                items(TorrentCreator.pieceSizes) { s ->
                    Text(Format.size(s.toLong()), Modifier.fillMaxWidth().clickable { pieceSize = s; pieceMenu = false }.padding(10.dp))
                }
            }
        },
        confirmButton = { TextButton({ pieceMenu = false }) { Text("Fermer") } },
    )
}

@Composable
private fun Check(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!value) }, verticalAlignment = Alignment.CenterVertically) {
        Checkbox(value, onChange)
        Text(label)
    }
}

/** A plain file browser over real paths: libtorrent reads files by path, not through content:// addresses. */
@Composable
fun FolderPicker(vm: MainViewModel, pickFiles: Boolean, close: () -> Unit, pick: (File) -> Unit) {
    val roots = buildList {
        add(File(vm.defaultSavePath()).parentFile ?: File(vm.defaultSavePath()))
        if (hasAllFilesAccess()) add(Environment.getExternalStorageDirectory())
    }
    var dir by remember { mutableStateOf<File?>(null) }
    val entries = dir?.listFiles()?.filter { !it.name.startsWith(".") && (pickFiles || it.isDirectory) }
        ?.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() })) ?: emptyList()
    AlertDialog(
        onDismissRequest = close,
        title = { Text(dir?.path ?: "Emplacements") },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                if (dir == null) {
                    items(roots) { r -> Text(r.path, Modifier.fillMaxWidth().clickable { dir = r }.padding(10.dp)) }
                } else {
                    item { Text("⬆ Dossier parent", Modifier.fillMaxWidth().clickable { dir = dir?.parentFile?.takeIf { it.canRead() } }.padding(10.dp)) }
                    items(entries, key = { it.path }) { f ->
                        Row(Modifier.fillMaxWidth().clickable { if (f.isDirectory) dir = f else pick(f) }.padding(10.dp)) {
                            Text((if (f.isDirectory) "📁 " else "📄 ") + f.name, Modifier.weight(1f))
                            if (!f.isDirectory) Text(Format.size(f.length()), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (entries.isEmpty()) item { Text("Dossier vide ou illisible.", Modifier.padding(10.dp)) }
                }
            }
        },
        confirmButton = { dir?.let { d -> TextButton({ pick(d) }) { Text("Choisir ce dossier") } } },
        dismissButton = { TextButton(close) { Text("Annuler") } },
    )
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
    LaunchedEffect(Unit) {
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
    val crawl by vm.bt.crawl.collectAsState()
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
        HorizontalDivider()
        Text("Index DHT local", style = MaterialTheme.typography.titleMedium)
        Stat("Exploration", if (crawl.running) "en cours" else "arrêtée (Réglages › Découverte)")
        Stat("Torrents indexés", crawl.indexed.toString())
        Stat("Empreintes vues", crawl.sampled.toString())
        Stat("Métadonnées reçues", crawl.fetched.toString())
        Stat("Nœuds en attente", crawl.nodes.toString())
    }
}

@Composable
private fun Stat(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, Modifier.weight(1f))
        Text(value, fontFamily = FontFamily.Monospace)
    }
}
