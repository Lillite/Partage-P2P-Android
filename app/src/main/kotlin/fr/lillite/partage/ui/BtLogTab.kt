package fr.lillite.partage.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.BtLog
import fr.lillite.partage.core.Journal
import fr.lillite.partage.i18n.appText

/**
 * The BitTorrent log on screen (LA-11, BU-95): trackers, DHT, disk, network, peers, I2P and
 * the rest, errors only or everything, a search in the text, a copy of what is shown, and a
 * button that writes more details for half an hour. The full log is still shared from
 * Réglages › Journal et diagnostic.
 */
@Composable
fun BtLogTab(vm: MainViewModel) {
    val ctx = LocalContext.current
    var part by rememberSaveable { mutableStateOf(BtLog.Part.ALL) }
    var errorsOnly by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var tick by remember { mutableIntStateOf(0) }
    WhileVisible { while (true) { kotlinx.coroutines.delay(3_000); tick++ } }
    val lines = remember(tick, part, errorsOnly, query) { BtLog.filter(Journal.ring(), part, errorsOnly, query) }
    val detailed = remember(tick) { Journal.levels().keys.containsAll(BtLog.detailCategories) }

    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), singleLine = true,
            placeholder = { Text(appText(R.string.bt_btlogtab_chercher_journal_bittorrent)) },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = { if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(Icons.Default.Close, appText(R.string.bt_bthistoryscreen_effacer)) } },
        )
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            BtLog.Part.entries.forEach { p -> FilterChip(part == p, { part = p }, label = { Text(p.label) }) }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(errorsOnly, { errorsOnly = !errorsOnly }, label = { Text(appText(R.string.bt_btlogtab_erreurs_avertissements_seulement)) })
            TextButton({
                val text = lines.joinToString("\n") { it.text() }
                (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(appText(R.string.bt_btlogtab_journal_bittorrent), text))
                android.widget.Toast.makeText(ctx, appText(R.string.bt_btlogtab_ligne_copiee, lines.size), android.widget.Toast.LENGTH_SHORT).show()
            }, enabled = lines.isNotEmpty()) { Text(appText(R.string.bt_bthistoryscreen_copier)) }
            TextButton({
                BtLog.detailCategories.forEach { Journal.setLevel(it, Journal.Level.DEBUG, 30 * 60_000L) }
                tick++
            }, enabled = !detailed) { Text(if (detailed) appText(R.string.bt_btlogtab_details_actives_min) else appText(R.string.bt_btlogtab_plus_details_min)) }
        }
        if (lines.isEmpty()) Text(appText(R.string.bt_btlogtab_rien_cette_categorie), Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
        SelectionContainer(Modifier.weight(1f)) {
            LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
                items(lines, key = { "${it.session}:${it.seq}" }) { e ->
                    val color = when {
                        e.level.ordinal >= Journal.Level.ERROR.ordinal -> MaterialTheme.colorScheme.error
                        e.level == Journal.Level.WARN -> MaterialTheme.colorScheme.tertiary
                        else -> MaterialTheme.colorScheme.onSurface
                    }
                    Text(e.text().substringAfter("] "), Modifier.padding(vertical = 2.dp), style = MaterialTheme.typography.bodySmall, color = color)
                }
            }
        }
    }
}
