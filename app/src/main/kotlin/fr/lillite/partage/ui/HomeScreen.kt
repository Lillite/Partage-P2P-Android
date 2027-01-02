package fr.lillite.partage.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.Tabs
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.ed2k.Reachability
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.delay

/**
 * Accueil (CF-56): speeds, transfers in progress, unread messages, the state of each network and
 * the free space, at a glance. Each card opens the screen it sums up. The universal search (CF-58)
 * sits on top.
 */
@Composable
fun HomeScreen(vm: MainViewModel, modifier: Modifier, openTab: (String) -> Unit) {
    // OA-93: the cards come back where they were left; a page asked from elsewhere goes back there
    val pages = rememberOpenPages(vm, Tabs.HOME)
    val asked by vm.homePage.collectAsState()
    androidx.compose.runtime.LaunchedEffect(asked) {
        asked?.let {
            pages.asked(it.page, it.from, it.keep)
            vm.homePageShown()
        }
    }
    KeptStack(pages.stack) { page ->
        when (page) {
            "" -> HomeCards(vm, modifier, openTab) { pages.open(it) }
            "transferts" -> Column(modifier.fillMaxSize()) { FullPage(appText(R.string.ui_homescreen_tous_transferts), pages::back) { AllTransfersScreen(vm) } }
            else -> Column(modifier.fillMaxSize()) { FullPage(appText(R.string.ui_homescreen_mes_fichiers), pages::back) { LibraryScreen(vm) } }
        }
    }
}

