package fr.lillite.partage.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.Links
import fr.lillite.partage.ed2k.Ed2kState
import fr.lillite.partage.ed2k.Friend
import fr.lillite.partage.ed2k.RemoteFiles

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

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton({ adding = true }) { Text("Ajouter un ami") }
                val ext = state.externalAddress
                if (ext != null && state.ports.tcp > 0) TextButton({
                    copy(ctx, Links.friendLink("Partage P2P", ext, state.ports.tcp))
                    vm.copyMessage("Ton lien ami est copié")
                }) { Text("Copier mon lien ami") }
            }
        }
        item { SectionTitle("Messages") }
        if (chats.isEmpty()) item {
            Text(
                "Aucune conversation. Les messages des inconnus qui contiennent un lien ou des mots de spam vont dans le dossier Spam, plus bas : tu peux les lire et y répondre.",
                Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
            )
        }
        items(chats, key = { "c" + it.key }) { c ->
            Column(Modifier.fillMaxWidth().clickable { chatWith = c.key }.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(c.name + if (c.unread > 0) " · ${c.unread} non lu(s)" else "", fontWeight = if (c.unread > 0) FontWeight.Bold else FontWeight.Normal)
                c.messages.lastOrNull()?.let { Text((if (it.incoming) "" else "Toi : ") + it.text, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall) }
            }
            HorizontalDivider()
        }
        item {
            Row(Modifier.fillMaxWidth().clickable { spamOpen = !spamOpen }, verticalAlignment = Alignment.CenterVertically) {
                SectionTitle("Spam (${spam.size})" + if (spamOpen) "" else " ▸")
            }
        }
        if (spamOpen) {
            if (spam.isEmpty()) item {
                Text(
                    "Rien ici. Les messages que les filtres retiennent (liens d'inconnus, mots de spam, captcha, amis seulement) arrivent ici au lieu d'être jetés.",
                    Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
                )
            } else item {
                TextButton({ vm.clearSpam() }, Modifier.padding(horizontal = 8.dp)) { Text("Tout effacer") }
            }
            items(spam, key = { "s" + it.key + it.time }) { m -> SpamRow(m, onReply = { spamReply = m }, onNotSpam = { vm.notSpam(m.key) }, onDelete = { vm.deleteSpam(m.key, m.time) }) }
        }
        item { SectionTitle("Amis") }
        if (friends.isEmpty()) item {
            Text(
                "Aucun ami. Un ami garde un slot d'envoi rien que pour lui si tu l'actives, et peut voir tes fichiers partagés (Réglages › eMule › Communauté).",
                Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
            )
        }
        items(friends, key = { "f" + it.key }) { f -> FriendRow(vm, f, onChat = { newChat = f }) { copy(ctx, Links.friendLink(f.name, f.host, f.port)); vm.copyMessage("Lien ami copié") } }
        item { SectionTitle("Annuaire Partage P2P") }
        item { DirectoryCard(vm) { m -> newChat = Friend(m.pseudo, m.host, m.port, userHash = m.userHash) } }
        item {
            Row(Modifier.fillMaxWidth().clickable { metOpen = !metOpen }, verticalAlignment = Alignment.CenterVertically) {
                SectionTitle("Clients rencontrés (${met.size}, ${met.count { it.connected }} connectés)" + if (metOpen) "" else " ▸")
            }
        }
        if (metOpen) {
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(metFilter, { metFilter = it }, Modifier.weight(1f), label = { Text("Pseudo, logiciel, IP ou note") }, singleLine = true)
                    TextButton({ vm.clearMetClients() }) { Text("Vider") }
                }
            }
            val q = metFilter.trim().lowercase()
            val shown = met.filter { c ->
                q.isEmpty() || c.name.lowercase().contains(q) || (c.software ?: "").lowercase().contains(q) || c.host.contains(q) ||
                    (notes[c.key] ?: "").lowercase().contains(q)
            }
            if (shown.isEmpty()) item {
                Text(
                    if (met.isEmpty()) "Personne pour l'instant : chaque client qui se connecte à toi ou à qui tu te connectes apparaît ici (sources, envois, file d'attente), avec tes notes privées." else "Aucun client ne correspond.",
                    Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
                )
            }
            items(shown.take(MET_SHOWN), key = { "m" + it.key }) { c ->
                MetClientRow(vm, c, notes[c.key], onChat = { newChat = Friend(c.name.ifBlank { c.host }, c.host, c.port, userHash = c.key.takeIf { k -> k.length == 32 }) }, onNote = { noting = c })
            }
            if (shown.size > MET_SHOWN) item {
                Text("… et ${shown.size - MET_SHOWN} autres : affine la recherche.", Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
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
        ) { chatWith = null }
    }
    newChat?.let { f ->
        val existing = chats.firstOrNull { it.key == f.key || (it.host == f.host && it.port == f.port) }
        ChatDialog(
            f.name, existing?.messages.orEmpty(), onSend = { vm.sendMessage(f.host, f.port, f.name, it) }, onForget = null,
            conversation = existing, onCaptcha = existing?.let { e -> { a: String -> vm.answerCaptcha(e.key, a) } },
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
}

@Composable
private fun SectionTitle(t: String) =
    Text(t, Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp), fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)

