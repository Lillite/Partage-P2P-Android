package fr.lillite.partage.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.bittorrent.BtDetail
import fr.lillite.partage.bittorrent.BtFileTree
import fr.lillite.partage.bittorrent.BtRename
import fr.lillite.partage.bittorrent.BtTorrent
import fr.lillite.partage.bittorrent.FilePriority
import fr.lillite.partage.bittorrent.PeerRow
import fr.lillite.partage.bittorrent.PeerSort
import fr.lillite.partage.bittorrent.PeerSources
import fr.lillite.partage.bittorrent.StreamServer
import fr.lillite.partage.bittorrent.TorrentAdvanced
import fr.lillite.partage.bittorrent.TorrentRates
import fr.lillite.partage.bittorrent.TorrentReport
import fr.lillite.partage.bittorrent.secondsToRatio
import fr.lillite.partage.core.Format
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

/*
 * Lot 1b of the BitTorrent tab: what the torrent detail gains (LB-7 to LB-29). Everything here is
 * added next to the existing tabs and menu entries of TorrentDetailScreen, nothing replaces them.
 */

internal fun copyText(ctx: Context, vm: MainViewModel, label: String, text: String) {
    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(label, text))
    vm.copyMessage("$label copié")
}

internal fun shareText(ctx: Context, title: String, text: String) {
    val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, title).putExtra(Intent.EXTRA_TEXT, text)
    ctx.startActivity(Intent.createChooser(i, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** LB-7: the magnet link as a QR code, to add the torrent on another device. */
@Composable
internal fun MagnetQrDialog(d: BtDetail, close: () -> Unit) {
    var full by remember { mutableStateOf(false) }
    val link = if (full) d.magnet else d.magnetShort ?: d.magnet
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Code QR du lien magnet") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (link != null) QrCode(link, Modifier.size(260.dp).testTag("qr-magnet").semantics { contentDescription = "Code QR du lien magnet" })
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Tous les trackers", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    Switch(full, { full = it })
                }
                Text("Le lien court tient mieux dans un code lisible ; le complet porte chaque tracker.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(close) { Text("Fermer") } },
    )
}

/** LB-8: every value of the torrent that one may want to paste elsewhere. */
@Composable
internal fun CopyMenuItems(vm: MainViewModel, t: BtTorrent?, d: BtDetail?, close: () -> Unit) {
    val ctx = LocalContext.current
    fun item(label: String, value: String?) = @Composable {
        if (!value.isNullOrBlank()) DropdownMenuItem({ Text("Copier : $label") }, { copyText(ctx, vm, label, value); close() })
    }
    item("nom", t?.name)()
    item("empreinte v1", d?.v1Hash)()
    item("empreinte v2", d?.v2Hash)()
    item("dossier", t?.savePath)()
}

/** LB-11, LB-22, LB-29, LB-27, LB-10, LB-4, LB-24: the Infos tab's new section. */
@Composable
internal fun InfoExtras(vm: MainViewModel, t: BtTorrent, d: BtDetail, adv: TorrentAdvanced?) {
    val ctx = LocalContext.current
    HorizontalDivider(Modifier.padding(vertical = 8.dp))
    if (adv != null) {
        if (adv.comment.isNotBlank()) {
            CopyLine(vm, "Commentaire", adv.comment)
            // LB-11: the links of the comment open in the browser
            Regex("""https?://[^\s<>"]+""").findAll(adv.comment).map { it.value }.distinct().take(3).forEach { url ->
                TextButton({ runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }) {
                    Text("Ouvrir $url", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (adv.creator.isNotBlank()) CopyLine(vm, "Créé avec", adv.creator)
        if (adv.createdAt > 0) CopyLine(vm, "Créé le", DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(adv.createdAt * 1000)))
        if (adv.source.isNotBlank()) CopyLine(vm, "Source", adv.source)
    }
    // LB-22: when the sharing goal will be reached at the present average
    val target = remember(t.id) { vm.bt.ratioTarget(t.id) }
    if (target > 0 && t.progress >= 1f) {
        val eta = secondsToRatio(t.uploadedTotal, t.downloadedTotal, t.totalWanted, target, t.upRate)
        CopyLine(
            vm, "Ratio visé",
            "%.2f · ".format(target) + when (eta) {
                null -> "envoi trop lent pour l'estimer"
                0L -> "atteint"
                else -> "atteint dans " + Format.eta(eta)
            },
        )
    }
    // LB-29: where the peers come from, and which sources this torrent may use
    val s = remember(d.peers) { PeerSources.of(d.peers) }
    CopyLine(vm, "Pairs trouvés par", "tracker ${s.tracker} · DHT ${s.dht} · PEX ${s.pex} · LSD ${s.lsd} · entrants ${s.incoming}")
    if (adv != null) {
        val src = adv.sources
        Text(
            if (src.canChange) "Sources de ce torrent" else "Torrent privé : seulement ses trackers (DHT, PEX et LSD interdits)",
            Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall,
        )
        SwitchLine("DHT", src.dht, src.canChange) { on -> vm.background { vm.bt.setSources(t.id, on, src.pex, src.lsd) } }
        SwitchLine("Échange de pairs (PEX)", src.pex, src.canChange) { on -> vm.background { vm.bt.setSources(t.id, src.dht, on, src.lsd) } }
        SwitchLine("Découverte locale (LSD)", src.lsd, src.canChange) { on -> vm.background { vm.bt.setSources(t.id, src.dht, src.pex, on) } }
        // LB-27: only offered when I2P is on
        if (btBadgeShown(vm.settings.value) && src.canChange) {
            SwitchLine("I2P seulement (anonyme, plus lent)", src.i2pOnly, true) { on -> vm.background { vm.bt.setI2pOnly(t.id, on) } }
        }
        SwitchLine("Premiers et derniers morceaux d'abord", adv.firstLast, true) { on -> vm.background { vm.bt.setFirstLast(t.id, on) } }
        // LB-10: only a complete torrent can super-seed
        SwitchLine("Super-seeding", adv.superSeeding, t.progress >= 1f) { on ->
            vm.background { if (!vm.bt.setSuperSeedingChecked(t.id, on)) vm.copyMessage("Le super-seeding demande un torrent complet") }
        }
    }
    // LB-24: a text report of the torrent, addresses masked unless asked
    Row(Modifier.padding(top = 8.dp)) {
        TextButton({ copyText(ctx, vm, "Rapport", TorrentReport.text(t, d, adv, size = Format::size)) }) { Text("Copier le rapport") }
        TextButton({ shareText(ctx, "Rapport du torrent", TorrentReport.text(t, d, adv, size = Format::size)) }) { Text("Partager le rapport") }
    }
}

@Composable
private fun CopyLine(vm: MainViewModel, label: String, value: String) {
    val ctx = LocalContext.current
    Row(Modifier.fillMaxWidth().clickable { copyText(ctx, vm, label, value) }.padding(vertical = 3.dp)) {
        Text(label, Modifier.width(150.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun SwitchLine(label: String, value: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    var shown by remember(value) { mutableStateOf(value) }
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(shown, { shown = it; onChange(it) }, enabled = enabled)
    }
}

/** LB-12: speed of this torrent, two minutes second by second, then an hour minute by minute. */
@Composable
internal fun GraphTab(vm: MainViewModel, id: String) {
    var seconds by remember { mutableStateOf(emptyList<TorrentRates.Point>()) }
    var minutes by remember { mutableStateOf(emptyList<TorrentRates.Point>()) }
    WhileVisible(id) {
        while (true) {
            seconds = vm.bt.torrentRates.seconds(id)
            minutes = vm.bt.torrentRates.minutes(id)
            delay(1000)
        }
    }
    LazyColumn(Modifier.fillMaxSize().padding(16.dp)) {
        item {
            Text("Deux dernières minutes", style = MaterialTheme.typography.titleSmall)
            RateChart(seconds, TorrentRates.SECONDS, "Débits de ce torrent sur deux minutes")
            Text("Dernière heure (moyenne par minute)", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleSmall)
            RateChart(minutes, TorrentRates.MINUTES, "Débits de ce torrent sur une heure")
            val last = seconds.lastOrNull()
            Text(
                "Réception en bleu, envoi en vert" + (last?.let { " · maintenant ↓ ${Format.rate(it.down)} ↑ ${Format.rate(it.up)}" } ?: ""),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun RateChart(points: List<TorrentRates.Point>, slots: Int, description: String) {
    val down = MaterialTheme.colorScheme.primary
    val up = MaterialTheme.colorScheme.tertiary
    val grid = MaterialTheme.colorScheme.outlineVariant
    val max = (points.maxOfOrNull { maxOf(it.down, it.up) } ?: 0L).coerceAtLeast(1L)
    Text("max. ${Format.rate(max)}", style = MaterialTheme.typography.labelSmall)
    Canvas(Modifier.fillMaxWidth().height(120.dp).padding(vertical = 4.dp).semantics { contentDescription = description }) {
        drawLine(grid, Offset(0f, size.height), Offset(size.width, size.height))
        drawLine(grid, Offset(0f, size.height / 2), Offset(size.width, size.height / 2))
        if (points.size < 2) return@Canvas
        val step = size.width / (slots - 1).coerceAtLeast(1)
        val start = (slots - points.size).coerceAtLeast(0)
        fun line(v: (TorrentRates.Point) -> Long) = Path().apply {
            points.forEachIndexed { i, p ->
                val x = (start + i) * step
                val y = size.height - size.height * v(p) / max
                if (i == 0) moveTo(x, y) else lineTo(x, y)
            }
        }
        drawPath(line { it.down }, down, style = Stroke(3f))
        drawPath(line { it.up }, up, style = Stroke(3f))
    }
}

/** LB-13: what happened to this torrent, newest first. */
@Composable
internal fun JournalTab(vm: MainViewModel, id: String) {
    var errorsOnly by remember { mutableStateOf(false) }
    var lines by remember { mutableStateOf(vm.bt.torrentLog.of(id)) }
    WhileVisible(id, errorsOnly) {
        while (true) { lines = vm.bt.torrentLog.of(id, errorsOnly); delay(1000) }
    }
    val ctx = LocalContext.current
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterChip(errorsOnly, { errorsOnly = !errorsOnly }, label = { Text("Erreurs seulement") })
                TextButton({
                    val fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM)
                    copyText(ctx, vm, "Journal", lines.joinToString("\n") { fmt.format(Date(it.time)) + " " + it.text })
                }) { Text("Copier") }
            }
        }
        if (lines.isEmpty()) item { Text("Rien encore pour ce torrent depuis le démarrage de l'appli.", Modifier.padding(16.dp)) }
        items(lines, key = { "${it.time}:${it.text.hashCode()}:${it.error}" }) { l ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                Text(DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(l.time)), style = MaterialTheme.typography.labelSmall)
                Text(l.text, style = MaterialTheme.typography.bodySmall, color = if (l.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

/** LB-25: counters qBittorrent and Deluge show in their « Avancé » panels. */
@Composable
internal fun AdvancedTab(adv: TorrentAdvanced?) {
    LazyColumn(Modifier.fillMaxSize().padding(16.dp)) {
        item {
            if (adv == null) { Text("Torrent introuvable dans le moteur."); return@item }
            @Composable fun line(k: String, v: String) = Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                Text(k, Modifier.width(190.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(v, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            }
            fun ago(s: Long) = if (s < 0) "jamais" else "il y a " + Format.eta(s)
            fun limit(v: Int) = if (v <= 0) "illimité" else Format.rate(v.toLong())
            line("Données rejetées (pièces fausses)", Format.size(adv.failedBytes))
            line("Données reçues en double", Format.size(adv.redundantBytes))
            line("Total gaspillé", Format.size(adv.wastedBytes))
            line("Dernier envoi", ago(adv.secondsSinceUpload))
            line("Dernière réception", ago(adv.secondsSinceDownload))
            line("Pairs à contacter", adv.connectCandidates.toString())
            line("Connexions", "${adv.connections} / " + if (adv.connectionsLimit <= 0) "illimité" else adv.connectionsLimit.toString())
            line("Envois simultanés max.", if (adv.uploadsLimit <= 0) "illimité" else adv.uploadsLimit.toString())
            line("Réception max.", limit(adv.downloadLimit))
            line("Envoi max.", limit(adv.uploadLimit))
            line("Super-seeding", if (adv.superSeeding) "oui" else "non")
            line("Premiers et derniers morceaux", if (adv.firstLast) "d'abord" else "ordre normal")
            line("DHT / PEX / LSD", listOf(adv.sources.dht, adv.sources.pex, adv.sources.lsd).joinToString(" / ") { if (it) "oui" else "non" })
        }
    }
}

/** LB-18, LB-19: sort and filter of the peers, and a card per peer with its host name on demand. */
class PeerViewState {
    var by by mutableStateOf(PeerSort.By.RATE)
    var query by mutableStateOf("")
    var card by mutableStateOf<String?>(null)
}

@Composable
internal fun PeerTools(state: PeerViewState) {
    Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(state.query, { state.query = it }, Modifier.weight(1f), singleLine = true, label = { Text("Filtrer (client, adresse, pays)") })
        var open by remember { mutableStateOf(false) }
        Box {
            TextButton({ open = true }) { Text("Tri : ${state.by.label}") }
            DropdownMenu(open, { open = false }) {
                PeerSort.By.entries.forEach { b -> DropdownMenuItem({ Text(b.label) }, { state.by = b; open = false }) }
            }
        }
    }
}

/** Host names already looked up, kept while the app runs (LB-19). */
private val hostNames = java.util.concurrent.ConcurrentHashMap<String, String>()

/** I2P peers have no IP address to look up. */
internal fun canLookUpHost(p: PeerRow): Boolean = !p.connection.startsWith("I2P") && !p.address.contains(".i2p") && p.flags.split(' ').none { it == "2" }

@Composable
internal fun PeerCard(vm: MainViewModel, p: PeerRow, close: () -> Unit) {
    var host by remember(p.address) { mutableStateOf(hostNames[peerHost(p.address)]) }
    var looking by remember { mutableStateOf(false) }
    if (looking) {
        androidx.compose.runtime.LaunchedEffect(p.address) {
            host = withContext(Dispatchers.IO) {
                runCatching { java.net.InetAddress.getByName(peerHost(p.address)).canonicalHostName }.getOrNull()
                    ?.takeIf { it != peerHost(p.address) } ?: "aucun nom"
            }.also { hostNames[peerHost(p.address)] = it }
            looking = false
        }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(vm.flag(peerHost(p.address)) + p.address, fontFamily = FontFamily.Monospace) },
        text = {
            Column {
                @Composable fun l(k: String, v: String) {
                    if (v.isNotBlank()) Text("$k : $v", style = MaterialTheme.typography.bodySmall)
                }
                l("Client", p.client)
                l("Connexion", p.connection)
                l("Chiffrement", p.encryption)
                l("Trouvé par", p.source)
                l("Progression", "${(p.progress * 100).toInt()} %")
                l("Débits", "↓ ${Format.rate(p.downRate.toLong())} · ↑ ${Format.rate(p.upRate.toLong())}")
                l("Échangé", "reçu ${Format.size(p.downloaded)} · envoyé ${Format.size(p.uploaded)}")
                PeerSort.explain(p.flags).forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                // LB-19: the lookup is only made on request (it tells the peer's DNS that we look)
                when {
                    host != null -> l("Nom d'hôte", host!!)
                    looking -> Text("Recherche du nom…", style = MaterialTheme.typography.bodySmall)
                    !canLookUpHost(p) -> Unit
                    else -> TextButton({ looking = true }) { Text("Chercher le nom d'hôte") }
                }
            }
        },
        confirmButton = { TextButton(close) { Text("Fermer") } },
        dismissButton = { TextButton({ vm.ban(p.address); close() }) { Text("Bannir", color = MaterialTheme.colorScheme.error) } },
    )
}

/** Peers sorted and filtered for the list (LB-18). */
internal fun sortedPeers(vm: MainViewModel, peers: List<PeerRow>, state: PeerViewState): List<PeerRow> =
    PeerSort.apply(peers.distinctBy { it.address }, state.by, state.query) { vm.flag(peerHost(it.address)) }

/** LB-21, LB-26: piece range priority and the swarm view, under the existing maps. */
@Composable
internal fun PiecesExtras(vm: MainViewModel, id: String, d: BtDetail) {
    var first by remember { mutableStateOf("") }
    var last by remember { mutableStateOf("") }
    Text("Priorité d'une plage de pièces", Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleSmall)
    Text("Pièces 0 à ${d.pieces - 1}. Utile pour avoir tôt un passage précis d'une vidéo.", style = MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val digits = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number)
        OutlinedTextField(first, { first = it.filter(Char::isDigit) }, Modifier.weight(1f), label = { Text("De") }, singleLine = true, keyboardOptions = digits)
        OutlinedTextField(last, { last = it.filter(Char::isDigit) }, Modifier.weight(1f), label = { Text("À") }, singleLine = true, keyboardOptions = digits)
    }
    val a = first.toIntOrNull()
    val b = last.toIntOrNull()
    val ok = a != null && b != null && a <= b && b < d.pieces
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        listOf(FilePriority.MAX, FilePriority.HIGH, FilePriority.NORMAL, FilePriority.SKIP).forEach { p ->
            TextButton({ vm.background { vm.bt.setPieceRange(id, a!!, b!!, p) }; vm.copyMessage("Pièces $a à $b : ${p.label.lowercase()}") }, enabled = ok) { Text(p.label) }
        }
    }
    // LB-21: pieces with a priority of their own, marked over the torrent
    var prios by remember { mutableStateOf(IntArray(0)) }
    WhileVisible(id, "prios") { while (true) { prios = withContext(Dispatchers.Default) { vm.bt.piecePriorities(id) }; delay(3000) } }
    if (prios.isNotEmpty()) {
        val high = MaterialTheme.colorScheme.tertiary
        val skip = MaterialTheme.colorScheme.outlineVariant
        val normal = MaterialTheme.colorScheme.surfaceVariant
        Text("Priorités des pièces (haut : plus foncé, ignorées : gris)", style = MaterialTheme.typography.bodySmall)
        Canvas(Modifier.fillMaxWidth().height(16.dp).padding(vertical = 2.dp).semantics { contentDescription = "Carte des priorités des pièces" }) {
            val n = prios.size
            val cells = minOf(n, 600).coerceAtLeast(1)
            val w = size.width / cells
            for (c in 0 until cells) {
                val from = (c.toLong() * n / cells).toInt()
                val to = (((c + 1).toLong() * n / cells).toInt()).coerceAtLeast(from + 1)
                val maxP = (from until to).maxOf { prios[it] }
                val color = when {
                    maxP == 0 -> skip
                    maxP > FilePriority.NORMAL.value -> high
                    else -> normal
                }
                drawRect(color, Offset(c * w, 0f), Size(w + 0.5f, size.height))
            }
        }
    }
    // LB-26: which pieces each connected peer has, sorted by progress
    var swarm by remember { mutableStateOf(emptyList<fr.lillite.partage.bittorrent.SwarmView.Line>()) }
    WhileVisible(id) {
        while (true) { swarm = withContext(Dispatchers.Default) { vm.bt.swarm(id) }; delay(3000) }
    }
    Text("Essaim : pièces de chaque pair", Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleSmall)
    if (swarm.isEmpty()) Text("Aucun pair connecté.", style = MaterialTheme.typography.bodySmall)
    val done = MaterialTheme.colorScheme.primary
    val empty = MaterialTheme.colorScheme.surfaceVariant
    swarm.forEach { line ->
        Text("${fr.lillite.partage.bittorrent.TorrentReport.maskAddress(line.address)} · ${line.client}", style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Canvas(Modifier.fillMaxWidth().height(10.dp).padding(bottom = 2.dp).semantics { contentDescription = "Pièces du pair, ${(line.cells.average() * 100).toInt()} %" }) {
            val w = size.width / line.cells.size.coerceAtLeast(1)
            line.cells.forEachIndexed { i, v -> drawRect(lerp(empty, done, v), Offset(i * w, 0f), Size(w + 0.5f, size.height)) }
        }
    }
}

/**
 * LB-15, LB-16, LB-23, LB-17, LB-28: the Files tab as a tree, with folder priority, folder rename,
 * batch rename and open/share of a finished file. The flat list of before stays one tap away.
 */
@Composable
internal fun FilesTreeTab(vm: MainViewModel, id: String, t: BtTorrent, d: BtDetail, tree: FileTreeState, flat: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val root = remember(d.files) {
        BtFileTree.build(d.files.map { BtFileTree.Leaf(it.index, it.path, it.size, it.done, it.priority, it.availability) })
    }
    var renamingFolder by remember { mutableStateOf<String?>(null) }
    var batch by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        FileTreeTools(tree, root, Modifier.padding(horizontal = 16.dp))
        TextButton({ batch = true }, Modifier.padding(horizontal = 8.dp)) { Text("Renommer en lot…") }
        if (!tree.asTree) { flat(); return@Column }
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 8.dp)) {
            fileTreeRows(
                BtFileTree.rows(root, tree.expanded, tree.sort, tree.query, tree.kinds), tree,
                FileTreeActions(
                    check = { folder, file, wanted ->
                        vm.background {
                            val all = vm.bt.filePriorities(id)
                            val next = when {
                                folder != null -> BtFileTree.withFolderChecked(all, folder, wanted)
                                file != null -> all.toMutableList().also { if (file.index < it.size) it[file.index] = if (wanted) FilePriority.NORMAL else FilePriority.SKIP }
                                else -> all
                            }
                            vm.bt.setFilePriorities(id, next)
                        }
                    },
                    priority = { folder, file, p ->
                        vm.background {
                            val all = vm.bt.filePriorities(id)
                            val next = when {
                                folder != null -> BtFileTree.withFolderPriority(all, folder, p)
                                file != null -> all.toMutableList().also { if (file.index < it.size) it[file.index] = p }
                                else -> all
                            }
                            vm.bt.setFilePriorities(id, next)
                        }
                    },
                    folderMenu = { folder, close -> DropdownMenuItem({ Text("Renommer le dossier…") }, { renamingFolder = folder.path; close() }) },
                    fileMenu = { file, close ->
                        val path = File(t.savePath, file.path)
                        if (file.progress >= 1f) {
                            DropdownMenuItem({ Text("Ouvrir") }, { fr.lillite.partage.FinishedFiles.open(ctx, path); close() })
                            DropdownMenuItem({ Text("Partager") }, { shareFile(ctx, path); close() })
                        }
                        if (file.path.substringAfterLast('.', "").lowercase() in StreamServer.playable) {
                            DropdownMenuItem({ Text("Lire pendant le téléchargement") }, { vm.play(id, file.index, file.path); close() })
                        }
                    },
                    showProgress = true,
                ),
            )
        }
    }
    renamingFolder?.let { folder ->
        var name by remember(folder) { mutableStateOf(folder.substringAfterLast('/')) }
        AlertDialog(
            onDismissRequest = { renamingFolder = null },
            title = { Text("Renommer le dossier") },
            text = { OutlinedTextField(name, { name = it }, label = { Text("Nouveau nom") }, singleLine = true) },
            confirmButton = {
                TextButton({
                    val n = name
                    vm.background { vm.copyMessage("${vm.bt.renameFolder(id, folder, n)} fichier(s) renommé(s)") }
                    renamingFolder = null
                }, enabled = BtRename.clean(name).isNotEmpty()) { Text("Renommer") }
            },
            dismissButton = { TextButton({ renamingFolder = null }) { Text("Annuler") } },
        )
    }
    if (batch) BatchRenameDialog(vm, id, d) { batch = false }
}

private fun shareFile(ctx: Context, file: File) = runCatching {
    val uri = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".fichiers", file)
    val i = Intent(Intent.ACTION_SEND).setType(fr.lillite.partage.FinishedFiles.mime(file.name)).putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(i, "Partager").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** LB-23: find and replace in the paths (text or regular expression), with numbering and a preview. */
@Composable
private fun BatchRenameDialog(vm: MainViewModel, id: String, d: BtDetail, close: () -> Unit) {
    var find by remember { mutableStateOf("") }
    var replace by remember { mutableStateOf("") }
    var regex by remember { mutableStateOf(false) }
    var numbering by remember { mutableStateOf("") }
    val paths = remember(d.files) { d.files.associate { it.index to it.path } }
    val plan = remember(find, replace, regex, numbering, paths) {
        if (find.isEmpty()) BtRename.Plan(emptyList(), null) else BtRename.batch(paths, find, replace, regex, numbering)
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Renommer en lot") },
        text = {
            Column {
                OutlinedTextField(find, { find = it }, label = { Text("Chercher") }, singleLine = true)
                OutlinedTextField(replace, { replace = it }, label = { Text("Remplacer par") }, singleLine = true)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Expression régulière", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    Switch(regex, { regex = it })
                }
                OutlinedTextField(numbering, { numbering = it }, label = { Text("Numéroter (ex. « Épisode ## »), vide = non") }, singleLine = true)
                plan.problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                Text("${plan.changes.size} fichier(s) changeront", style = MaterialTheme.typography.labelMedium)
                plan.changes.take(8).forEach { c ->
                    Text("${c.before.substringAfterLast('/')} → ${c.after.substringAfterLast('/')}", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        },
        confirmButton = {
            TextButton({ vm.background { vm.copyMessage("${vm.bt.renameMany(id, plan)} fichier(s) renommé(s)") }; close() }, enabled = plan.problem == null && plan.changes.isNotEmpty()) {
                Text("Renommer")
            }
        },
        dismissButton = { TextButton(close) { Text("Annuler") } },
    )
}

/** Remembers the advanced values of a torrent, read every 2 s off the main thread. */
@Composable
internal fun rememberAdvanced(vm: MainViewModel, id: String): TorrentAdvanced? {
    var adv by remember { mutableStateOf<TorrentAdvanced?>(null) }
    WhileVisible(id) {
        while (true) { adv = withContext(Dispatchers.Default) { runCatching { vm.bt.advanced(id) }.getOrNull() }; delay(2000) }
    }
    return adv
}
