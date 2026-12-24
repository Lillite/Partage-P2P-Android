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
    WhileVisible {
        while (true) {
            view = runCatching { vm.engines.triblerView() }.getOrDefault(view)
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
        Text(stringResource(R.string.tribler_vie_privee), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun stopWords(b: TriblerBlock): String = when (b.kind) {
    TriblerStopKind.BT_STOPPED -> stringResource(R.string.tribler_pourquoi_bt)

    TriblerStopKind.KILL_SWITCH -> stringResource(R.string.tribler_pourquoi_coupure)

    TriblerStopKind.NO_INTERFACE -> stringResource(R.string.tribler_pourquoi_interface)

    TriblerStopKind.NO_IPV4 -> stringResource(R.string.tribler_pourquoi_ipv4)

    TriblerStopKind.PORT_BUSY -> stringResource(R.string.tribler_pourquoi_port, b.port)

    TriblerStopKind.SETTINGS -> when (b.reason) {
        TriblerStopReason.OFF, null -> stringResource(R.string.tribler_pourquoi_reglage)
        TriblerStopReason.PROXY -> stringResource(R.string.tribler_pourquoi_proxy)
        TriblerStopReason.ANONYMOUS -> stringResource(R.string.tribler_pourquoi_anonyme)
    }
}

private const val TRIBLER_REFRESH_MS = 2_000L
