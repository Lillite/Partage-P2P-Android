package fr.lillite.partage.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.Links
import fr.lillite.partage.ed2k.Ed2kState
import fr.lillite.partage.ed2k.Friend
import fr.lillite.partage.ed2k.RemoteFiles
import fr.lillite.partage.i18n.appText
import fr.lillite.partage.security.findActivity

/** Clients: messages, friends (with their slot and their files), and our own friend link (ED-66, ED-67). */
@Composable
fun EmuleClientsTab(vm: MainViewModel, state: Ed2kState) {
    val ctx = LocalContext.current
    val friends by vm.friends.collectAsState()
    val chats by vm.conversations.collectAsState()
    val browse by vm.remoteFiles.collectAsState()
    var chatWith by rememberSaveable { mutableStateOf<String?>(null) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var newChat by remember { mutableStateOf<Friend?>(null) }
    val met by vm.metClients.collectAsState()
    val notes by vm.clientNotes.collectAsState()
    var metFilter by rememberSaveable { mutableStateOf("") }
    var metOpen by rememberSaveable { mutableStateOf(false) }
    var noting by remember { mutableStateOf<fr.lillite.partage.ed2k.MetClient?>(null) }
    val spam by vm.spamMessages.collectAsState()
    var spamOpen by rememberSaveable { mutableStateOf(false) }
    var spamReply by remember { mutableStateOf<fr.lillite.partage.ed2k.SpamMessage?>(null) }
    var lists by rememberSaveable { mutableStateOf(false) }
    var myQr by rememberSaveable { mutableStateOf(false) }
    var editFriend by remember { mutableStateOf<Friend?>(null) }
    var friendFilter by rememberSaveable { mutableStateOf("") }
    val prefs by vm.settings.collectAsState()

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton({ adding = true }) { Text(appText(R.string.em_emuleclientstab_ajouter_ami)) }
                val ext = state.externalAddress
                if (ext != null && state.ports.tcp > 0) TextButton({
                    copy(ctx, Links.friendLink("Partage P2P", ext, state.ports.tcp))
                    vm.copyMessage(appText(R.string.em_emuleclientstab_ton_lien_ami))
                }) { Text(appText(R.string.em_emuleclientstab_copier_mon_lien)) }
                if (ext != null && state.ports.tcp > 0) TextButton({ myQr = true }) { Text("QR") }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton({ vm.openChat("") }) { Text(appText(R.string.em_emuleclientstab_messagerie)) }
                TextButton({ lists = true }) { Text(appText(R.string.em_emuleclientstab_bloques_confiance)) }
            }
        }
        item { SectionTitle(appText(R.string.em_emuleclientstab_messages)) }
        if (chats.isEmpty()) item {
            Text(
                appText(R.string.em_emuleclientstab_aucune_conversation_messages),
                Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
            )
        }
        items(chats, key = { "c" + it.key }) { c ->
            Column(Modifier.fillMaxWidth().clickable { chatWith = c.key }.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(c.name + if (c.unread > 0) appText(R.string.em_emuleclientstab_non, c.unread) else "", fontWeight = if (c.unread > 0) FontWeight.Bold else FontWeight.Normal)
                c.messages.lastOrNull()?.let { Text((if (it.incoming) "" else appText(R.string.em_emuleclientstab_toi)) + it.text, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall) }
            }
            HorizontalDivider()
        }
        item {
            Row(Modifier.fillMaxWidth().clickable { spamOpen = !spamOpen }, verticalAlignment = Alignment.CenterVertically) {
                SectionTitle(appText(R.string.em_emuleclientstab_spam, spam.size) + if (spamOpen) "" else " ▸")
            }
        }
        if (spamOpen) {
            if (spam.isEmpty()) item {
                Text(
                    appText(R.string.em_emuleclientstab_rien_ici_messages),
                    Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
                )
            } else item {
                TextButton({ vm.clearSpam() }, Modifier.padding(horizontal = 8.dp)) { Text(appText(R.string.em_emuledownloads_tout_effacer)) }
            }
            items(spam, key = { "s" + it.key + it.time }) { m -> SpamRow(m, onReply = { spamReply = m }, onNotSpam = { vm.notSpam(m.key) }, onDelete = { vm.deleteSpam(m.key, m.time) }) }
        }
        item { SectionTitle(appText(R.string.em_emuleclientstab_amis)) }
        if (friends.isEmpty()) item {
            Text(
                appText(R.string.em_emuleclientstab_aucun_ami_ami),
                Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
            )
        }
        if (friends.size > 8) item {
            OutlinedTextField(friendFilter, { friendFilter = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), label = { Text(appText(R.string.em_emuleclientstab_chercher_ami_groupe)) }, singleLine = true)
        }
        val fq = friendFilter.trim().lowercase()
        val now = System.currentTimeMillis()
        // favourites first, then those online, then by group and name (CF-20, CF-23)
        val sortedFriends = friends
            .filter { fq.isEmpty() || it.shown.lowercase().contains(fq) || it.name.lowercase().contains(fq) || it.group.lowercase().contains(fq) }
            .sortedWith(compareByDescending<Friend> { it.favorite }.thenByDescending { it.online(now) }.thenBy { it.group.lowercase() }.thenBy { it.shown.lowercase() })
        items(sortedFriends, key = { "f" + it.key }) { f ->
            FriendRow(vm, f, onChat = { newChat = f }, onEdit = { editFriend = f }) { copy(ctx, Links.friendLink(f.name, f.host, f.port)); vm.copyMessage(appText(R.string.em_emuledownloads_lien_ami_copie)) }
        }
        item { SectionTitle(appText(R.string.em_emuleclientstab_annuaire_partage)) }
        item { DirectoryCard(vm) { m -> newChat = Friend(m.pseudo, m.host, m.port, userHash = m.userHash) } }
        item {
            Row(Modifier.fillMaxWidth().clickable { metOpen = !metOpen }, verticalAlignment = Alignment.CenterVertically) {
                SectionTitle(appText(R.string.em_emuleclientstab_clients_rencontres_connectes, met.size, met.count { it.connected }) + if (metOpen) "" else " ▸")
            }
        }
        if (metOpen) {
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(metFilter, { metFilter = it }, Modifier.weight(1f), label = { Text(appText(R.string.em_emuleclientstab_pseudo_logiciel_note)) }, singleLine = true)
                    TextButton({ vm.clearMetClients() }) { Text(appText(R.string.em_emuleclientstab_vider)) }
                }
            }
            val q = metFilter.trim().lowercase()
            val shown = met.filter { c ->
                q.isEmpty() || c.name.lowercase().contains(q) || (c.software ?: "").lowercase().contains(q) || c.host.contains(q) ||
                    (notes[c.key] ?: "").lowercase().contains(q)
            }
            if (shown.isEmpty()) item {
                Text(
                    if (met.isEmpty()) appText(R.string.em_emuleclientstab_personne_instant_chaque) else appText(R.string.em_emuleclientstab_aucun_client_correspond),
                    Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
                )
            }
            items(shown.take(MET_SHOWN), key = { "m" + it.key }) { c ->
                MetClientRow(vm, c, notes[c.key], onChat = { newChat = Friend(c.name.ifBlank { c.host }, c.host, c.port, userHash = c.key.takeIf { k -> k.length == 32 }) }, onNote = { noting = c })
            }
            if (shown.size > MET_SHOWN) item {
                Text(appText(R.string.em_emuleclientstab_autres_affine_recherche, shown.size - MET_SHOWN), Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    noting?.let { c -> ClientNoteDialog(c.name.ifBlank { c.host }, notes[c.key].orEmpty(), save = { vm.setClientNote(c.key, it) }) { noting = null } }

    if (adding) AddFriendDialog(vm) { adding = false }
    chats.firstOrNull { it.key == chatWith }?.let { c ->
        LaunchedEffect(c.key, c.messages.size) { vm.markRead(c.key) }
        ChatDialog(
            c.name, c.messages, onSend = { vm.sendMessage(c.host, c.port, c.name, it) }, onForget = { vm.forgetConversation(c.key); chatWith = null },
            conversation = c, onCaptcha = { vm.answerCaptcha(c.key, it) },
            onExpand = { chatWith = null; vm.openChat(c.key) },
        ) { chatWith = null }
    }
    newChat?.let { f ->
        val existing = chats.firstOrNull { it.key == f.key || (it.host == f.host && it.port == f.port) }
        ChatDialog(
            f.name, existing?.messages.orEmpty(), onSend = { vm.sendMessage(f.host, f.port, f.name, it) }, onForget = null,
            conversation = existing, onCaptcha = existing?.let { e -> { a: String -> vm.answerCaptcha(e.key, a) } },
            onExpand = existing?.let { e -> { newChat = null; vm.openChat(e.key) } },
        ) { newChat = null }
    }
    spamReply?.let { m ->
        // Its held messages are shown; answering moves them into a normal conversation.
        val held = spam.filter { it.key == m.key }.sortedBy { it.time }.map { fr.lillite.partage.ed2k.ChatMessage(true, it.text, it.time) }
        ChatDialog(
            m.name, held, onSend = { vm.replyToSpam(m.key, it); spamReply = null; chatWith = m.key }, onForget = null,
        ) { spamReply = null }
    }
    browse?.let { b -> RemoteFilesDialog(vm, b) { vm.clearRemoteFiles() } }
    if (lists) SpamListsDialog(vm) { lists = false }
    editFriend?.let { f -> FriendEditDialog(vm, f) { editFriend = null } }
    if (myQr) state.externalAddress?.let { ext ->
        AlertDialog(
            onDismissRequest = { myQr = false },
            title = { Text(appText(R.string.em_emuleclientstab_mon_lien_ami)) },
            text = {
                Column {
                    QrCode(Links.friendLink(prefs.emule.nickname, ext, state.ports.tcp), Modifier.fillMaxWidth().heightIn(max = 300.dp))
                    Text(appText(R.string.em_emuleclientstab_ton_ami_lit), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton({ myQr = false }) { Text(appText(R.string.em_emuledownloads_fermer)) } },
        )
    }
}

/** Blocked senders, trusted people and what the filters did (CF-6, CF-7, CF-12). */
@Composable
private fun SpamListsDialog(vm: MainViewModel, close: () -> Unit) {
    val blocked by vm.blocked.collectAsState()
    val trusted by vm.trustedList.collectAsState()
    val stats by vm.spamStats.collectAsState()
    AlertDialog(
        onDismissRequest = close,
        title = { Text(appText(R.string.em_emuleclientstab_bloques_confiance)) },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                Text(appText(R.string.em_emuleclientstab_bloques, blocked.size), fontWeight = FontWeight.SemiBold)
                if (blocked.isEmpty()) Text(appText(R.string.em_emuleclientstab_personne_bloquer_conversation), style = MaterialTheme.typography.bodySmall)
                blocked.forEach { k ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(k, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                        TextButton({ vm.unblock(k) }) { Text(appText(R.string.em_emuleclientstab_debloquer)) }
                    }
                }
                Text(appText(R.string.em_emuleclientstab_confiance, trusted.size), Modifier.padding(top = 12.dp), fontWeight = FontWeight.SemiBold)
                if (trusted.isEmpty()) Text(appText(R.string.em_emuleclientstab_personne_spam_reponse), style = MaterialTheme.typography.bodySmall)
                trusted.forEach { k ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(k, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                        TextButton({ vm.setTrusted(k, false) }) { Text(appText(R.string.em_emuledownloads_retirer)) }
                    }
                }
                Text(appText(R.string.em_emuleclientstab_filtres_ont_retenu), Modifier.padding(top = 12.dp), fontWeight = FontWeight.SemiBold)
                if (stats.isEmpty()) Text(appText(R.string.em_emuleclientstab_rien_instant), style = MaterialTheme.typography.bodySmall)
                stats.entries.sortedByDescending { it.value }.forEach { (reason, n) -> Text(appText(R.string.em_libelle_valeur, reason, n), style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(close) { Text(appText(R.string.em_emuledownloads_fermer)) } },
    )
}

/** A friend's own settings: our name for them, group, favourite, notifications (CF-21 to CF-23). */
@Composable
private fun FriendEditDialog(vm: MainViewModel, f: Friend, close: () -> Unit) {
    var alias by rememberSaveable { mutableStateOf(f.alias) }
    var group by rememberSaveable { mutableStateOf(f.group) }
    var favorite by rememberSaveable { mutableStateOf(f.favorite) }
    var notify by rememberSaveable { mutableStateOf(f.notifyOnline) }
    var watch by rememberSaveable { mutableStateOf(f.watchFiles) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                OutlinedTextField(alias, { alias = it.take(40) }, Modifier.fillMaxWidth(), label = { Text(appText(R.string.em_emuleclientstab_nom_affiche_vide)) }, singleLine = true)
                OutlinedTextField(group, { group = it.take(30) }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text(appText(R.string.em_emuleclientstab_groupe_famille_travail)) }, singleLine = true)
                DialogSwitch(appText(R.string.em_emuleclientstab_favori), favorite) { favorite = it }
                DialogSwitch(appText(R.string.em_emuleclientstab_prevenir_quand_connecte), notify) { notify = it }
                DialogSwitch(appText(R.string.em_emuleclientstab_signaler_ses_nouveaux), watch) { watch = it }
            }
        },
        confirmButton = {
            TextButton({
                vm.editFriend(f.key) { it.copy(alias = alias.trim(), group = group.trim(), favorite = favorite, notifyOnline = notify, watchFiles = watch) }
                close()
            }) { Text(appText(R.string.em_emuledownloads_enregistrer)) }
        },
        dismissButton = { TextButton(close) { Text(appText(R.string.em_emuledownloads_annuler)) } },
    )
}

/** AC-4: a switch of the friend window, read with its label and state as one item. */
@Composable
private fun DialogSwitch(label: String, value: Boolean, set: (Boolean) -> Unit) {
    Row(Modifier.toggleable(value, role = Role.Switch, onValueChange = set), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(value, null)
    }
}

@Composable
private fun SectionTitle(t: String) =
    Text(t, Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp).semantics { heading() }, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)

