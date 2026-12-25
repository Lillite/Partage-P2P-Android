package fr.lillite.partage.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.social.ListedTorrent
import fr.lillite.partage.bittorrent.social.TorrentFriend
import fr.lillite.partage.bittorrent.social.TorrentFriends
import fr.lillite.partage.core.Format
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * LF-14: BitTorrent › Outils › Annuaire des torrents. Publish one's list of public torrents (never
 * the private ones) under one's directory key, share its link, follow other members' links and
 * browse their lists (any torrent added from them by its magnet).
 */
@Composable
internal fun TorrentDirectoryScreen(vm: MainViewModel) {
    val bt = vm.bt
    val user by vm.settings.collectAsState()
    val settings = user.bt ?: vm.btSettings()
    val friends by bt.torrentFriends.list.collectAsState()
    val context = LocalContext.current
    val res = LocalResources.current
    val scope = rememberCoroutineScope()
    var link by remember { mutableStateOf<String?>(null) }
    var follow by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    val lists = remember { mutableStateMapOf<String, List<ListedTorrent>?>() }
    val shape = bt.torrents.collectAsState().value.map { Triple(it.id, it.v1Hash, it.isPrivate) }
    // as many as the list really holds (no private, I2P nor DHT-off torrent), asked off the main thread
    val shown by produceState(0, shape) { value = withContext(Dispatchers.IO) { bt.dhtShareableIds().size } }

    fun copyText(text: String) = context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("lien", text))

    LazyColumn(Modifier.fillMaxWidth().testTag("annuaire-torrents"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.lf_annuaire_intro), style = MaterialTheme.typography.bodyMedium)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.lf_annuaire_publier), Modifier.weight(1f))
                    Switch(
                        checked = settings.torrentDirectory,
                        onCheckedChange = { on -> vm.updateBt { it.copy(torrentDirectory = on) } },
                        modifier = Modifier.testTag("annuaire-publier"),
                    )
                }
                // LF-14, PP-02: said before it is turned on, the list is then tied to the directory nickname
                Text(stringResource(R.string.lf_annuaire_lie_pseudo), style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("annuaire-lie-pseudo"))
                Text(pluralStringResource(R.plurals.lf_annuaire_combien, shown, shown), style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = {
                    scope.launch {
                        link = withContext(Dispatchers.IO) { bt.directoryLink() }
                        link?.let(::copyText)
                        message = res.getString(if (link == null) R.string.lf_annuaire_sans_cle else R.string.lf_annuaire_copie)
                    }
                }, modifier = Modifier.testTag("annuaire-lien")) { Text(stringResource(R.string.lf_annuaire_mon_lien)) }
                link?.let { l ->
                    Text(l, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("annuaire-mon-lien"))
                    TextButton(onClick = {
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, l)
                        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }) { Text(stringResource(R.string.lf_annuaire_partager)) }
                }
                message?.let { Text(it, color = MaterialTheme.colorScheme.primary, modifier = Modifier.testTag("annuaire-message")) }
            }
        }
        item {
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.lf_annuaire_suivre_titre), style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(follow, { follow = it }, label = { Text(stringResource(R.string.lf_annuaire_lien_ami)) }, modifier = Modifier.fillMaxWidth().testTag("annuaire-ami-lien"))
                OutlinedTextField(name, { name = it.take(40) }, label = { Text(stringResource(R.string.lf_annuaire_nom_ami)) }, modifier = Modifier.fillMaxWidth())
                OutlinedButton(onClick = {
                    val key = TorrentFriends.keyOf(follow)
                    if (key == null) {
                        message = res.getString(R.string.lf_annuaire_pas_un_lien)
                    } else {
                        bt.torrentFriends.add(TorrentFriend(key, name.trim().ifEmpty { key.take(8) }))
                        follow = ""
                        name = ""
                    }
                }, modifier = Modifier.testTag("annuaire-suivre")) { Text(stringResource(R.string.lf_annuaire_suivre)) }
            }
        }
        if (friends.isEmpty()) item { Text(stringResource(R.string.lf_annuaire_aucun_ami), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall) }
        items(friends, key = { it.publicKey }) { f ->
            FriendCard(f, lists[f.publicKey], lists.containsKey(f.publicKey), onOpen = {
                lists[f.publicKey] = null
                scope.launch { lists[f.publicKey] = runCatching { bt.readTorrentList(f.publicKey) }.getOrNull() ?: emptyList() }
            }, onAdd = { t -> vm.openAddLink("magnet:?xt=urn:btih:${t.infoHash}&dn=" + java.net.URLEncoder.encode(t.name, "UTF-8"), t.name) }, onRemove = { bt.torrentFriends.remove(f.publicKey) })
        }
    }
}

@Composable
private fun FriendCard(f: TorrentFriend, list: List<ListedTorrent>?, opened: Boolean, onOpen: () -> Unit, onAdd: (ListedTorrent) -> Unit, onRemove: () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("annuaire-ami")) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(f.name, style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onOpen) { Text(stringResource(R.string.lf_annuaire_voir)) }
                TextButton(onClick = onRemove) { Text(stringResource(R.string.lf_annuaire_ne_plus_suivre)) }
            }
            when {
                !opened -> Unit

                list == null -> Text(stringResource(R.string.lf_annuaire_lecture))

                list.isEmpty() -> Text(stringResource(R.string.lf_annuaire_liste_vide))

                else -> list.forEach { t ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(t.name, style = MaterialTheme.typography.bodyMedium)
                            Text(Format.size(t.size), style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton(onClick = { onAdd(t) }) { Text(stringResource(R.string.lf_annuaire_ajouter)) }
                    }
                }
            }
        }
    }
}
