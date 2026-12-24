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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.i18n.appText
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
    val plan by vm.bt.bootstrapPlan.collectAsState()
    val hundred by vm.bt.dhtHundredNodes.collectAsState()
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
        Text(appText(R.string.bt_btdhttab_etat), style = MaterialTheme.typography.titleMedium)
        StatLine("DHT", if (!bt.dht) appText(R.string.bt_btdhttab_coupee_reglages) else if (running) appText(R.string.bt_btdhttab_marche) else appText(R.string.bt_btdhttab_arretee))
        StatLine(appText(R.string.bt_btdhttab_lecture_seule_bep), if (bt.dhtReadOnly) appText(R.string.bt_mot_oui) else if (bt.dhtReadOnlyOnMobile) appText(R.string.bt_btdhttab_donnees_mobiles_seulement) else appText(R.string.bt_btdhttab_non))
        StatLine(appText(R.string.bt_btdhttab_nuds_connus), (counters["dht.dht_nodes"] ?: 0L).toString())
        StatLine(appText(R.string.bt_btdhttab_nuds_reserve), (counters["dht.dht_node_cache"] ?: 0L).toString())
        StatLine(appText(R.string.bt_btdhttab_torrents_annonces_chez), (counters["dht.dht_torrents"] ?: 0L).toString())
        StatLine(appText(R.string.bt_btdhttab_pairs_stockes_autres), (counters["dht.dht_peers"] ?: 0L).toString())
        StatLine(appText(R.string.bt_btdhttab_elements_fixes_modifiables), "${counters["dht.dht_immutable_data"] ?: 0} / ${counters["dht.dht_mutable_data"] ?: 0}")
        Text(appText(R.string.bt_btdhttab_torrents_prives_utilisent), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        // RS-38: the bootstrap nodes this start left out (still in the list) and those it added
        StatLine(appText(R.string.bt_btdhttab_amorcage_sautes), plan.skipped.joinToString().ifEmpty { appText(R.string.bt_btdhttab_amorcage_aucun) })
        if (plan.added.isNotEmpty()) Text(pluralStringResource(R.plurals.bt_btdhttab_amorcage_ajoutes, plan.added.size, plan.added.size, plan.added.joinToString()), style = MaterialTheme.typography.bodySmall)
        val table = appText(if (hundred.fromSaved) R.string.bt_btdhttab_table_enregistree else R.string.bt_btdhttab_table_neuve)
        StatLine(
            appText(R.string.bt_btdhttab_cent_noeuds),
            if (hundred.ms > 0) appText(R.string.bt_btdhttab_secondes_depuis, ((hundred.ms + 999) / 1000).toInt(), table) else appText(R.string.bt_btdhttab_cent_noeuds_pas_encore),
        )

        if (dht.isEmpty() && running) Text(appText(R.string.bt_btdhttab_demande_table_routage), style = MaterialTheme.typography.bodySmall)
        dht.values.sortedBy { it.isV6 }.forEach { node ->
            HorizontalDivider(Modifier.padding(vertical = 6.dp))
            Text(if (node.isV6) appText(R.string.bt_btdhttab_dht_ipv) else appText(R.string.bt_btdhttab_dht_ipv2), style = MaterialTheme.typography.titleMedium)
            StatLine(appText(R.string.bt_btdhttab_adresse_locale), node.endpoint, mono = true)
            StatLine(appText(R.string.bt_btdhttab_identifiant_nud), node.nodeId.take(16) + "…", mono = true)
            StatLine(appText(R.string.bt_btdhttab_nuds_table), appText(R.string.bt_btdhttab_reserve, node.nodes, node.replacements))
            Text(appText(R.string.bt_btdhttab_table_routage_seau), Modifier.padding(top = 4.dp), fontWeight = FontWeight.SemiBold)
            node.buckets.forEachIndexed { i, b ->
                StatLine(appText(R.string.bt_btdhttab_seau, i + 1), appText(R.string.bt_btdhttab_nud_reserve_actif, b.nodes, b.replacements, b.lastActiveSeconds), mono = true)
            }
            Text(appText(R.string.bt_btdhttab_recherches_cours, node.lookups.size), Modifier.padding(top = 4.dp), fontWeight = FontWeight.SemiBold)
            if (node.lookups.isEmpty()) Text(appText(R.string.bt_btdhttab_aucune_moment), style = MaterialTheme.typography.bodySmall)
            node.lookups.forEach { l ->
                StatLine("${l.type} ${l.target}", appText(R.string.bt_btdhttab_attente_reponses_sans, l.outstanding, l.responses, l.timeouts, l.nodesLeft), mono = true)
            }
            if (node.liveNodes.isNotEmpty()) {
                TextButton({ showNodes = !showNodes }) { Text(if (showNodes) appText(R.string.bt_btdhttab_masquer_nuds_vivants) else appText(R.string.bt_btdhttab_nuds_vivants, node.liveNodes.size)) }
                if (showNodes) SelectionContainer { Column { node.liveNodes.forEach { Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall) } } }
            }
        }

        HorizontalDivider(Modifier.padding(vertical = 6.dp))
        Text("DHT I2P", style = MaterialTheme.typography.titleMedium)
        val s = i2p
        if (s == null || !bt.i2pDht) StatLine(appText(R.string.bt_btdhttab_etat), if (!bt.i2pDht) appText(R.string.bt_btdhttab_coupee_reglages) else appText(R.string.bt_btdhttab_inconnue))
        else {
            StatLine(appText(R.string.bt_btdhttab_etat), s.state)
            StatLine(appText(R.string.bt_btdhttab_nuds), s.nodes.toString())
            StatLine(appText(R.string.bt_btdhttab_pairs_trouves), s.peersFound.toString())
            StatLine(appText(R.string.bt_btdhttab_torrents_annonces), s.torrentsAnnounced.toString())
        }

        HorizontalDivider(Modifier.padding(vertical = 6.dp))
        Text(appText(R.string.bt_btdhttab_index_dht_local), style = MaterialTheme.typography.titleMedium)
        StatLine(appText(R.string.bt_btdhttab_exploration), if (crawl.running) appText(R.string.bt_btdhttab_cours) else appText(R.string.bt_btdhttab_arretee_reglages_decouverte))
        StatLine(appText(R.string.bt_btdhttab_torrents_indexes), crawl.indexed.toString())
        StatLine(appText(R.string.bt_btdhttab_empreintes_vues), crawl.sampled.toString())
        StatLine(appText(R.string.bt_btdhttab_metadonnees_recues), crawl.fetched.toString())
        StatLine(appText(R.string.bt_btdhttab_nuds_attente), crawl.nodes.toString())
    }
}