private const val MET_SHOWN = 300

@Composable
private fun MetClientRow(vm: MainViewModel, c: fr.lillite.partage.ed2k.MetClient, note: String?, onChat: () -> Unit, onNote: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable { menu = !menu }.padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(
            (if (c.connected) "● " else "") + vm.flag(c.host) + c.name.ifBlank { appText(R.string.em_emuleclientstab_sans_pseudo) },
            fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Text(
            listOfNotNull(c.software, "${c.host}:${c.port}", c.downloadFile?.let { appText(R.string.em_emuleclientstab_source, it) }, appText(R.string.em_vu, android.text.format.DateUtils.getRelativeTimeSpanString(c.lastSeen)))
                .joinToString(" · "),
            style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        if (!note.isNullOrBlank()) Text(appText(R.string.em_emuleclientstab_note, note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
        if (menu) {
            if (c.key.length == 32) {
                val cr = vm.clientCredit(c.key)
                if (cr.uploaded > 0 || cr.downloaded > 0) Text(
                    appText(R.string.em_emuleclientstab_lui_envoye_recu, Format.size(cr.uploaded), Format.size(cr.downloaded)),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Row {
                TextButton(onChat) { Text(appText(R.string.em_emuleclientstab_message)) }
                TextButton({ vm.askShared(c.host, c.port, c.name, c.key) }) { Text(appText(R.string.em_emuleclientstab_ses_fichiers)) }
                TextButton({ vm.addFriend(c.name.ifBlank { c.host }, c.host, c.port) }) { Text(appText(R.string.em_emuleclientstab_ami)) }
                TextButton(onNote) { Text(appText(R.string.em_emuleclientstab_note2)) }
            }
        }
    }
    HorizontalDivider()
}

/** A private note on a client: it stays on the phone and nobody else sees it. */
@Composable
internal fun ClientNoteDialog(name: String, current: String, save: (String) -> Unit, close: () -> Unit) {
    var text by rememberSaveable { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(appText(R.string.em_emuleclientstab_note3, name), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                Text(appText(R.string.em_emuleclientstab_note_privee_elle), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(text, { text = it.take(fr.lillite.partage.ed2k.MetClients.MAX_NOTE) }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text(appText(R.string.em_emuleclientstab_note2)) })
            }
        },
        confirmButton = { TextButton({ save(text); close() }) { Text(appText(R.string.em_emuledownloads_enregistrer)) } },
        dismissButton = {
            Row {
                if (current.isNotEmpty()) TextButton({ save(""); close() }) { Text(appText(R.string.em_emuledownloads_effacer)) }
                TextButton(close) { Text(appText(R.string.em_emuledownloads_annuler)) }
            }
        },
    )
}

@Composable
private fun FriendRow(vm: MainViewModel, f: Friend, onChat: () -> Unit, onEdit: () -> Unit, onCopy: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable { menu = !menu }.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                val online = f.online(System.currentTimeMillis())
                Text(
                    (if (online) "● " else "") + (if (f.favorite) "★ " else "") + vm.flag(f.host) + f.shown +
                        (if (f.alias.isNotBlank() && f.alias != f.name) " (${f.name})" else "") + (if (f.group.isNotBlank()) " · ${f.group}" else ""),
                    fontWeight = FontWeight.Medium,
                    color = if (online) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    "${f.host}:${f.port} · " + if (f.lastSeen > 0) appText(R.string.em_vu, android.text.format.DateUtils.getRelativeTimeSpanString(f.lastSeen)) else appText(R.string.em_emuleclientstab_jamais),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Text(appText(R.string.em_emuleclientstab_slot_ami), style = MaterialTheme.typography.labelSmall)
            Switch(f.friendSlot, { vm.setFriendSlot(f.key, it) }, Modifier.padding(start = 4.dp).named(appText(R.string.em_emuleclientstab_slot_ami) + " " + f.shown))
        }
        if (menu) Row {
            TextButton(onChat) { Text(appText(R.string.em_emuleclientstab_message)) }
            TextButton({ vm.askShared(f.host, f.port, f.name, f.userHash) }) { Text(appText(R.string.em_emuleclientstab_ses_fichiers)) }
            TextButton(onCopy) { Text(appText(R.string.em_emuleclientstab_lien)) }
            TextButton(onEdit) { Text(appText(R.string.em_emuleclientstab_modifier)) }
            TextButton({ vm.removeFriend(f.key) }) { Text(appText(R.string.em_emuledownloads_retirer)) }
        }
    }
    HorizontalDivider()
}

@Composable
private fun AddFriendDialog(vm: MainViewModel, close: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var address by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(appText(R.string.em_emuleclientstab_ajouter_ami)) },
        text = {
            Column {
                OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth(), label = { Text(appText(R.string.em_emuleclientstab_port_lien_friend)) }, singleLine = true)
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text(appText(R.string.em_emuleclientstab_nom_facultatif)) }, singleLine = true)
                Text(appText(R.string.em_emuleclientstab_faut_ton_ami), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton({
                val t = address.trim()
                val link = Links.parse(t) as? fr.lillite.partage.core.ParsedLink.Ed2kFriend
                if (link != null) vm.addFriend(name.ifBlank { link.name }, link.host, link.port)
                else {
                    val host = t.substringBeforeLast(':').trim('[', ']')
                    val port = t.substringAfterLast(':', "").toIntOrNull()
                    if (host.isNotBlank() && port != null && port in 1..65535) vm.addFriend(name, host, port) else vm.copyMessage(appText(R.string.em_emuleclientstab_ecris_port_colle))
                }
                close()
            }, enabled = address.isNotBlank()) { Text(appText(R.string.em_emuledownloads_ajouter)) }
        },
        dismissButton = { TextButton(close) { Text(appText(R.string.em_emuledownloads_annuler)) } },
    )
}

