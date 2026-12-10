package fr.lillite.partage.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.lillite.partage.BtTabSettings
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.bittorrent.BtTorrent
import fr.lillite.partage.bittorrent.NetBadge
import fr.lillite.partage.bittorrent.ProxyType
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.TransferState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Colour family of a torrent's state (LA-16); the colours themselves come from the theme. */
enum class BtTone { ACTIVE, SEEDING, PAUSED, WAITING, CHECKING, ERROR, DONE }

fun btTone(t: BtTorrent): BtTone = when {
    t.error != null || t.state == TransferState.ERROR -> BtTone.ERROR
    t.state == TransferState.DOWNLOADING -> BtTone.ACTIVE
    t.state == TransferState.SEEDING -> BtTone.SEEDING
    t.state == TransferState.PAUSED -> BtTone.PAUSED
    t.state == TransferState.FINISHED -> BtTone.DONE
    t.state == TransferState.CHECKING || t.state == TransferState.METADATA -> BtTone.CHECKING
    else -> BtTone.WAITING
}

@Composable
fun btToneColor(tone: BtTone): Color = when (tone) {
    BtTone.ACTIVE -> MaterialTheme.colorScheme.primary
    BtTone.SEEDING -> Color(0xFF2E7D32)
    BtTone.PAUSED -> MaterialTheme.colorScheme.outline
    BtTone.WAITING -> Color(0xFFB26A00)
    BtTone.CHECKING -> MaterialTheme.colorScheme.tertiary
    BtTone.ERROR -> MaterialTheme.colorScheme.error
    BtTone.DONE -> Color(0xFF2E7D32)
}

/** Whether I2P can be used by the engine (built-in router or an external SAM bridge). */
fun MainViewModel.i2pOn(): Boolean = (settings.value.bt ?: btSettings()).let { it.i2pBuiltIn || it.proxyType == ProxyType.I2P }

/** The badge is shown when the user keeps it and I2P can be used (LA-17); [s.bt] null means the defaults, I2P off. */
fun btBadgeShown(s: fr.lillite.partage.UserSettings): Boolean =
    s.btTab.networkBadge && (s.bt?.let { it.i2pBuiltIn || it.proxyType == ProxyType.I2P } ?: false)

/** Network badge of a torrent in the list (LA-17). A private torrent only uses its trackers. */
fun btBadge(t: BtTorrent, i2pOn: Boolean): NetBadge {
    val i2pOnly = t.trackerHosts.isNotEmpty() && t.trackerHosts.all { NetBadge.host(it).endsWith(".i2p") }
    return NetBadge.of(t.trackerHosts, emptyList(), i2pOn, dhtOrPublicSources = !t.isPrivate && !i2pOnly)
}

/** The first line under the name, with only the pieces of information the user asked for (LA-14). */
fun btStatusLine(t: BtTorrent, s: BtTabSettings): String = buildList {
    add(torrentStateLabel(t.state))
    add("${(t.progress * 100).toInt()} %")
    if (s.showSize) add("${Format.size(t.wantedDone)} / ${Format.size(t.totalWanted)}")
    if (s.showQueue && t.queuePosition >= 0 && t.progress < 1f) add("file n° ${t.queuePosition + 1}")
}.joinToString(" · ")

/** The second line: rates, peers, ratio, time left, as chosen (LA-14). Empty when nothing is shown. */
fun btActivityLine(t: BtTorrent, s: BtTabSettings): String = buildList {
    if (s.showRates) add("↓ ${Format.rate(t.downRate)} · ↑ ${Format.rate(t.upRate)}")
    if (s.showPeers) add("${t.peers} pairs (${t.seeds} complets)")
    if (s.showRatio) add("ratio ${"%.2f".format(t.ratio)}")
    if (s.showEta && t.progress < 1f) add("reste ${Format.eta(t.etaSeconds)}")
}.joinToString(" · ")

/** Labels under a torrent (category, tags, private, sequential). */
fun btLabels(t: BtTorrent): List<String> =
    listOfNotNull(t.category.ifBlank { null }) + t.tags + listOfNotNull(if (t.isPrivate) "privé" else null, if (t.sequential) "séquentiel" else null)

