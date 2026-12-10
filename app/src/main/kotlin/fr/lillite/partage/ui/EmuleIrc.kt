package fr.lillite.partage.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.ed2k.IrcClient

/** eMule's IRC window: server messages, channels, private chats; ed2k links open the add dialog. */
@Composable
fun EmuleIrcTab(vm: MainViewModel) {
    val st by vm.ircState.collectAsState()
    var current by rememberSaveable { mutableStateOf(IrcClient.SERVER) }
    var input by rememberSaveable { mutableStateOf("") }
    var joining by remember { mutableStateOf(false) }
    var listing by remember { mutableStateOf(false) }
    val chat = st.chats.firstOrNull { it.name.equals(current, true) } ?: st.chats.firstOrNull()
    LaunchedEffect(chat?.name, chat?.lines?.size) { chat?.let { vm.ircRead(it.name) } }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                when {
                    st.connected -> "Connecté : ${st.nick}"
                    st.connecting -> "Connexion…"
                    st.error != null -> "Déconnecté : ${st.error}"
                    else -> "Déconnecté"
                },
                Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
            )
            if (st.connected || st.connecting) TextButton({ vm.ircDisconnect() }) { Text("Quitter") }
            else TextButton({ vm.ircReconnect() }) { Text("Se connecter") }
        }
        if (st.connected) Row(Modifier.padding(horizontal = 8.dp)) {
            TextButton({ joining = true }) { Text("Rejoindre un salon") }
            TextButton({ vm.ircList(); listing = true }) { Text("Liste des salons") }
            if (chat != null && chat.name != IrcClient.SERVER) TextButton({ vm.ircPart(chat.name); current = IrcClient.SERVER }) { Text("Fermer") }
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            st.chats.forEach { c ->
                FilterChip(c.name == chat?.name, { current = c.name }, label = { Text(c.name + if (c.unread > 0 && c.name != chat?.name) " (${c.unread})" else "") })
            }
        }
        if (chat != null && chat.topic.isNotBlank()) Text(chat.topic, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, maxLines = 2)
        if (chat != null && chat.users.isNotEmpty()) Text("${chat.users.size} personnes", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.labelSmall)
        HorizontalDivider()
        val list = rememberLazyListState()
        val lines = chat?.lines.orEmpty()
        LaunchedEffect(lines.size) { if (lines.isNotEmpty()) list.scrollToItem(lines.size - 1) }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list) {
            items(lines) { l ->
                val link = Regex("ed2k://\\\\|[^\\\\s]+").find(l.text)?.value
                Column(Modifier.fillMaxWidth().let { m -> if (link != null) m.clickable { vm.openAddLink(link, originDetail = "IRC") } else m }.padding(horizontal = 16.dp, vertical = 2.dp)) {
                    Text(
                        (if (l.from.isNotEmpty()) "<${l.from}> " else "") + l.text,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (l.own) FontWeight.SemiBold else null,
                        color = if (link != null) MaterialTheme.colorScheme.primary else if (l.notice) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                input, { input = it }, Modifier.weight(1f), singleLine = true, enabled = st.connected,
                placeholder = { Text(if (chat?.name == IrcClient.SERVER) "Commande IRC (ex. /join #salon)" else "Message (/me, /msg pseudo …)") },
            )
            TextButton({ chat?.let { vm.ircSay(it.name, input) }; input = "" }, enabled = st.connected && input.isNotBlank()) { Text("Envoyer") }
        }
    }

    if (joining) {
        var name by remember { mutableStateOf("#") }
        AlertDialog(
            onDismissRequest = { joining = false },
            title = { Text("Rejoindre un salon") },
            text = { OutlinedTextField(name, { name = it }, singleLine = true) },
            confirmButton = { TextButton({ vm.ircJoin(name); current = name.trim(); joining = false }) { Text("Rejoindre") } },
            dismissButton = { TextButton({ joining = false }) { Text("Annuler") } },
        )
    }
    if (listing) AlertDialog(
        onDismissRequest = { listing = false },
        title = { Text("Salons (${st.channelList.size})") },
        text = {
            if (st.channelList.isEmpty()) Text("Liste demandée au serveur…")
            else LazyColumn {
                items(st.channelList.take(500)) { (n, users, topic) ->
                    Column(Modifier.fillMaxWidth().clickable { vm.ircJoin(n); current = n; listing = false }.padding(vertical = 6.dp)) {
                        Text("$n · $users", style = MaterialTheme.typography.bodyMedium)
                        if (topic.isNotBlank()) Text(topic, style = MaterialTheme.typography.bodySmall, maxLines = 2)
                    }
                }
            }
        },
        confirmButton = { TextButton({ listing = false }) { Text("Fermer") } },
    )
}
