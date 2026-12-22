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
import fr.lillite.partage.VuzeDhtBlock
import fr.lillite.partage.VuzeDhtStopKind
import fr.lillite.partage.VuzeDhtView
import fr.lillite.partage.bittorrent.VuzeStopReason
import kotlinx.coroutines.delay

/**
 * LD-43: the Vuze/BiglyBT DHT on BitTorrent's « Connexion avancée » page: running, with what it
 * knows and does (nodes, torrents announced, peers found, our address as the others see it, packets),
 * or stopped, with why in plain words. Read every 2 s while on screen; its UDP port is in the ports.
 */
@Composable
fun VuzeDhtSection(vm: MainViewModel) {
    var view by remember { mutableStateOf(VuzeDhtView(null, null)) }
    WhileVisible {
        while (true) {
            view = runCatching { vm.engines.vuzeDhtView() }.getOrDefault(view)
            delay(VUZE_REFRESH_MS)
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("dht-vuze")) {
        Text(stringResource(R.string.vuze_titre), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.vuze_aide), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val s = view.status
        val b = view.block
        val small = MaterialTheme.typography.bodyMedium
        when {
            s != null -> {
                Text(stringResource(R.string.vuze_marche), Modifier.padding(top = 4.dp).testTag("dht-vuze-etat"), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.vuze_noeuds, s.contacts), style = small)
                Text(stringResource(R.string.vuze_annonces, s.announced), style = small)
                Text(stringResource(R.string.vuze_pairs, s.peersFound), style = small)
                Text(stringResource(R.string.vuze_valeurs, s.stored), style = small)
                Text(stringResource(R.string.vuze_adresse, s.external ?: stringResource(R.string.vuze_adresse_inconnue)), style = small)
                Text(stringResource(R.string.vuze_paquets, s.sent, s.received), style = small)
            }

            b != null -> Text(stringResource(R.string.vuze_arret, stopWords(b)), Modifier.padding(top = 4.dp).testTag("dht-vuze-etat"), style = MaterialTheme.typography.titleSmall)

            else -> Text(stringResource(R.string.vuze_demarrage), Modifier.padding(top = 4.dp).testTag("dht-vuze-etat"), style = MaterialTheme.typography.titleSmall)
        }
    }
}

@Composable
private fun stopWords(b: VuzeDhtBlock): String = when (b.kind) {
    VuzeDhtStopKind.BT_STOPPED -> stringResource(R.string.vuze_pourquoi_bt)

    VuzeDhtStopKind.KILL_SWITCH -> stringResource(R.string.vuze_pourquoi_coupure)

    VuzeDhtStopKind.NO_INTERFACE -> stringResource(R.string.vuze_pourquoi_interface)

    VuzeDhtStopKind.PORT_BUSY -> stringResource(R.string.vuze_pourquoi_port, b.port)

    VuzeDhtStopKind.SETTINGS -> when (b.reason) {
        VuzeStopReason.OFF, null -> stringResource(R.string.vuze_pourquoi_reglage)
        VuzeStopReason.DHT_OFF -> stringResource(R.string.vuze_pourquoi_dht)
        VuzeStopReason.PROXY -> stringResource(R.string.vuze_pourquoi_proxy)
        VuzeStopReason.ANONYMOUS -> stringResource(R.string.vuze_pourquoi_anonyme)
    }
}

private const val VUZE_REFRESH_MS = 2_000L