@Composable
internal fun ChatDialog(
    name: String, messages: List<fr.lillite.partage.ed2k.ChatMessage>, onSend: (String) -> Unit, onForget: (() -> Unit)?,
    conversation: fr.lillite.partage.ed2k.Conversation? = null, onCaptcha: ((String) -> Unit)? = null,
    onExpand: (() -> Unit)? = null, close: () -> Unit,
) {
    // CF-78: the small conversation window of the eMule tab waits behind the lock too
    val lockMode = fr.lillite.partage.security.LocalLockMode.current
    val lockedNow by fr.lillite.partage.security.LockState.locked.collectAsState()
    if (lockedNow && fr.lillite.partage.core.security.AppLock.covers(lockMode, messagesScreen = true)) {
        val ctx = androidx.compose.ui.platform.LocalContext.current
        val activity = remember(ctx) { ctx.findActivity() }
        AlertDialog(
            onDismissRequest = close,
            title = { Text(appText(R.string.em_emuleclientstab_messages_verrouilles)) },
            text = { Text(appText(R.string.em_emuleclientstab_deverrouille_ton_empreinte)) },
            confirmButton = { TextButton({ activity?.let { fr.lillite.partage.security.askUnlock(it) {} } }) { Text(appText(R.string.em_emuleclientstab_deverrouiller)) } },
            dismissButton = { TextButton(close) { Text(appText(R.string.em_emuledownloads_fermer)) } },
        )
        return
    }
    var text by rememberSaveable { mutableStateOf("") }
    var answer by rememberSaveable { mutableStateOf("") }
    val captcha = conversation?.captcha
    val picture = remember(captcha) {
        captcha?.let { runCatching { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }.getOrNull() }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState(), reverseScrolling = true)) {
                    if (messages.isEmpty()) Text(appText(R.string.em_emuleclientstab_aucun_message), style = MaterialTheme.typography.bodySmall)
                    messages.forEach { m ->
                        Text(
                            if (m.incoming) appText(R.string.em_libelle_valeur, name, m.text) else appText(R.string.em_emuleclientstab_toi) + m.text,
                            Modifier.fillMaxWidth().padding(vertical = 2.dp),
                            color = if (m.incoming) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                conversation?.captchaNote?.let { Text(it, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary) }
                if (picture != null && onCaptcha != null) {
                    Text(appText(R.string.em_emuleclientstab_demande_recopier_ces, name), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
                    androidx.compose.foundation.Image(
                        picture, appText(R.string.em_emuleclientstab_lettres_recopier),
                        Modifier.padding(vertical = 4.dp).height(80.dp).background(androidx.compose.ui.graphics.Color.White),
                        filterQuality = androidx.compose.ui.graphics.FilterQuality.None,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(answer, { answer = it.take(8) }, Modifier.weight(1f), label = { Text(appText(R.string.em_emuleclientstab_lettres)) }, singleLine = true)
                        TextButton({ onCaptcha(answer); answer = "" }, enabled = answer.isNotBlank()) { Text(appText(R.string.em_emuleclientstab_valider)) }
                    }
                }
                OutlinedTextField(
                    text, { text = it.take(fr.lillite.partage.ed2k.Community.MAX_MESSAGE) }, Modifier.fillMaxWidth().padding(top = 8.dp),
                    label = { Text(appText(R.string.em_emuleclientstab_message)) },
                )
            }
        },
        confirmButton = { TextButton({ onSend(text); text = "" }, enabled = text.isNotBlank()) { Text(appText(R.string.em_emuleclientstab_envoyer)) } },
        dismissButton = {
            Row {
                if (onForget != null) TextButton(onForget) { Text(appText(R.string.em_emuledownloads_effacer)) }
                // the full messenger: bubbles, send time, receipts, attachments
                if (onExpand != null) TextButton(onExpand) { Text(appText(R.string.em_emuleclientstab_agrandir)) }
                TextButton(close) { Text(appText(R.string.em_emuledownloads_fermer)) }
            }
        },
    )
}

