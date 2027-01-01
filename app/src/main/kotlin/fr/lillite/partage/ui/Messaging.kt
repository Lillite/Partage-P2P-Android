package fr.lillite.partage.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.TextOut
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.chat.Attachment
import fr.lillite.partage.core.chat.MessageState
import fr.lillite.partage.ed2k.ChatMessage
import fr.lillite.partage.ed2k.Community
import fr.lillite.partage.ed2k.Conversation
import fr.lillite.partage.i18n.appText
import java.text.DateFormat
import java.util.Date

/**
 * The messaging screen (lot M): every conversation and room, then one conversation as an
 * instant messenger: bubbles with the send time, the state of our messages (en attente,
 * envoyé, reçu, lu), attachments, quick answers, clickable links, search and export.
 * [key] "" shows the list; a key shows that conversation.
 */
@Composable
fun MessagesScreen(vm: MainViewModel, key: String) {
    Dialog(
        onDismissRequest = { vm.openChat(null) },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        // CF-78: in « Seulement pour les messages », the messages wait behind the lock
        fr.lillite.partage.security.LockGate(messages = true) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            // GE-2 / LF-9: measured inside the full-screen window, on both layouts so a phone never flips to
            // the wide one; the handle moves the border as for the torrents
            val layout = rememberListDetail()
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding().onSizeChanged { layout.measure(it.width) }) {
                val column = this
                if (layout.wide) {
                    // GE-2: on a wide screen the conversations stay on the left, the open one on the right
                    ListDetailLayout(
                        layout, paneOpen = true, onClosePane = { vm.openChat(if (key.isEmpty()) null else "") },
                        pane = {
                            Column(Modifier.fillMaxSize()) {
                                if (key.isEmpty()) {
                                    Text(appText(R.string.ge_messagerie_choisir), Modifier.padding(24.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                } else {
                                    // keyed: another conversation opens afresh, as on a phone
                                    androidx.compose.runtime.key(key) { ChatView(vm, key) }
                                }
                            }
                        },
                    ) { Column(Modifier.fillMaxSize()) { ConversationList(vm) } }
                } else {
                    // the conversation list comes back where it was left; a conversation opens afresh (KeptPages)
                    KeptPages(key, forget = { it.isNotEmpty() }) { shown ->
                        if (shown.isEmpty()) ConversationList(vm) else with(column) { ChatView(vm, shown) }
                    }
                }
            }
        }
        }
    }
}

@Composable
private fun Bar(title: String, subtitle: String? = null, back: () -> Unit, actions: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, appText(R.string.ui_messaging_retour)) }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        actions()
    }
    HorizontalDivider()
}

