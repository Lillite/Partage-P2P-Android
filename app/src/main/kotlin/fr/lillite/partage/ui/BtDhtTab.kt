package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The DHT window (LA-12, BU-140): state, routing table bucket by bucket, lookups under way,
 * live nodes, what other nodes stored with us, the I2P DHT and the local DHT index. libtorrent
 * is asked every 5 s while the screen is open.
 */
@Composable
fun BtDhtTab(vm: MainViewModel) {
    val settings by vm.settings.collectAsState()
    val dht by vm.bt.insights.dht.collectAsState()
    val counters by vm.bt.insights.counters.collectAsState()
    val crawl by vm.bt.crawl.collectAsState()
    var running by remember { mutableStateOf(false) }
    var i2p by remember { mutableStateOf<fr.lillite.partage.bittorrent.i2p.I2pDhtService.Status?>(null) }
    var showNodes by rememberSaveable { mutableStateOf(false) }
    WhileVisible {
        while (true) {
            withContext(Dispatchers.IO) {
                running = runCatching { vm.bt.dhtRunning() }.getOrDefault(false)
                runCatching { vm.bt.requestDhtStats() }
                i2p = runCatching { vm.bt.i2pDhtStatus }.getOrNull()
            }
            kotlinx.coroutines.delay(5_000)
        }
    }
    val bt = settings.bt ?: vm.btSettings()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("État", style = MaterialTheme.typography.titleMedium)
        StatLine("DHT", if (!bt.dht) "coupée dans les réglages" else if (running) "en marche" else "arrêtée")
        StatLine("Lecture seule (BEP 43)", if (bt.dhtReadOnly) "oui" else if (bt.dhtReadOnlyOnMobile) "en données mobiles seulement" else "non")
        StatLine("Nœuds connus", (counters["dht.dht_nodes"] ?: 0L).toString())
        StatLine("Nœuds en réserve", (counters["dht.dht_node_cache"] ?: 0L).toString())
        StatLine("Torrents annoncés chez nous", (counters["dht.dht_torrents"] ?: 0L).toString())
        StatLine("Pairs stockés pour les autres", (counters["dht.dht_peers"] ?: 0L).toString())
        StatLine("Éléments fixes / modifiables (BEP 44)", "${counters["dht.dht_immutable_data"] ?: 0} / ${counters["dht.dht_mutable_data"] ?: 0}")
        Text("Les torrents privés n'utilisent jamais la DHT.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

        if (dht.isEmpty() && running) Text("Demande de la table de routage à libtorrent…", style = MaterialTheme.typography.bodySmall)
        dht.values.sortedBy { it.isV6 }.forEach { node ->
            HorizontalDivider(Modifier.padding(vertical = 6.dp))
            Text(if (node.isV6) "DHT IPv6" else "DHT IPv4", style = MaterialTheme.typography.titleMedium)
            StatLine("Adresse locale", node.endpoint, mono = true)
            StatLine("Identifiant du nœud", node.nodeId.take(16) + "…", mono = true)
            StatLine("Nœuds dans la table", "${node.nodes} (+ ${node.replacements} en réserve)")
            Text("Table de routage, seau par seau", Modifier.padding(top = 4.dp), fontWeight = FontWeight.SemiBold)
            node.buckets.forEachIndexed { i, b ->
                StatLine("Seau ${i + 1}", "${b.nodes} nœud(s), ${b.replacements} en réserve, actif il y a ${b.lastActiveSeconds} s", mono = true)
            }
            Text("Recherches en cours (${node.lookups.size})", Modifier.padding(top = 4.dp), fontWeight = FontWeight.SemiBold)
            if (node.lookups.isEmpty()) Text("Aucune en ce moment.", style = MaterialTheme.typography.bodySmall)
            node.lookups.forEach { l ->
                StatLine("${l.type} ${l.target}", "${l.outstanding} en attente · ${l.responses} réponses · ${l.timeouts} sans réponse · ${l.nodesLeft} à interroger", mono = true)
            }
            if (node.liveNodes.isNotEmpty()) {
                TextButton({ showNodes = !showNodes }) { Text(if (showNodes) "Masquer les nœuds vivants" else "Nœuds vivants (${node.liveNodes.size})") }
                if (showNodes) SelectionContainer { Column { node.liveNodes.forEach { Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall) } } }
            }
        }

        HorizontalDivider(Modifier.padding(vertical = 6.dp))
        Text("DHT I2P", style = MaterialTheme.typography.titleMedium)
        val s = i2p
        if (s == null || !bt.i2pDht) StatLine("État", if (!bt.i2pDht) "coupée dans les réglages" else "inconnue")
        else {
            StatLine("État", s.state)
            StatLine("Nœuds", s.nodes.toString())
            StatLine("Pairs trouvés", s.peersFound.toString())
            StatLine("Torrents annoncés", s.torrentsAnnounced.toString())
        }

        HorizontalDivider(Modifier.padding(vertical = 6.dp))
        Text("Index DHT local", style = MaterialTheme.typography.titleMedium)
        StatLine("Exploration", if (crawl.running) "en cours" else "arrêtée (Réglages › Découverte)")
        StatLine("Torrents indexés", crawl.indexed.toString())
        StatLine("Empreintes vues", crawl.sampled.toString())
        StatLine("Métadonnées reçues", crawl.fetched.toString())
        StatLine("Nœuds en attente", crawl.nodes.toString())
    }
}