private const val MET_SHOWN = 300

@Composable
private fun MetClientRow(vm: MainViewModel, c: fr.lillite.partage.ed2k.MetClient, note: String?, onChat: () -> Unit, onNote: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable { menu = !menu }.padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(
            (if (c.connected) "● " else "") + vm.flag(c.host) + c.name.ifBlank { "(sans pseudo)" },
            fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Text(
            listOfNotNull(c.software, "${c.host}:${c.port}", c.downloadFile?.let { "source de $it" }, "vu " + android.text.format.DateUtils.getRelativeTimeSpanString(c.lastSeen))
                .joinToString(" · "),
            style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        if (!note.isNullOrBlank()) Text("Note : $note", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
        if (menu) {
            if (c.key.length == 32) {
                val cr = vm.clientCredit(c.key)
                if (cr.uploaded > 0 || cr.downloaded > 0) Text(
                    "Tu lui as envoyé ${Format.size(cr.uploaded)}, reçu ${Format.size(cr.downloaded)} (toutes sessions)",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Row {
                TextButton(onChat) { Text("Message") }
                TextButton({ vm.askShared(c.host, c.port, c.name) }) { Text("Ses fichiers") }
                TextButton({ vm.addFriend(c.name.ifBlank { c.host }, c.host, c.port) }) { Text("Ami") }
                TextButton(onNote) { Text("Note") }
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
        title = { Text("Note sur $name", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                Text("Note privée : elle reste sur ton téléphone, personne d'autre ne la voit.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(text, { text = it.take(fr.lillite.partage.ed2k.MetClients.MAX_NOTE) }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text("Note") })
            }
        },
        confirmButton = { TextButton({ save(text); close() }) { Text("Enregistrer") } },
        dismissButton = {
            Row {
                if (current.isNotEmpty()) TextButton({ save(""); close() }) { Text("Effacer") }
                TextButton(close) { Text("Annuler") }
            }
        },
    )
}

@Composable
private fun FriendRow(vm: MainViewModel, f: Friend, onChat: () -> Unit, onCopy: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable { menu = !menu }.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(vm.flag(f.host) + f.name, fontWeight = FontWeight.Medium)
                Text(
                    "${f.host}:${f.port} · " + if (f.lastSeen > 0) "vu " + android.text.format.DateUtils.getRelativeTimeSpanString(f.lastSeen) else "jamais vu",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Text("Slot ami", style = MaterialTheme.typography.labelSmall)
            Switch(f.friendSlot, { vm.setFriendSlot(f.key, it) }, Modifier.padding(start = 4.dp))
        }
        if (menu) Row {
            TextButton(onChat) { Text("Message") }
            TextButton({ vm.askShared(f.host, f.port, f.name) }) { Text("Ses fichiers") }
            TextButton(onCopy) { Text("Lien") }
            TextButton({ vm.removeFriend(f.key) }) { Text("Retirer") }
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
        title = { Text("Ajouter un ami") },
        text = {
            Column {
                OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth(), label = { Text("IP:port ou lien ed2k://|friend|…") }, singleLine = true)
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text("Nom (facultatif)") }, singleLine = true)
                Text("Il faut que ton ami ait une ID haute pour que tu le joignes ; il te retrouve ensuite par ton empreinte d'utilisateur.", style = MaterialTheme.typography.bodySmall)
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
                    if (host.isNotBlank() && port != null && port in 1..65535) vm.addFriend(name, host, port) else vm.copyMessage("Écris IP:port ou colle un lien ami")
                }
                close()
            }, enabled = address.isNotBlank()) { Text("Ajouter") }
        },
        dismissButton = { TextButton(close) { Text("Annuler") } },
    )
}

@Composable
internal fun ChatDialog(
    name: String, messages: List<fr.lillite.partage.ed2k.ChatMessage>, onSend: (String) -> Unit, onForget: (() -> Unit)?,
    conversation: fr.lillite.partage.ed2k.Conversation? = null, onCaptcha: ((String) -> Unit)? = null, close: () -> Unit,
) {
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
                    if (messages.isEmpty()) Text("Aucun message.", style = MaterialTheme.typography.bodySmall)
                    messages.forEach { m ->
                        Text(
                            (if (m.incoming) "$name : " else "Toi : ") + m.text,
                            Modifier.fillMaxWidth().padding(vertical = 2.dp),
                            color = if (m.incoming) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                conversation?.captchaNote?.let { Text(it, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary) }
                if (picture != null && onCaptcha != null) {
                    Text("$name demande de recopier ces lettres avant de lire ton message :", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
                    androidx.compose.foundation.Image(
                        picture, "Lettres à recopier",
                        Modifier.padding(vertical = 4.dp).height(80.dp).background(androidx.compose.ui.graphics.Color.White),
                        filterQuality = androidx.compose.ui.graphics.FilterQuality.None,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(answer, { answer = it.take(8) }, Modifier.weight(1f), label = { Text("Lettres") }, singleLine = true)
                        TextButton({ onCaptcha(answer); answer = "" }, enabled = answer.isNotBlank()) { Text("Valider") }
                    }
                }
                OutlinedTextField(
                    text, { text = it.take(fr.lillite.partage.ed2k.Community.MAX_MESSAGE) }, Modifier.fillMaxWidth().padding(top = 8.dp),
                    label = { Text("Message") },
                )
            }
        },
        confirmButton = { TextButton({ onSend(text); text = "" }, enabled = text.isNotBlank()) { Text("Envoyer") } },
        dismissButton = {
            Row {
                if (onForget != null) TextButton(onForget) { Text("Effacer") }
                TextButton(close) { Text("Fermer") }
            }
        },
    )
}

@Composable
internal fun RemoteFilesDialog(vm: MainViewModel, b: RemoteFiles, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Fichiers de ${b.name}") },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                Text(if (b.state == RemoteFiles.State.DONE) "${b.files.size} fichier(s)" else b.state.label.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodySmall)
                b.files.forEach { f ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                            Text(f.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(Format.size(f.size), style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton({ vm.download(Links.ed2kLink(f.name, f.size, f.md4), f.name) }) { Text("Télécharger") }
                    }
                }
            }
        },
        confirmButton = { TextButton(close) { Text("Fermer") } },
    )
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
        Text("Retenu : " + m.reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row {
            TextButton(onReply) { Text("Répondre") }
            TextButton(onNotSpam) { Text("Pas un spam") }
            TextButton(onDelete) { Text("Effacer") }
        }
    }
    HorizontalDivider()
}