/** True when the classic row shows exactly what the user chose: then it is kept as it is. */
fun btUsesClassicRow(s: BtTabSettings): Boolean =
    BtDensity.of(s.density) == BtDensity.COMFORTABLE &&
        s.showRates && s.showPeers && s.showRatio && s.showEta && s.showLabels && s.showQueue && s.showSize

/**
 * A torrent of the list, drawn with the chosen density, state colour, network badge and swipe
 * gesture. [classic] is the historical row, kept for the default « Confortable » display.
 */
@Composable
fun BtListRow(t: BtTorrent, vm: MainViewModel, s: BtTabSettings, i2pOn: Boolean, classic: @Composable () -> Unit) {
    val paused = t.state == TransferState.PAUSED || t.state == TransferState.FINISHED
    BtListRow(t, s, i2pOn, onToggle = { vm.background { if (paused) vm.bt.resume(t.id) else vm.bt.pause(t.id) } }, pieces = { vm.bt.pieceStrip(it, 64) }, classic = classic)
}

/** The same row without the view model: [onToggle] pauses or resumes, [pieces] reads the piece bar (blocking, run off the main thread). */
@Composable
fun BtListRow(t: BtTorrent, s: BtTabSettings, i2pOn: Boolean, onToggle: () -> Unit, pieces: (String) -> FloatArray?, classic: @Composable () -> Unit) {
    val paused = t.state == TransferState.PAUSED || t.state == TransferState.FINISHED
    val toggle = onToggle
    val body: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
            if (s.stateColors) Box(Modifier.width(4.dp).fillMaxHeight().background(btToneColor(btTone(t))))
            Column(Modifier.weight(1f)) {
                when {
                    btUsesClassicRow(s) -> classic()
                    BtDensity.of(s.density) == BtDensity.COMPACT -> CompactRow(t, s, paused) { toggle() }
                    else -> FullRow(t, pieces, s, paused, detailed = BtDensity.of(s.density) == BtDensity.DETAILED) { toggle() }
                }
                if (s.networkBadge && i2pOn) BadgeLine(btBadge(t, i2pOn))
            }
        }
    }
    if (s.swipeToPause) SwipeToToggle(paused, onSwipe = { toggle() }) { body() } else body()
}

@Composable
private fun BadgeLine(b: NetBadge) {
    Text(
        b.label,
        Modifier.padding(start = 16.dp, bottom = 6.dp)
            .background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 1.dp)
            .semantics { contentDescription = "Réseau : ${b.label}" },
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSecondaryContainer,
    )
}

@Composable
private fun CompactRow(t: BtTorrent, s: BtTabSettings, paused: Boolean, toggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(t.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            val extra = btActivityLine(t, s)
            Text(
                "${(t.progress * 100).toInt()} %" + if (extra.isNotEmpty()) " · $extra" else "",
                maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall,
            )
        }
        PauseButton(paused, toggle)
    }
}