@Composable
private fun HomeCards(vm: MainViewModel, modifier: Modifier, openTab: (String) -> Unit, openPage: (String) -> Unit) {
    val transfers by vm.transfers.collectAsState()
    val ed2k by vm.ed2kState.collectAsState()
    val bt by vm.torrentStatus.collectAsState()
    val settings by vm.settings.collectAsState()
    val chats by vm.conversations.collectAsState()
    val cpu by vm.engines.cpu.state.collectAsState()
    var searching by rememberSaveable { mutableStateOf(false) }
    val space by produceState(0L to 0L) {
        // DG-24: Android's storage questions can take seconds (frozen screen seen in a report): off the main thread
        while (true) { value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { vm.freeSpace() to vm.totalSpace() }; delay(10_000) }
    }
    val vpn by produceState(false) {
        while (true) { value = runCatching { vm.vpnUp() }.getOrDefault(false); delay(5_000) }
    }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        AfterFailureCards(vm)
        // OA-16: two search doors on the Accueil; the Recherche page is no longer in the bar by default
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SearchDoor(
                    androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.oa_accueil_partout),
                    androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.oa_accueil_partout_aide),
                    "accueil-partout",
                ) { searching = true }
                SearchDoor(
                    androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.oa_accueil_fichiers),
                    androidx.compose.ui.res.stringResource(fr.lillite.partage.R.string.oa_accueil_fichiers_aide),
                    "accueil-fichiers",
                ) { openTab(Tabs.SEARCH) }
            }
            // the Réglages page may sit behind « Plus » (barre du bas configurable): always one tap from here
            androidx.compose.material3.IconButton({ openTab(Tabs.SETTINGS) }) { Icon(Icons.Default.Settings, appText(R.string.ui_searchsitesdialog_reglages)) }
        }

        val btDown = transfers.filter { it.network == NetworkId.BITTORRENT }.sumOf { it.downRate }
        val btUp = transfers.filter { it.network == NetworkId.BITTORRENT }.sumOf { it.upRate }
        val active = transfers.filter { it.state == TransferState.DOWNLOADING || it.state == TransferState.METADATA || it.state == TransferState.STALLED || it.state == TransferState.CHECKING }
        HomeCard(appText(R.string.ui_homescreen_debits), null) {
            // PF-I8: a slower phone is explained here, with the step (Réglages › Limite du processeur)
            cpuLimitedText(cpu)?.let { Text(it, Modifier.testTag("cpu-limite-accueil"), color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodySmall) }
            Text(appText(R.string.ui_homescreen_reception_envoi, Format.rate(btDown + ed2k.downRate), Format.rate(btUp + ed2k.upRate)), fontWeight = FontWeight.SemiBold)
            Text(appText(R.string.ui_homescreen_bittorrent_emule, Format.rate(btDown), Format.rate(btUp), Format.rate(ed2k.downRate), Format.rate(ed2k.upRate)), style = MaterialTheme.typography.bodySmall)
        }

        HomeCard(appText(R.string.ui_homescreen_transferts_cours, active.size), null) {
            if (active.isEmpty()) Text(appText(R.string.ui_homescreen_aucun_telechargement_cours), style = MaterialTheme.typography.bodySmall)
            active.sortedByDescending { it.downRate }.take(5).forEach { t ->
                Column(Modifier.fillMaxWidth().clickable { openTab(if (t.network == NetworkId.BITTORRENT) Tabs.TORRENTS else Tabs.EMULE) }.padding(vertical = 4.dp)) {
                    Text(t.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    LinearProgressIndicator({ t.progress }, Modifier.fillMaxWidth().padding(vertical = 2.dp))
                    Text(
                        "${t.network.label} · " + appText(R.string.bt_pourcent, (t.progress * 100).toInt()) + " · ${Format.rate(t.downRate)}" + (t.etaSeconds?.let { appText(R.string.ui_homescreen_reste_eta, Format.eta(it)) } ?: ""),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            Row {
                TextButton({ openTab(Tabs.TORRENTS) }) { Text(appText(R.string.ui_homescreen_torrents)) }
                TextButton({ openTab(Tabs.EMULE) }) { Text(appText(R.string.ui_searchextras_emule)) }
            }
        }

        HomeCard(appText(R.string.ui_homescreen_tous_transferts), { openPage("transferts") }) {
            Text(appText(R.string.ui_homescreen_bittorrent_emule_seule), style = MaterialTheme.typography.bodySmall)
        }

        HomeCard(appText(R.string.ui_homescreen_mes_fichiers), { openPage("fichiers") }) {
            Text(appText(R.string.ui_homescreen_tes_fichiers_termines), style = MaterialTheme.typography.bodySmall)
        }

        val unread = chats.sumOf { it.unread }
        HomeCard(appText(R.string.ui_homescreen_messages), { vm.openChat("") }) {
            Text(
                when {
                    unread > 0 -> appText(R.string.ui_homescreen_message_non_conversation, unread, chats.count { it.unread > 0 })
                    chats.isEmpty() -> appText(R.string.ui_homescreen_aucune_conversation)
                    else -> appText(R.string.ui_homescreen_tout_conversation, chats.size)
                },
                fontWeight = if (unread > 0) FontWeight.SemiBold else FontWeight.Normal,
            )
        }

        // OA-18: the card opens the Centre de santé; OA-53: its last reading in one line
        val health by vm.health.collectAsState()
        HomeCard(appText(R.string.ui_homescreen_reseaux), { vm.openSettings("sante") }) {
            health?.let { h ->
                Text(
                    h.summary, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                    color = if (h.light == fr.lillite.partage.health.HealthCenter.Light.RED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
            }
            // The engine's line already starts with « BitTorrent » (« BitTorrent actif · … »): not twice.
            val btLine = if (settings.bittorrent) bt.headline.removePrefix("BitTorrent").trimStart(' ', ':', '·').ifBlank { bt.headline } else appText(R.string.ui_homescreen_desactive)
            Text(appText(R.string.ui_homescreen_bittorrent) + btLine, style = MaterialTheme.typography.bodyMedium)
            if (settings.ed2k || settings.kad) {
                Text(appText(R.string.ui_homescreen_emule) + reachText(ed2k.reachability), style = MaterialTheme.typography.bodyMedium)
                Text(ed2k.serverLine(), style = MaterialTheme.typography.bodySmall)
                Text(ed2k.kadLine(), style = MaterialTheme.typography.bodySmall)
            } else Text(appText(R.string.ui_homescreen_emule_desactive), style = MaterialTheme.typography.bodyMedium)
            Text(if (vpn) appText(R.string.ui_homescreen_vpn_actif) else appText(R.string.ui_homescreen_vpn), style = MaterialTheme.typography.bodySmall)
            // Stopped (nothing asked for them yet, or « Tout arrêter »): one touch starts them again.
            if ((settings.bittorrent || settings.ed2k || settings.kad) && !bt.running && ed2k.reachability == Reachability.STOPPED && !vm.networksStarted)
                TextButton({ vm.startNetworks() }) { Text(appText(R.string.ui_onboarding_demarrer_reseaux)) }
        }

        val (free, total) = space
        HomeCard(appText(R.string.ui_homescreen_espace_libre), null) {
            Text(appText(R.string.ui_homescreen_libres, Format.size(free), Format.size(total)), fontWeight = FontWeight.SemiBold)
            if (total > 0) LinearProgressIndicator({ 1f - free.toFloat() / total }, Modifier.fillMaxWidth().padding(vertical = 4.dp))
            val min = settings.emule.minFreeMb.toLong() shl 20
            if (free in 1 until min) Text(appText(R.string.ui_homescreen_sous_seuil_telechargements, Format.size(min)), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
    }
    if (searching) UniversalSearch(vm, openTab) { searching = false }
}

private fun reachText(r: Reachability) = when (r) {
    Reachability.STOPPED -> appText(R.string.ui_homescreen_arrete)
    Reachability.OFFLINE -> appText(R.string.ui_homescreen_encore_connecte)
    Reachability.OPEN -> appText(R.string.ui_homescreen_joignable_partout_haute)
    Reachability.PARTIAL -> appText(R.string.ui_homescreen_joignable_seul_reseau)
    Reachability.FIREWALLED -> appText(R.string.ui_homescreen_derriere_pare_feu)
}

@Composable
private fun HomeCard(title: String, onClick: (() -> Unit)?, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth().let { if (onClick != null) it.clickable(onClick = onClick) else it }) {
        Column(Modifier.padding(14.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

/** OA-16: one search door of the Accueil (title, what it searches, test tag). */
@Composable
private fun SearchDoor(title: String, help: String, tag: String, open: () -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth().testTag(tag).clickable(onClick = open)) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Search, null)
            Column(Modifier.padding(start = 12.dp)) {
                Text(title, fontWeight = FontWeight.SemiBold)
                Text(help, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
