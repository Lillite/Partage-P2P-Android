package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.TriblerStopReason
import fr.lillite.partage.tribler.TriblerBlock
import fr.lillite.partage.tribler.TriblerStopKind
import fr.lillite.partage.tribler.TriblerView
import kotlinx.coroutines.delay

/**
 * LH-11, LH-12: the Tribler node on BitTorrent's « Connexion avancée » page: running, with its peers,
 * the torrents learned and its packets, or stopped, with why in plain words; and what Tribler peers
 * see of a search, said plainly. Read every 2 s while on screen.
 */
@Composable
fun TriblerSection(vm: MainViewModel) {
    var view by remember { mutableStateOf(TriblerView(null, null)) }
    // LH-17: what the torrents sent through the tunnels receive and send now (their own sessions)
    var anonymousRates by remember { mutableStateOf(0L to 0L) }
    WhileVisible {
        while (true) {
            view = runCatching { vm.engines.triblerView() }.getOrDefault(view)
            // the engine's lock may be held for seconds (stop, start): read off the main thread
            anonymousRates = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { vm.bt.anonymousRates() }.getOrDefault(anonymousRates) }
            delay(TRIBLER_REFRESH_MS)
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("tribler")) {
        Text(stringResource(R.string.tribler_titre), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.tribler_aide), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val s = view.status
        val b = view.block
        val small = MaterialTheme.typography.bodyMedium
        when {
            s != null -> {
                Text(stringResource(R.string.tribler_marche, s.port), Modifier.padding(top = 4.dp).testTag("tribler-etat"), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.tribler_pairs, s.peers), style = small)
                Text(stringResource(R.string.tribler_connus, s.known), style = small)
                Text(stringResource(R.string.tribler_paquets, s.sent, s.received), style = small)
                if (s.lastAsked > 0) Text(stringResource(R.string.tribler_derniere, s.lastAsked, s.lastAnswered), style = small)
            }

            b != null -> Text(stringResource(R.string.tribler_arret, stopWords(b)), Modifier.padding(top = 4.dp).testTag("tribler-etat"), style = MaterialTheme.typography.titleSmall)

            else -> Text(stringResource(R.string.tribler_demarrage), Modifier.padding(top = 4.dp).testTag("tribler-etat"), style = MaterialTheme.typography.titleSmall)
        }
        // LH-18: with a circuit, the peers see the exit's address and a key drawn for each search
        val privacy = if (view.tunnels?.searchThroughTunnels == true) R.string.tribler_vie_privee_tunnel else R.string.tribler_vie_privee
        Text(stringResource(privacy), Modifier.padding(top = 4.dp).testTag("tribler-vie-privee"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TunnelsBlock(view.tunnels, remember(view) { runCatching { vm.bt.anonymousWaiting().size }.getOrDefault(0) }, anonymousRates)
    }
}

/** LH-17: the tunnels: circuits, relays, rates, what we carry for others and why not, torrents waiting. */
@Composable
private fun TunnelsBlock(t: fr.lillite.partage.tribler.TunnelView?, waiting: Int, anonymousRates: Pair<Long, Long>) {
    val small = MaterialTheme.typography.bodyMedium
    Text(stringResource(R.string.tribler_tunnels_titre), Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleSmall)
    when {
        t == null || !t.running -> Text(
            if (t?.missing != null) stringResource(R.string.tribler_tunnels_absent, t.missing) else stringResource(R.string.tribler_tunnels_arret),
            Modifier.testTag("tribler-tunnels"),
            style = small,
        )

        else -> Column(Modifier.testTag("tribler-tunnels")) {
            val c = t.counts
            Text(stringResource(R.string.tribler_tunnels_circuits, c.ready, c.building, c.hidden), style = small)
            Text(stringResource(R.string.tribler_tunnels_pairs, c.peers), style = small)
            Text(stringResource(R.string.tribler_tunnels_debit, fr.lillite.partage.core.Format.rate(t.ourRate)), style = small)
            Text(
                stringResource(R.string.tribler_torrents_anonymes_debit, fr.lillite.partage.core.Format.rate(anonymousRates.first), fr.lillite.partage.core.Format.rate(anonymousRates.second)),
                Modifier.testTag("tribler-debit-anonyme"),
                style = small,
            )
            val relay = when (t.hold) {
                null -> stringResource(R.string.tribler_relais_actif, c.relays, c.exits, fr.lillite.partage.core.Format.rate(t.carriedRate))
                fr.lillite.partage.tribler.tunnels.RelayHold.OFF -> stringResource(R.string.tribler_relais_off)
                fr.lillite.partage.tribler.tunnels.RelayHold.NOT_WIFI -> stringResource(R.string.tribler_relais_wifi)
                fr.lillite.partage.tribler.tunnels.RelayHold.NOT_CHARGING -> stringResource(R.string.tribler_relais_charge)
                fr.lillite.partage.tribler.tunnels.RelayHold.CEILING -> stringResource(R.string.tribler_relais_plafond)
            }
            Text(relay, Modifier.testTag("tribler-relais"), style = small)
        }
    }
    if (waiting > 0) Text(stringResource(R.string.tribler_tunnels_attente, waiting), style = small)
    Text(stringResource(R.string.tribler_tunnels_aide), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun stopWords(b: TriblerBlock): String = triblerStopWords(b)

/** Why Tribler is stopped, in plain words and in the app's language (this page and the Centre de santé). */
fun triblerStopWords(b: TriblerBlock): String = when (b.kind) {
    TriblerStopKind.BT_STOPPED -> fr.lillite.partage.i18n.appText(R.string.tribler_pourquoi_bt)

    TriblerStopKind.KILL_SWITCH -> fr.lillite.partage.i18n.appText(R.string.tribler_pourquoi_coupure)

    TriblerStopKind.NO_INTERFACE -> fr.lillite.partage.i18n.appText(R.string.tribler_pourquoi_interface)

    TriblerStopKind.NO_IPV4 -> fr.lillite.partage.i18n.appText(R.string.tribler_pourquoi_ipv4)

    TriblerStopKind.PORT_BUSY -> fr.lillite.partage.i18n.appText(R.string.tribler_pourquoi_port, b.port)

    TriblerStopKind.SETTINGS -> when (b.reason) {
        TriblerStopReason.OFF, null -> fr.lillite.partage.i18n.appText(R.string.tribler_pourquoi_reglage)
        TriblerStopReason.PROXY -> fr.lillite.partage.i18n.appText(R.string.tribler_pourquoi_proxy)
        TriblerStopReason.ANONYMOUS -> fr.lillite.partage.i18n.appText(R.string.tribler_pourquoi_anonyme)
    }
}

private const val TRIBLER_REFRESH_MS = 2_000L