@Composable
private fun FullRow(t: BtTorrent, pieces: (String) -> FloatArray?, s: BtTabSettings, paused: Boolean, detailed: Boolean, toggle: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(t.name, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
            PauseButton(paused, toggle)
        }
        Text(btStatusLine(t, s), style = MaterialTheme.typography.bodySmall)
        val tone = if (s.stateColors) btToneColor(btTone(t)) else MaterialTheme.colorScheme.primary
        if (detailed) PieceBar(pieces, t, tone) else LinearProgressIndicator(progress = { t.progress }, color = tone, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
        btActivityLine(t, s).takeIf { it.isNotEmpty() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (detailed) {
            Text(
                "Essaim : ${t.totalSeedsInSwarm} complets, ${t.totalPeersInSwarm} pairs · envoyé ${Format.size(t.uploadedTotal)} · reçu ${Format.size(t.downloadedTotal)}",
                style = MaterialTheme.typography.labelSmall,
            )
            Text("Dossier : ${t.savePath}", style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (t.trackerHosts.isNotEmpty()) Text("Trackers : " + t.trackerHosts.take(3).joinToString(", ") + if (t.trackerHosts.size > 3) " (+${t.trackerHosts.size - 3})" else "", style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (s.showLabels) btLabels(t).takeIf { it.isNotEmpty() }?.let { Text(it.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary) }
        t.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun PauseButton(paused: Boolean, toggle: () -> Unit) {
    IconButton(toggle) { Icon(if (paused) Icons.Default.PlayArrow else Icons.Default.Pause, if (paused) "Reprendre" else "Pause") }
}

/**
 * The pieces already received (LA-15), read only while the row is on screen and refreshed every
 * five seconds; before the first reading, or for a magnet without metadata, the progress bar.
 */
@Composable
private fun PieceBar(pieces: (String) -> FloatArray?, t: BtTorrent, color: Color) {
    var strip by remember(t.id) { mutableStateOf<FloatArray?>(null) }
    LaunchedEffect(t.id) {
        while (true) {
            strip = withContext(Dispatchers.IO) { runCatching { pieces(t.id) }.getOrNull() }
            delay(5_000)
        }
    }
    val cells = strip
    if (cells == null || cells.isEmpty()) {
        LinearProgressIndicator(progress = { t.progress }, color = color, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
        return
    }
    val back = MaterialTheme.colorScheme.surfaceVariant
    Canvas(
        Modifier.fillMaxWidth().padding(vertical = 4.dp).height(8.dp)
            .semantics { contentDescription = "Morceaux reçus : ${(t.progress * 100).toInt()} %" },
    ) {
        val w = size.width / cells.size
        drawRect(back)
        cells.forEachIndexed { i, f ->
            if (f > 0f) drawRect(color.copy(alpha = 0.25f + 0.75f * f), Offset(i * w, 0f), Size(w + 0.5f, size.height))
        }
    }
}

/** Torrents « Retirer les terminés » takes off the list (LA-19): finished or seeding, never with their files. */
fun btFinished(list: List<BtTorrent>): List<String> =
    list.filter { it.progress >= 1f && (it.state == TransferState.FINISHED || it.state == TransferState.SEEDING || it.state == TransferState.PAUSED) && it.error == null }.map { it.id }

/** Confirms « Retirer les terminés de la liste » (LA-19); the files always stay on the phone. */
@Composable
fun RemoveFinishedDialog(vm: MainViewModel, ids: List<String>, onClose: () -> Unit) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Retirer les terminés de la liste") },
        text = {
            Text(
                if (ids.isEmpty()) "Aucun torrent terminé à retirer."
                else "${ids.size} torrent(s) terminé(s) quittent la liste et ne sont plus partagés. Les fichiers restent sur le téléphone et chaque torrent reste dans l'historique.",
            )
        },
        confirmButton = {
            if (ids.isNotEmpty()) androidx.compose.material3.TextButton({ vm.background { ids.forEach { vm.bt.remove(it, false) } }; onClose() }) { Text("Retirer") }
            else androidx.compose.material3.TextButton(onClose) { Text("Fermer") }
        },
        dismissButton = { if (ids.isNotEmpty()) androidx.compose.material3.TextButton(onClose) { Text("Annuler") } },
    )
}

/**
 * The value of [flow], published at most once every [seconds] (LA-21) so that a long list is not
 * redrawn every second; a torrent added or removed shows at once.
 */
@Composable
fun <T> collectSampled(flow: kotlinx.coroutines.flow.StateFlow<List<T>>, seconds: Int): androidx.compose.runtime.State<List<T>> =
    androidx.compose.runtime.produceState(flow.value, flow, seconds) {
        var last = 0L
        flow.collect { v ->
            val now = System.currentTimeMillis()
            if (seconds <= 1 || v.size != value.size || now - last >= seconds * 1000L) { value = v; last = now }
        }
    }

/** I2P badge of a search result (LA-17): from the trackers of its magnet links; null when public only. */
fun btResultBadge(hit: fr.lillite.partage.core.MergedHit): NetBadge? = hit.links
    .filter { it.network == fr.lillite.partage.core.NetworkId.BITTORRENT && it.link.startsWith("magnet:", ignoreCase = true) }
    .map { NetBadge.ofMagnet(it.link, i2pOn = true) }
    .let { b -> when { b.isEmpty() -> null; NetBadge.MIXED in b || (NetBadge.I2P in b && NetBadge.PUBLIC in b) -> NetBadge.MIXED; NetBadge.I2P in b -> NetBadge.I2P; else -> null } }
