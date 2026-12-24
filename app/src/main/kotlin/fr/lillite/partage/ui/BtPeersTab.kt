package fr.lillite.partage.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.GlobalPeer
import fr.lillite.partage.bittorrent.PeerView
import fr.lillite.partage.core.Format
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * « Pairs et envois » (LA-5, BU-47): every connected peer of every torrent in one list, who
 * we send to and who sends to us, with country, client, torrent, transport and encryption.
 * Read from the engine every 2 s while on screen, never on the main thread.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BtPeersTab(vm: MainViewModel) {
    val settings by vm.settings.collectAsState()
    var peers by remember { mutableStateOf<List<GlobalPeer>?>(null) }
    var filter by rememberSaveable { mutableStateOf(PeerView.Filter.ALL) }
    var sort by rememberSaveable { mutableStateOf(PeerView.Sort.UP) }
    var query by rememberSaveable { mutableStateOf("") }
    var sortMenu by remember { mutableStateOf(false) }
    var banning by remember { mutableStateOf<GlobalPeer?>(null) }
    WhileVisible {
        while (true) {
            peers = withContext(Dispatchers.IO) { runCatching { vm.bt.allPeers() }.getOrDefault(emptyList()) }
            kotlinx.coroutines.delay(1_000L * settings.btTab.refreshSeconds.coerceIn(2, 10))
        }
    }
    val all = peers.orEmpty()
    val shown = remember(all, filter, sort, query) { PeerView.apply(all, filter, sort, query) { vm.flag(peerHost(it)) } }
    val totals = PeerView.totals(all)

    Column(Modifier.fillMaxSize()) {
        Text(
            appText(R.string.bt_btpeerstab_pairs_torrent_servis, totals.peers, totals.torrents, totals.uploading, Format.rate(totals.upRate), totals.downloading, Format.rate(totals.downRate)),
            Modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = MaterialTheme.typography.bodySmall,
        )
        // RS-28: the share of browser peers (WebRTC), every torrent together
        totals.webTorrent.let { w ->
            Text(
                appText(R.string.bt_btpeerstab_part_webtorrent, w.webTorrent, w.peers, w.percent),
                Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
            )
        }
        Row(Modifier.padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                query, { query = it }, Modifier.weight(1f), singleLine = true,
                placeholder = { Text(appText(R.string.bt_btpeerstab_adresse_client_torrent)) },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(Icons.Default.Close, appText(R.string.bt_bthistoryscreen_effacer)) } },
            )
            Box {
                IconButton({ sortMenu = true }) { Icon(Icons.AutoMirrored.Filled.Sort, appText(R.string.bt_btpeerstab_trier_pairs)) }
                DropdownMenu(sortMenu, { sortMenu = false }) {
                    PeerView.Sort.entries.forEach { k -> DropdownMenuItem({ Text(if (k == sort) "✓ ${k.label}" else k.label) }, { sort = k; sortMenu = false }) }
                }
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            PeerView.Filter.entries.forEach { f -> FilterChip(filter == f, { filter = f }, label = { Text("${f.label} (${all.count { f.accepts(it) }})") }) }
        }
        if (peers == null) Text(appText(R.string.bt_btpeerstab_lecture_pairs), Modifier.padding(16.dp))
        else if (shown.isEmpty()) Text(if (all.isEmpty()) appText(R.string.bt_btpeerstab_aucun_pair_connecte) else appText(R.string.bt_btpeerstab_aucun_pair_correspond), Modifier.padding(16.dp))
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            items(shown.distinctBy { it.torrentId + "|" + it.address }, key = { it.torrentId + "|" + it.address }) { p ->
                val flag = vm.flag(peerHost(p.address))
                val desc = appText(R.string.bt_btpeerstab_torrent_reception_envoi, p.client, p.address, p.torrentName, p.connection, p.encryption, Format.rate(p.downRate.toLong()), Format.rate(p.upRate.toLong()), (p.progress * 100).toInt())
                Column(
                    Modifier.fillMaxWidth().combinedClickable(onClick = {}, onLongClick = { banning = p }).padding(horizontal = 16.dp, vertical = 8.dp)
                        .semantics(mergeDescendants = true) { contentDescription = desc },
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(flag + p.address, Modifier.weight(1f), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(appText(R.string.bt_pourcent, (p.progress * 100).toInt()), style = MaterialTheme.typography.labelSmall)
                    }
                    Text(p.client, fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        p.torrentName + if (p.privateTorrent) appText(R.string.bt_addtorrentscreen_prive) else "",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        appText(R.string.bt_btpeerstab_recu_envoye, Format.rate(p.downRate.toLong()), Format.rate(p.upRate.toLong()), Format.size(p.downloaded), Format.size(p.uploaded), p.connection) +
                            (if (p.encryption.isNotEmpty()) " · ${p.encryption}" else "") + (if (p.flags.isNotBlank()) " · ${p.flags}" else "") + " · ${p.source}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                HorizontalDivider()
            }
        }
    }

    banning?.let { p ->
        AlertDialog(
            onDismissRequest = { banning = null },
            title = { Text(appText(R.string.bt_btpeerstab_bannir_pair)) },
            text = { Text(appText(R.string.bt_btpeerstab_pourra_plus_connecter, p.client, p.address)) },
            confirmButton = { TextButton({ val ip = peerHost(p.address); vm.background { vm.bt.banPeer(ip) }; banning = null }) { Text(appText(R.string.bt_btpeerstab_bannir)) } },
            dismissButton = { TextButton({ banning = null }) { Text(appText(R.string.bt_addtorrentscreen_annuler)) } },
        )
    }
}