@Composable
private fun ConversationList(vm: MainViewModel) {
    BackHandler { vm.openChat(null) }
    val chats by vm.conversations.collectAsState()
    val settings by vm.settings.collectAsState()
    val friends by vm.friends.collectAsState()
    var query by rememberSaveable { mutableStateOf("") }
    var room by rememberSaveable { mutableStateOf("") }
    Bar(appText(R.string.ui_messaging_messagerie), appText(R.string.ui_messaging_non, chats.sumOf { it.unread }), back = { vm.openChat(null) })
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            OutlinedTextField(
                query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                label = { Text(appText(R.string.ui_messaging_chercher_tous_messages)) }, singleLine = true,
            )
        }
        if (query.trim().length >= 2) {
            val found = vm.searchMessages(query)
            if (found.isEmpty()) item { Note(appText(R.string.ui_messaging_aucun_message_contient, query.trim())) }
            itemsByKey(found, key = { "r" + it.first.key + it.second.time + it.second.id }) { (c, m) ->
                Column(Modifier.fillMaxWidth().clickable { vm.openChat(c.key) }.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(c.name + " · " + stamp(m.time), style = MaterialTheme.typography.labelMedium)
                    Text(m.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                HorizontalDivider()
            }
            return@LazyColumn
        }
        item { Title(appText(R.string.ui_messaging_salons_annuaire)) }
        item {
            if (!settings.emule.directoryEnabled) {
                Note(appText(R.string.ui_messaging_salons_reunissent_membres))
            } else Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(room, { room = it.take(24) }, Modifier.weight(1f), label = { Text(appText(R.string.ui_messaging_rejoindre_salon_films)) }, singleLine = true)
                TextButton({ vm.joinRoom(room); room = "" }, enabled = room.trim().length >= 2) { Text(appText(R.string.ui_messaging_rejoindre)) }
            }
        }
        val rooms = settings.emule.directoryRooms
        itemsByKey(rooms, key = { "salon$it" }) { r ->
            val c = chats.firstOrNull { it.key == Community.ROOM + r }
            ConversationRow(c?.copy(name = appText(R.string.ui_messaging_salon, r)) ?: Conversation(Community.ROOM + r, appText(R.string.ui_messaging_salon, r), "", 0, room = true), online = null) { vm.openChat(Community.ROOM + r) }
        }
        item { Title(appText(R.string.ui_messaging_conversations)) }
        val people = chats.filter { !it.room }
        if (people.isEmpty()) item { Note(appText(R.string.ui_messaging_aucune_conversation_ecris)) }
        itemsByKey(people, key = { "c" + it.key }) { c ->
            val f = friends.firstOrNull { it.userHash == c.key || (it.host == c.host && it.port == c.port) }
            ConversationRow(if (f != null) c.copy(name = f.shown) else c, online = f?.online(System.currentTimeMillis())) { vm.openChat(c.key) }
        }
    }
}

