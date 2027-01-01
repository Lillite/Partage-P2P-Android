package fr.lillite.partage.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.TextOut
import fr.lillite.partage.bittorrent.BtDetail
import fr.lillite.partage.bittorrent.BtTorrent
import fr.lillite.partage.bittorrent.PeerSources
import fr.lillite.partage.bittorrent.TorrentAdvanced
import fr.lillite.partage.bittorrent.TorrentReport
import fr.lillite.partage.bittorrent.secondsToRatio
import fr.lillite.partage.core.Format
import fr.lillite.partage.i18n.appText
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
    if (TextOut.copy(ctx, label, text)) vm.copyMessage(appText(R.string.bt_torrentdetailextras_copie, label))
}

internal fun shareText(ctx: Context, title: String, text: String) {
    TextOut.share(ctx, title, text, subject = title)
}

/** LB-7: the magnet link as a QR code, to add the torrent on another device. */
@Composable
internal fun MagnetQrDialog(d: BtDetail, close: () -> Unit) {
    var full by remember { mutableStateOf(false) }
    val link = if (full) d.magnet else d.magnetShort ?: d.magnet
    AlertDialog(
        onDismissRequest = close,
        title = { Text(appText(R.string.bt_torrentdetailextras_code_lien_magnet)) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (link != null) QrCode(link, Modifier.size(260.dp).testTag("qr-magnet").semantics { contentDescription = appText(R.string.bt_torrentdetailextras_code_lien_magnet) })
                Row(Modifier.switchRow(full) { full = it }, verticalAlignment = Alignment.CenterVertically) {
                    Text(appText(R.string.bt_torrentdetailextras_tous_trackers), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    Switch(full, null, RowControl)
                }
                Text(appText(R.string.bt_torrentdetailextras_lien_court_tient), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(close) { Text(appText(R.string.bt_bittorrentscreen_fermer)) } },
    )
}

/** LB-8: every value of the torrent that one may want to paste elsewhere. */
@Composable
internal fun CopyMenuItems(vm: MainViewModel, t: BtTorrent?, d: BtDetail?, close: () -> Unit) {
    val ctx = LocalContext.current
    fun item(label: String, value: String?) = @Composable {
        if (!value.isNullOrBlank()) DropdownMenuItem({ Text(appText(R.string.bt_torrentdetailextras_copier, label)) }, { copyText(ctx, vm, label, value); close() })
    }
    item(appText(R.string.bt_torrentdetailextras_nom), t?.name)()
    item(appText(R.string.bt_torrentdetailextras_empreinte), d?.v1Hash)()
    item(appText(R.string.bt_torrentdetailextras_empreinte2), d?.v2Hash)()
    item(appText(R.string.bt_torrentdetailextras_dossier), t?.savePath)()
}

/** LB-11, LB-22, LB-29, LB-27, LB-10, LB-4, LB-24: the Infos tab's new section. */
@Composable
internal fun InfoExtras(vm: MainViewModel, t: BtTorrent, d: BtDetail, adv: TorrentAdvanced?) {
    val ctx = LocalContext.current
    HorizontalDivider(Modifier.padding(vertical = 8.dp))
    if (adv != null) {
        if (adv.comment.isNotBlank()) {
            CopyLine(vm, appText(R.string.bt_torrentdetailextras_commentaire), adv.comment)
            // LB-11: the links of the comment open in the browser
            Regex("""https?://[^\s<>"]+""").findAll(adv.comment).map { it.value }.distinct().take(3).forEach { url ->
                TextButton({ runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }) {
                    Text(appText(R.string.bt_torrentdetailextras_ouvrir, url), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (adv.creator.isNotBlank()) CopyLine(vm, appText(R.string.bt_torrentdetailextras_cree), adv.creator)
        if (adv.createdAt > 0) CopyLine(vm, appText(R.string.bt_torrentdetailextras_cree2), DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(adv.createdAt * 1000)))
        if (adv.source.isNotBlank()) CopyLine(vm, appText(R.string.bt_torrentdetailextras_source), adv.source)
    }
    // LB-22: when the sharing goal will be reached at the present average
    val target = remember(t.id) { vm.bt.ratioTarget(t.id) }
    if (target > 0 && t.progress >= 1f) {
        val eta = secondsToRatio(t.uploadedTotal, t.downloadedTotal, t.totalWanted, target, vm.bt.torrentRates.averageUp(t.id))
        CopyLine(
            vm, appText(R.string.bt_torrentdetailextras_ratio_vise),
            "%.2f · ".format(target) + when (eta) {
                null -> appText(R.string.bt_torrentdetailextras_envoi_trop_lent)
                0L -> appText(R.string.bt_torrentdetailextras_atteint_deja)
                else -> appText(R.string.bt_torrentdetailextras_atteint) + Format.eta(eta)
            },
        )
    }
    // LB-29: where the peers come from, and which sources this torrent may use
    val s = remember(d.peers) { PeerSources.of(d.peers) }
    CopyLine(vm, appText(R.string.bt_torrentdetailextras_pairs_trouves), appText(R.string.bt_torrentdetailextras_tracker_dht_pex, s.tracker, s.dht, s.pex, s.lsd, s.incoming))
    // BD-13: the same since the app was opened, with the networks the app asks itself
    val finds = remember(d.peers) { vm.bt.peerFinds.of(t.id) }
    finds.forEach { o ->
        val line = if (o.origin.reachKnown) appText(R.string.origine_personnes_ligne, o.found, o.reached, o.alone) else appText(R.string.origine_personnes_ligne_i2p, o.found, o.alone)
        CopyLine(vm, o.origin.label, line)
    }
    if (finds.isNotEmpty()) Text(appText(R.string.origine_personnes_aide), style = MaterialTheme.typography.bodySmall)
    finds.filter { it.origin.peersOnly }.forEach { Text(appText(R.string.origine_pairs_seulement, it.origin.label), style = MaterialTheme.typography.bodySmall) }
    if (adv != null) {
        val src = adv.sources
        Text(
            if (src.canChange) appText(R.string.bt_torrentdetailextras_sources_torrent) else appText(R.string.bt_torrentdetailextras_torrent_prive_seulement),
            Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall,
        )
        // each switch changes its own source only (LB-29)
        SwitchLine("DHT", src.dht && src.isPrivate.not(), src.canChange) { on -> vm.background { vm.bt.setSource(t.id, fr.lillite.partage.bittorrent.TorrentEngine.Source.DHT, on) } }
        if (src.canChange && !src.dhtGeneral) {
            Text(appText(R.string.bt_torrentdetailextras_dht_coupee_reglages), style = MaterialTheme.typography.bodySmall)
        }
        SwitchLine(appText(R.string.bt_torrentdetailextras_echange_pairs_pex), src.pex && src.isPrivate.not(), src.canChange) { on -> vm.background { vm.bt.setSource(t.id, fr.lillite.partage.bittorrent.TorrentEngine.Source.PEX, on) } }
        SwitchLine(appText(R.string.bt_torrentdetailextras_decouverte_locale_lsd), src.lsd && src.isPrivate.not(), src.canChange) { on -> vm.background { vm.bt.setSource(t.id, fr.lillite.partage.bittorrent.TorrentEngine.Source.LSD, on) } }
        // LB-27: only offered when I2P is on
        val bt = vm.settings.value.bt ?: vm.btSettings()
        if (vm.i2pOn() && src.canChange) {
            SwitchLine(appText(R.string.bt_torrentdetailextras_torrent), src.i2pOnly, !(src.i2pOnly && src.i2pTrackersOnly)) { on ->
                vm.background { if (!vm.bt.setI2pOnly(t.id, on)) vm.copyMessage(appText(R.string.bt_torrentdetailextras_tous_ses_trackers)) }
            }
            Text(
                if (bt.i2pMixed) appText(R.string.bt_torrentdetailextras_pairs_reseau_public)
                else appText(R.string.bt_torrentdetailextras_pairs_seulement_anonyme),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        SwitchLine(appText(R.string.bt_torrentdetailextras_premiers_derniers_morceaux), adv.firstLast, true) { on -> vm.background { vm.bt.setFirstLast(t.id, on) } }
        // LB-10: only a complete torrent can super-seed
        SwitchLine(appText(R.string.bt_torrentdetailextras_super_seeding), adv.superSeeding, t.progress >= 1f) { on ->
            vm.background { if (!vm.bt.setSuperSeedingChecked(t.id, on)) vm.copyMessage(appText(R.string.bt_torrentdetailextras_super_seeding_demande)) }
        }
    }
    // LB-24: a text report of the torrent, addresses masked unless asked
    Row(Modifier.padding(top = 8.dp)) {
        TextButton({ copyText(ctx, vm, appText(R.string.bt_torrentdetailextras_rapport), TorrentReport.text(t, d, adv, size = Format::size)) }) { Text(appText(R.string.bt_torrentdetailextras_copier_rapport)) }
        TextButton({ shareText(ctx, appText(R.string.bt_torrentdetailextras_rapport_torrent), TorrentReport.text(t, d, adv, size = Format::size)) }) { Text(appText(R.string.bt_torrentdetailextras_partager_rapport)) }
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
    Row(Modifier.fillMaxWidth().toggleable(shown, enabled = enabled, role = Role.Switch, onValueChange = { shown = it; onChange(it) }).padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(shown, null, enabled = enabled)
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
