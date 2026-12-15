package fr.lillite.partage.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.bittorrent.BtDetail
import fr.lillite.partage.bittorrent.BtTorrent
import fr.lillite.partage.bittorrent.PeerSources
import fr.lillite.partage.bittorrent.TorrentAdvanced
import fr.lillite.partage.bittorrent.TorrentReport
import fr.lillite.partage.bittorrent.secondsToRatio
import fr.lillite.partage.core.Format
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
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
                TextButton({ runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }) {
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
        val eta = secondsToRatio(t.uploadedTotal, t.downloadedTotal, t.totalWanted, target, vm.bt.torrentRates.averageUp(t.id))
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
        // each switch changes its own source only (LB-29)
        SwitchLine("DHT", src.dht && src.isPrivate.not(), src.canChange) { on -> vm.background { vm.bt.setSource(t.id, fr.lillite.partage.bittorrent.TorrentEngine.Source.DHT, on) } }
        if (src.canChange && !src.dhtGeneral) {
            Text("La DHT est coupée dans les réglages : ce choix vaudra quand elle sera rallumée.", style = MaterialTheme.typography.bodySmall)
        }
        SwitchLine("Échange de pairs (PEX)", src.pex && src.isPrivate.not(), src.canChange) { on -> vm.background { vm.bt.setSource(t.id, fr.lillite.partage.bittorrent.TorrentEngine.Source.PEX, on) } }
        SwitchLine("Découverte locale (LSD)", src.lsd && src.isPrivate.not(), src.canChange) { on -> vm.background { vm.bt.setSource(t.id, fr.lillite.partage.bittorrent.TorrentEngine.Source.LSD, on) } }
        // LB-27: only offered when I2P is on
        val bt = vm.settings.value.bt ?: vm.btSettings()
        if (vm.i2pOn() && src.canChange) {
            SwitchLine("Torrent I2P", src.i2pOnly, !(src.i2pOnly && src.i2pTrackersOnly)) { on ->
                vm.background { if (!vm.bt.setI2pOnly(t.id, on)) vm.copyMessage("Tous ses trackers sont sur I2P : il reste un torrent I2P") }
            }
            Text(
                if (bt.i2pMixed) "Pairs I2P et du réseau public (réglage « mixte » allumé), les pairs déjà connectés restent."
                else "Pairs I2P seulement (anonyme, plus lent) ; les pairs déjà connectés restent jusqu'à leur départ.",
                style = MaterialTheme.typography.bodySmall,
            )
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

/** Remembers the advanced values of a torrent, read every 2 s off the main thread. */
@Composable
internal fun rememberAdvanced(vm: MainViewModel, id: String): TorrentAdvanced? {
    var adv by remember { mutableStateOf<TorrentAdvanced?>(null) }
    WhileVisible(id) {
        while (true) { adv = withContext(Dispatchers.Default) { runCatching { vm.bt.advanced(id) }.getOrNull() }; delay(2000) }
    }
    return adv
}