@Composable
private fun ConversationRow(c: Conversation, online: Boolean?, open: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = open).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (online != null) Box(Modifier.padding(end = 8.dp).size(10.dp).background(if (online) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, CircleShape))
        Column(Modifier.weight(1f)) {
            Text(c.name, fontWeight = if (c.unread > 0) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            c.messages.lastOrNull()?.let { m ->
                val body = m.text.ifEmpty { m.attachments.joinToString { appText(R.string.ui_messaging_piece_jointe) + it.name } }
                Text(
                    (if (m.incoming) (if (c.room) appText(R.string.em_libelle_valeur, m.from, "") else "") else appText(R.string.ui_messaging_toi)) + body + if (!m.incoming) " · " + m.state.label else "",
                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            c.messages.lastOrNull()?.let { Text(stamp(it.time), style = MaterialTheme.typography.labelSmall) }
            if (c.unread > 0) Box(Modifier.padding(top = 2.dp).background(MaterialTheme.colorScheme.primary, CircleShape).padding(horizontal = 7.dp, vertical = 1.dp)) {
                Text(c.unread.toString(), color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
    HorizontalDivider()
}

@Composable
private fun ColumnScope.ChatView(vm: MainViewModel, key: String) {
    val ctx = LocalContext.current
    val chats by vm.conversations.collectAsState()
    val friends by vm.friends.collectAsState()
    val blocked by vm.blocked.collectAsState()
    val settings by vm.settings.collectAsState()
    val isRoom = key.startsWith(Community.ROOM)
    val roomName = key.removePrefix(Community.ROOM)
    val c = chats.firstOrNull { it.key == key }
        ?: if (isRoom) Conversation(key, appText(R.string.ui_messaging_salon, roomName), "", 0, partage = true, room = true) else null
    BackHandler { vm.openChat("") }
    if (c == null) {
        Bar(appText(R.string.ui_messaging_conversation), back = { vm.openChat("") })
        Note(appText(R.string.ui_messaging_cette_conversation_existe))
        return
    }
    val friend = friends.firstOrNull { it.userHash == c.key || (it.host == c.host && it.port == c.port) }
    LaunchedEffect(c.key, c.messages.size) { if (c.unread > 0) vm.markRead(c.key) }
    var menu by remember { mutableStateOf(false) }
    var confirmSpam by remember { mutableStateOf(false) }
    val subtitle = when {
        isRoom -> appText(R.string.ui_messaging_membres_annuaire_ont)
        friend != null -> (if (friend.online(System.currentTimeMillis())) appText(R.string.ui_messaging_ligne) else appText(R.string.ui_messaging_hors_ligne)) +
            if (c.partage) appText(R.string.ui_messaging_partage) else appText(R.string.ui_messaging_emule)
        c.partage -> appText(R.string.ui_messaging_partage_accuses_reception)
        else -> appText(R.string.ui_messaging_client_emule_accuse)
    }
    Bar(friend?.shown ?: c.name, subtitle, back = { vm.openChat("") }) {
        Box {
            IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, appText(R.string.ui_messaging_plus)) }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text(appText(R.string.ui_messaging_exporter_conversation)) }, {
                    menu = false
                    TextOut.share(ctx, appText(R.string.ui_messaging_exporter), vm.exportConversation(c.key))
                })
                if (!isRoom) {
                    if (c.key in blocked) DropdownMenuItem({ Text(appText(R.string.ui_messaging_debloquer)) }, { menu = false; vm.unblock(c.key) })
                    else DropdownMenuItem({ Text(appText(R.string.ui_messaging_bloquer)) }, { menu = false; vm.block(c.key) })
                    DropdownMenuItem({ Text(appText(R.string.ui_messaging_spam)) }, { menu = false; confirmSpam = true })
                    if (friend == null) DropdownMenuItem({ Text(appText(R.string.ui_messaging_ajouter_ami)) }, { menu = false; vm.addFriend(c.name, c.host, c.port) })
                    DropdownMenuItem({ Text(appText(R.string.ui_messaging_ses_fichiers)) }, { menu = false; vm.askShared(c.host, c.port, c.name, c.key) })
                } else DropdownMenuItem({ Text(appText(R.string.ui_messaging_quitter_salon)) }, { menu = false; vm.leaveRoom(roomName); vm.openChat("") })
                DropdownMenuItem({ Text(appText(R.string.ui_messaging_effacer_conversation)) }, { menu = false; vm.forgetConversation(c.key); vm.openChat("") })
            }
        }
    }
    if (c.key in blocked) Note(appText(R.string.ui_messaging_bloque_contact_ses))
    val list = rememberLazyListState()
    LaunchedEffect(c.messages.size) { if (c.messages.isNotEmpty()) list.scrollToItem(c.messages.size - 1) }
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list) {
        if (c.messages.isEmpty()) item { Note(if (isRoom) appText(R.string.ui_messaging_personne_encore_ecrit) else appText(R.string.ui_messaging_aucun_message_ecris)) }
        itemsByKey(c.messages, key = { "m" + it.time + it.id + it.incoming }) { m -> Bubble(vm, c, m) }
        item { Spacer(Modifier.height(8.dp)) }
    }
    CaptchaBox(vm, c)
    Composer(vm, c, settings.emule.quickReplies)
    if (confirmSpam) AlertDialog(
        onDismissRequest = { confirmSpam = false },
        title = { Text(appText(R.string.ui_messaging_spam2)) },
        text = { Text(appText(R.string.ui_messaging_ses_messages_vont)) },
        confirmButton = { TextButton({ confirmSpam = false; vm.markSpam(c.key); vm.openChat("") }) { Text(appText(R.string.ui_messaging_oui_spam)) } },
        dismissButton = { TextButton({ confirmSpam = false }) { Text(appText(R.string.ui_searchextras_annuler)) } },
    )
}