/**
 * A client's shared files (ED-66): where the request is and for how long (VF-14), why it
 * failed (VF-4 to VF-7), the list kept in memory while a fresh one comes (VF-13), ask again
 * (VF-15), and a lazy list with a filter and a sort for thousands of files (VF-16, VF-17).
 */
@Composable
internal fun RemoteFilesDialog(vm: MainViewModel, b: RemoteFiles, close: () -> Unit) {
    var filter by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { androidx.compose.runtime.mutableIntStateOf(0) }
    // the time shown while it waits: one tick a second, only while it waits
    var clock by remember { androidx.compose.runtime.mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(b.state, b.askedAt) {
        while (b.state == RemoteFiles.State.ASKING) { clock = System.currentTimeMillis(); kotlinx.coroutines.delay(1_000) }
    }
    val q = filter.trim().lowercase()
    val shown = remember(b.files, q, sort) {
        val l = if (q.isEmpty()) b.files else b.files.filter { it.name.lowercase().contains(q) }
        when (sort) {
            1 -> l.sortedByDescending { it.size }
            2 -> l.sortedBy { it.size }
            else -> l
        }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(appText(R.string.em_emuleclientstab_fichiers, b.name), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                Text(remoteFilesStatus(b, clock), style = MaterialTheme.typography.bodySmall)
                b.reason?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = if (b.state == RemoteFiles.State.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary)
                }
                if (b.files.size > 8) {
                    OutlinedTextField(filter, { filter = it }, Modifier.fillMaxWidth().padding(top = 4.dp), label = { Text(appText(R.string.em_emuleclientstab_chercher_liste)) }, singleLine = true)
                    TextButton({ sort = (sort + 1) % FILE_SORTS.size }) { Text(appText(R.string.em_emuleclientstab_tri) + FILE_SORTS[sort]) }
                }
                LazyColumn(Modifier.heightIn(max = 480.dp)) {
                    items(shown) { f ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                                Text(f.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(Format.size(f.size), style = MaterialTheme.typography.bodySmall)
                            }
                            TextButton({ vm.download(Links.ed2kLink(f.name, f.size, f.md4), f.name) }) { Text(appText(R.string.em_emuleclientstab_telecharger)) }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(close) { Text(appText(R.string.em_emuledownloads_fermer)) } },
        dismissButton = {
            // VF-15: ask again after a failure or a refusal, or refresh a list received
            if (b.state != RemoteFiles.State.ASKING) TextButton({ vm.retryRemoteFiles() }) { Text(if (b.state == RemoteFiles.State.DONE) appText(R.string.em_emulescreen_actualiser) else appText(R.string.em_emuleclientstab_reessayer)) }
        },
    )
}

private val FILE_SORTS: List<String>
    get() = listOf(appText(R.string.em_emuleclientstab_tri_nom), appText(R.string.em_emuleclientstab_plus_gros), appText(R.string.em_emuleclientstab_plus_petits))

/** One line on the request: its step and time, or how many files and how old the list is. */
internal fun remoteFilesStatus(b: RemoteFiles, now: Long): String {
    val age = if (b.receivedAt > 0) appText(R.string.em_emuleclientstab_liste_recue, ago(now - b.receivedAt)) else ""
    return when (b.state) {
        RemoteFiles.State.ASKING -> {
            val step = b.phase.label + if (b.askedAt > 0) appText(R.string.em_emuleclientstab_depuis, ((now - b.askedAt).coerceAtLeast(0) / 1000)) else ""
            // the words shown before VF stay: « Demande en cours », then the step (VF-14)
            if (b.refreshing) appText(R.string.em_emuleclientstab_fichier_mise_jour, b.files.size, age, step) else appText(R.string.em_emuleclientstab_demande_cours, step)
        }

        RemoteFiles.State.DONE -> appText(R.string.em_emuleclientstab_fichier, b.files.size)

        RemoteFiles.State.DENIED -> appText(R.string.em_emuleclientstab_refuse_client_montre) + if (b.files.isNotEmpty()) appText(R.string.em_emuleclientstab_derniere_liste, age) else ""

        RemoteFiles.State.FAILED -> (if (b.unreachable || unreachable(b.reason)) appText(R.string.em_emuleclientstab_client_injoignable) else appText(R.string.em_emuleclientstab_echec_demande)) +
            if (b.files.isNotEmpty()) appText(R.string.em_emuleclientstab_derniere_liste, age) else ""
    }
}

/** The client could not be reached: the flag first (CF-62); the French reason is still read, as before, for a state built without it. */
private fun unreachable(reason: String?): Boolean =
    reason == null || reason.startsWith("Client injoignable") || reason == fr.lillite.partage.ed2k.Community.LOW_ID_UNREACHABLE

private fun ago(ms: Long): String {
    val m = (ms.coerceAtLeast(0) / 60_000).toInt()
    return if (m < 1) appText(R.string.em_emuleclientstab_moins_minute) else appText(R.string.em_emuledownloads_min, m)
}

private fun copy(ctx: Context, text: String) =
    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("ed2k", text))


/** One held message: who, when, why, the text, and what to do with it. */
@Composable
private fun SpamRow(m: fr.lillite.partage.ed2k.SpamMessage, onReply: () -> Unit, onNotSpam: () -> Unit, onDelete: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(
            m.name + " · " + java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(m.time)),
            style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
        )
        Text(m.text, style = MaterialTheme.typography.bodyMedium)
        Text(appText(R.string.em_emuleclientstab_retenu) + m.reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row {
            TextButton(onReply) { Text(appText(R.string.em_emuleclientstab_repondre)) }
            TextButton(onNotSpam) { Text(appText(R.string.em_emuleclientstab_spam2)) }
            TextButton(onDelete) { Text(appText(R.string.em_emuledownloads_effacer)) }
        }
    }
    HorizontalDivider()
}