@Composable
private fun Bubble(vm: MainViewModel, c: Conversation, m: ChatMessage) {
    val mine = !m.incoming
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 3.dp), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
        Column(
            Modifier.widthIn(max = 320.dp)
                .background(if (mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(14.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            if (c.room && m.incoming && m.from.isNotBlank()) Text(m.from, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            if (m.text.isNotEmpty()) LinkedText(vm, m.text)
            m.attachments.forEach { a -> AttachmentRow(vm, c, a, mine) }
            Row(Modifier.align(Alignment.End).padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                // the send time: the sender's clock for another Partage P2P, else when it arrived
                Text(stamp(if (m.incoming) m.sentAt else m.time), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (mine) {
                    Text(
                        " · " + m.state.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = when (m.state) {
                            MessageState.READ -> MaterialTheme.colorScheme.primary
                            MessageState.FAILED -> MaterialTheme.colorScheme.error
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                    if (m.state == MessageState.FAILED || m.state == MessageState.QUEUED) {
                        Text(
                            if (m.state == MessageState.FAILED) appText(R.string.ui_messaging_renvoyer) else appText(R.string.ui_messaging_reessayer),
                            Modifier.clickable { vm.resend(c.key, m.id) }, style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

/** A message with its links made clickable: ed2k and magnet links open the add screen (CF-9). */
@Composable
internal fun LinkedText(vm: MainViewModel, text: String) {
    val ctx = LocalContext.current
    val links = remember(text) { LINKS.findAll(text).toList() }
    if (links.isEmpty()) { Text(text); return }
    val styles = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline))
    val annotated: AnnotatedString = buildAnnotatedString {
        var at = 0
        links.forEach { l ->
            append(text.substring(at, l.range.first))
            val target = l.value.trimEnd('.', ',', ')', ';', '!', '?')
            withLink(LinkAnnotation.Clickable(target, styles) { openLink(vm, ctx, target) }) { append(target) }
            at = l.range.first + target.length
        }
        append(text.substring(at))
    }
    Text(annotated)
}

private fun openLink(vm: MainViewModel, ctx: android.content.Context, link: String) {
    val lower = link.lowercase()
    when {
        lower.startsWith("magnet:") -> vm.openAddLink(link)
        lower.startsWith("ed2k://") -> {
            val p = fr.lillite.partage.core.Links.parse(link)
            val label = when (p) {
                is fr.lillite.partage.core.ParsedLink.Ed2kFile -> p.name + " (" + Format.size(p.size) + ")" + risk(p.name)
                is fr.lillite.partage.core.ParsedLink.Ed2kFriend -> appText(R.string.ui_messaging_ami) + p.name
                is fr.lillite.partage.core.ParsedLink.Ed2kServer -> appText(R.string.ui_messaging_serveur, p.host, p.port)
                else -> null
            }
            if (label == null) vm.copyMessage(appText(R.string.ui_messaging_lien_illisible)) else vm.propose(MainViewModel.Pending.Link(link, label))
        }
        else -> {
            // a web link: its real address is shown before anything opens
            val host = runCatching { (if (lower.startsWith("http")) link else "https://$link").toUri().host }.getOrNull() ?: link
            vm.confirmWebLink(if (lower.startsWith("http")) link else "https://$link", host)
        }
    }
}

/** Files that are often traps when a stranger sends them. */
private fun risk(name: String): String {
    val ext = name.substringAfterLast('.', "").lowercase()
    val double = Regex("\\.(avi|mkv|mp4|mp3|jpg|pdf|doc)\\.(exe|scr|bat|cmd|com|pif|vbs|js|apk)$", RegexOption.IGNORE_CASE).containsMatchIn(name)
    return when {
        double -> appText(R.string.ui_messaging_attention_double_extension)
        ext in setOf("exe", "scr", "bat", "cmd", "com", "pif", "vbs", "js", "apk", "lnk", "msi") -> appText(R.string.ui_messaging_attention_programme_ouvrir, ext)
        else -> ""
    }
}

@Composable
private fun AttachmentRow(vm: MainViewModel, c: Conversation, a: Attachment, mine: Boolean) {
    val progress = vm.attachmentProgress(a)
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp).background(MaterialTheme.colorScheme.surface, RoundedCornerShape(10.dp)).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.AttachFile, null, Modifier.size(18.dp))
        Column(Modifier.weight(1f).padding(horizontal = 6.dp)) {
            Text(a.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            Text(
                Format.size(a.size) + when {
                    progress == 100 -> ""
                    progress != null -> " · " + appText(R.string.bt_pourcent, progress)
                    mine -> ""
                    else -> appText(R.string.ui_messaging_encore_recu)
                } + risk(a.name),
                style = MaterialTheme.typography.labelSmall,
            )
        }
        when {
            progress == 100 || mine -> TextButton({ vm.openAttachment(a) }) { Text(appText(R.string.ui_messaging_ouvrir)) }
            progress == null -> TextButton({ vm.downloadAttachment(c, a) }) { Text(appText(R.string.ui_searchextras_telecharger)) }
        }
    }
}

@Composable
private fun CaptchaBox(vm: MainViewModel, c: Conversation) {
    val captcha = c.captcha
    c.captchaNote?.let { Text(it, Modifier.padding(horizontal = 12.dp, vertical = 2.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary) }
    if (captcha == null) return
    val picture = remember(captcha) { runCatching { android.graphics.BitmapFactory.decodeByteArray(captcha, 0, captcha.size)?.asImageBitmap() }.getOrNull() } ?: return
    var answer by rememberSaveable { mutableStateOf("") }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.foundation.Image(
            picture, appText(R.string.ui_messaging_lettres_recopier),
            Modifier.height(56.dp).background(androidx.compose.ui.graphics.Color.White),
            filterQuality = androidx.compose.ui.graphics.FilterQuality.None,
        )
        OutlinedTextField(answer, { answer = it.take(8) }, Modifier.weight(1f).padding(horizontal = 6.dp), label = { Text(appText(R.string.ui_messaging_lettres)) }, singleLine = true)
        TextButton({ vm.answerCaptcha(c.key, answer); answer = "" }, enabled = answer.isNotBlank()) { Text(appText(R.string.ui_messaging_valider)) }
    }
}

@Composable
private fun Composer(vm: MainViewModel, c: Conversation, quick: List<String>) {
    var text by rememberSaveable(c.key) { mutableStateOf("") }
    var files by remember(c.key) { mutableStateOf<List<Uri>>(emptyList()) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { l -> if (l.isNotEmpty()) files = (files + l).distinct().take(Attachment.MAX_PER_MESSAGE) }
    val roomName = c.key.removePrefix(Community.ROOM)
    val max = if (c.partage || c.room) fr.lillite.partage.core.chat.ChatCodec.MAX_TEXT_BYTES else Community.MAX_MESSAGE
    fun send(t: String) {
        val body = t.trim()
        if (body.isEmpty() && files.isEmpty()) return
        when {
            files.isNotEmpty() -> vm.sendWithFiles(c.host, c.port, c.name, body, files, if (c.room) roomName else null, c.key.takeUnless { c.room })
            c.room -> vm.sendToRoom(roomName, body)
            else -> vm.sendMessage(c.host, c.port, c.name, body, c.key)
        }
        text = ""; files = emptyList()
    }
    HorizontalDivider()
    if (quick.isNotEmpty()) LazyRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(quick) { q -> AssistChip({ send(q) }, { Text(q) }) }
    }
    if (files.isNotEmpty()) LazyRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(files) { u ->
            AssistChip(
                { files = files - u }, { Text(u.lastPathSegment?.substringAfterLast('/')?.take(24) ?: appText(R.string.ui_messaging_fichier)) },
                trailingIcon = { Icon(Icons.Default.Close, appText(R.string.ui_searchextras_retirer), Modifier.size(16.dp)) },
            )
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton({ pick.launch(arrayOf("*/*")) }) { Icon(Icons.Default.AttachFile, appText(R.string.ui_messaging_joindre_fichiers)) }
        OutlinedTextField(text, { text = it.take(max) }, Modifier.weight(1f), placeholder = { Text(appText(R.string.ui_messaging_message)) }, maxLines = 5)
        IconButton({ send(text) }, enabled = text.isNotBlank() || files.isNotEmpty()) { Icon(Icons.AutoMirrored.Filled.Send, appText(R.string.ui_messaging_envoyer)) }
    }
}

/** Files shared to the app from another one (CF-26): pick who gets them. */
@Composable
fun ShareToFriendDialog(vm: MainViewModel, uris: List<Uri>) {
    val friends by vm.friends.collectAsState()
    val chats by vm.conversations.collectAsState()
    var text by rememberSaveable { mutableStateOf("") }
    val names by androidx.compose.runtime.produceState(emptyList<String>(), uris) { value = vm.sharedNames(uris) }
    // CF-78: the friends and the conversations wait behind the messages' lock too
    val lockedNow by fr.lillite.partage.security.LockState.locked.collectAsState()
    if (lockedNow && fr.lillite.partage.core.security.AppLock.covers(fr.lillite.partage.security.LocalLockMode.current, messagesScreen = true)) {
        fr.lillite.partage.security.MessagesLockedDialog(vm::cancelShare)
        return
    }
    val targets = (friends.map { Triple(it.shown, it.host, it.port) } + chats.filter { !it.room }.map { Triple(it.name, it.host, it.port) })
        .distinctBy { it.second to it.third }
    AlertDialog(
        onDismissRequest = { vm.cancelShare() },
        title = { Text(appText(R.string.ui_messaging_envoyer_fichier, uris.size)) },
        text = {
            Column {
                // which files, before choosing who gets them; a long list scrolls
                LazyColumn(Modifier.heightIn(max = 96.dp).testTag("noms-a-envoyer")) { items(names) { Text(it, style = MaterialTheme.typography.bodyMedium) } }
                OutlinedTextField(text, { text = it.take(Community.MAX_MESSAGE) }, Modifier.fillMaxWidth(), label = { Text(appText(R.string.ui_messaging_message_facultatif)) })
                if (targets.isEmpty()) Note(appText(R.string.ui_messaging_aucun_ami_conversation))
                LazyColumn(Modifier.height(320.dp)) {
                    itemsByKey(targets, key = { it.second + ":" + it.third }) { (name, host, port) ->
                        Text(
                            name, Modifier.fillMaxWidth().clickable {
                                vm.sendWithFiles(host, port, name, text, uris)
                                vm.cancelShare()
                                vm.copyMessage(appText(R.string.ui_messaging_envoi_fichier_partage, name))
                            }.padding(vertical = 10.dp),
                        )
                        HorizontalDivider()
                    }
                }
                Text(
                    appText(R.string.ui_messaging_fichier_partage_cette),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = { TextButton({ vm.cancelShare() }) { Text(appText(R.string.ui_searchextras_annuler)) } },
        // CT-6: the same files can become a torrent instead
        dismissButton = { TextButton({ vm.createFromShared(uris) }) { Text(fr.lillite.partage.CreateTorrentWindow.Entry.SHARE_SHEET.shownLabel) } },
    )
}

/** AF-25: « Affichage par défaut » asked by something else than the icon: nothing changes before « Remettre ». */
@Composable
fun DefaultDisplayDialog(vm: MainViewModel) {
    AlertDialog(
        onDismissRequest = vm::keepDisplay,
        title = { Text(appText(R.string.raccourci_affichage_long)) },
        text = { Text(appText(R.string.affichage_defaut_question)) },
        confirmButton = { TextButton(vm::defaultDisplay) { Text(appText(R.string.affichage_defaut_remettre)) } },
        dismissButton = { TextButton(vm::keepDisplay) { Text(appText(R.string.ui_searchextras_annuler)) } },
    )
}

@Composable
private fun Title(t: String) =
    Text(t, Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp).semantics { heading() }, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)

@Composable
private fun Note(t: String) = Text(t, Modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = MaterialTheme.typography.bodySmall)

private fun stamp(t: Long): String {
    val today = android.text.format.DateUtils.isToday(t)
    return if (today) DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(t)) else DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(t))
}

private val LINKS = Regex("(?i)(magnet:\\?[^\\s]+|ed2k://\\|[^\\s]+|https?://[^\\s]+|www\\.[^\\s]+)")
