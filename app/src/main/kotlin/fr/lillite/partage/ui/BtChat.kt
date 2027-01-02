package fr.lillite.partage.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.vuze.chat.MsgSyncRoom
import fr.lillite.partage.bittorrent.vuze.chat.VuzeChat
import fr.lillite.partage.bittorrent.vuze.i2p.VuzeI2pChat
import fr.lillite.partage.chat.BtChatFilter
import fr.lillite.partage.core.Journal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/**
 * LF-20 and LF-23: the « Chat » tab of a torrent's detail: the BiglyBT room of the torrent, or why
 * there is none (a private or I2P torrent never has one, nothing of it leaves).
 */
@Composable
fun BtChatTab(vm: MainViewModel, id: String) {
    var room by remember(id) { mutableStateOf<String?>(null) }
    var looked by remember(id) { mutableStateOf(false) }
    LaunchedEffect(id) {
        room = withContext(Dispatchers.IO) { vm.engines.chatRoomOf(id) }
        looked = true
    }
    val r = room
    when {
        r != null -> ChatRoomPane(vm, r)
        looked -> Text(stringResource(R.string.chat_bt_aucun_salon), Modifier.padding(16.dp).testTag("chat-bt-aucun"))
        else -> Unit
    }
}

/**
 * LF-20: one room: its messages (filtered), the nickname used in it, the line to write. [room] is a key
 * of the rooms joined: LF-19, one made by [VuzeI2pChat.anonymousRoom] is the room of BiglyBT's anonymous
 * network. [onNetwork], when given, shows the « Anonyme (I2P) » switch and is called with the other key.
 */
@Composable
fun ChatRoomPane(vm: MainViewModel, room: String, onNetwork: ((String) -> Unit)? = null) =
    fr.lillite.partage.security.MessagesPane { RoomMessages(vm, room, onNetwork) } // CF-78

@Composable
private fun RoomMessages(vm: MainViewModel, room: String, onNetwork: ((String) -> Unit)?) {
    val anonymous = VuzeI2pChat.isAnonymous(room)
    val name = VuzeI2pChat.nameOf(room)
    val engines = vm.engines
    val changes by engines.chatChanges.collectAsState()
    var lines by remember(room) { mutableStateOf(emptyList<VuzeChat.Line>()) }
    var why by remember(room) { mutableStateOf<String?>(null) }
    var info by remember(room) { mutableStateOf<VuzeChat.Room?>(null) }
    var blocked by remember(room) { mutableStateOf(emptySet<String>()) }
    var showHidden by rememberSaveable(room) { mutableStateOf(false) }
    var nick by rememberSaveable(room) { mutableStateOf("") }
    var text by rememberSaveable(room) { mutableStateOf("") }
    var refused by remember(room) { mutableStateOf<String?>(null) }
    var i2pReady by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    LaunchedEffect(room) { nick = withContext(Dispatchers.IO) { engines.chatStore.nick(room) } }
    WhileVisible(room, changes) {
        while (true) {
            withContext(Dispatchers.IO) {
                why = engines.chatWhy(room)
                if (why == null && engines.chatOf(room)?.isOpen(name) != true) engines.joinChat(room)
                lines = engines.chatOf(room)?.lines(name).orEmpty()
                info = engines.chatOf(room)?.rooms()?.firstOrNull { it.name == name }
                i2pReady = engines.chatAnonymousAvailable()
                blocked = engines.chatStore.blocked()
            }
            delay(CHAT_REFRESH_MS)
        }
    }
    val words = vm.settings.collectAsState().value.emule.spamWords
    val shown = BtChatFilter.apply(lines, blocked, words, showHidden)
    LaunchedEffect(shown.lines.size) { if (shown.lines.isNotEmpty()) list.scrollToItem(shown.lines.size - 1) }

    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp).testTag("chat-bt")) {
        Text(if (anonymous) stringResource(R.string.chat_i2p_nom, name) else name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
        val state = why ?: info?.let { stringResource(R.string.chat_bt_etat, it.live, it.nodes, it.messages) } ?: stringResource(R.string.chat_bt_starting)
        Text(state, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("chat-bt-etat"))
        Text(stringResource(if (anonymous) R.string.chat_i2p_anonyme else R.string.chat_bt_public), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("chat-bt-reseau"))
        if (onNetwork != null) AnonymousSwitch(anonymous, i2pReady || anonymous, Modifier.testTag("chat-i2p-salon")) { on -> onNetwork(if (on) VuzeI2pChat.anonymousRoom(name) else name) }
        if (shown.lines.isEmpty() && why == null) Text(stringResource(R.string.chat_bt_vide), Modifier.padding(vertical = 12.dp))
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list) {
            itemsByKey(shown.lines, key = { it.id }) { l ->
                ChatLine(vm, l, l.author in blocked) { action ->
                    scope.launch {
                        vm.saving {
                            when (action) {
                                LineAction.BLOCK -> engines.chatStore.block(l.author)

                                LineAction.UNBLOCK -> engines.chatStore.unblock(l.author)

                                LineAction.REPORT -> {
                                    // no report travels in BiglyBT's open rooms: the author is blocked here and the fact kept in the log
                                    engines.chatStore.block(l.author)
                                    Journal.i("BitTorrent", "Chat BiglyBT : message signalé dans ${Journal.hidden(room)}, auteur ${Journal.hidden(l.author)} bloqué")
                                }
                            }
                        }
                        blocked = withContext(Dispatchers.IO) { engines.chatStore.blocked() }
                    }
                }
            }
        }
        if (shown.hidden > 0 || showHidden) {
            TextButton({ showHidden = !showHidden }, Modifier.testTag("chat-bt-masques")) {
                Text(if (showHidden) stringResource(R.string.chat_bt_cacher) else pluralStringResource(R.plurals.chat_bt_masques, shown.hidden, shown.hidden))
            }
        }
        HorizontalDivider()
        OutlinedTextField(
            nick, { v ->
                nick = v.take(fr.lillite.partage.bittorrent.vuze.chat.ChatPayload.MAX_NICK)
                scope.launch { vm.saving { engines.chatStore.setNick(room, nick) } }
            },
            Modifier.fillMaxWidth().testTag("chat-bt-pseudo"), singleLine = true,
            label = { Text(stringResource(R.string.chat_bt_pseudo)) },
            supportingText = { Text(stringResource(R.string.chat_bt_pseudo_aide)) },
        )
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(text, { text = it }, Modifier.weight(1f).testTag("chat-bt-texte"), label = { Text(stringResource(R.string.chat_bt_ecrire)) })
            Button(
                {
                    val t = text.trim()
                    scope.launch {
                        val sent = withContext(Dispatchers.IO) { engines.chatOf(room)?.post(name, nick, t) }
                        refused = sentWords(vm, sent)
                        if (sent == MsgSyncRoom.Sent.SENT) {
                            text = ""
                            lines = withContext(Dispatchers.IO) { engines.chatOf(room)?.lines(name).orEmpty() }
                        }
                    }
                },
                Modifier.testTag("chat-bt-envoyer"), enabled = text.isNotBlank() && why == null && info?.writable != false,
            ) { Text(stringResource(R.string.chat_bt_envoyer)) }
        }
        refused?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("chat-bt-refus")) }
    }
}

private enum class LineAction { BLOCK, UNBLOCK, REPORT }

private fun sentWords(vm: MainViewModel, sent: MsgSyncRoom.Sent?): String? {
    val ctx = vm.getApplication<android.app.Application>()
    return when (sent) {
        MsgSyncRoom.Sent.SENT -> null
        MsgSyncRoom.Sent.FLOODING -> ctx.getString(R.string.chat_bt_trop_vite)
        MsgSyncRoom.Sent.TOO_LONG -> ctx.getString(R.string.chat_bt_trop_long)
        MsgSyncRoom.Sent.READ_ONLY -> ctx.getString(R.string.chat_bt_lecture_seule)
        null -> ctx.getString(R.string.chat_bt_starting)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatLine(vm: MainViewModel, l: VuzeChat.Line, blocked: Boolean, act: (LineAction) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val clip = LocalClipboardManager.current
    Box {
        Column(Modifier.fillMaxWidth().combinedClickable(onClick = {}, onLongClick = { menu = true }).padding(vertical = 4.dp).testTag("chat-bt-ligne")) {
            val who = l.nick.ifBlank { stringResource(R.string.chat_bt_anonyme, l.author.take(AUTHOR_SHOWN)) }
            val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(l.writtenAt))
            Text(
                if (l.mine) stringResource(R.string.chat_bt_moi, who, time) else "$who · $time",
                style = MaterialTheme.typography.labelMedium,
                color = if (blocked) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
            // links (magnet, ed2k, web) open only through a confirmation: the add screen or the real address first
            LinkedText(vm, l.text)
        }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem({ Text(stringResource(R.string.chat_bt_copier)) }, {
                clip.setText(AnnotatedString(l.text))
                menu = false
            })
            if (!l.mine) {
                if (blocked) {
                    DropdownMenuItem({ Text(stringResource(R.string.chat_bt_debloquer)) }, { act(LineAction.UNBLOCK).also { menu = false } })
                } else {
                    DropdownMenuItem({ Text(stringResource(R.string.chat_bt_bloquer)) }, { act(LineAction.BLOCK).also { menu = false } })
                    DropdownMenuItem({ Text(stringResource(R.string.chat_bt_signaler)) }, { act(LineAction.REPORT).also { menu = false } })
                }
            }
        }
    }
}

/**
 * LF-20: the page of the chat rooms (BitTorrent › Outils): the rooms joined, BiglyBT's general rooms
 * and the one of the phone's language, another by its name. A room opens below the list.
 */
@Composable
fun BtChatRoomsScreen(vm: MainViewModel) {
    val engines = vm.engines
    var joined by remember { mutableStateOf(emptyList<String>()) }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    var other by rememberSaveable { mutableStateOf("") }
    var why by remember { mutableStateOf<String?>(null) }
    // LF-19: rooms opened from this list go to BiglyBT's anonymous network while this is on
    var anonymous by rememberSaveable { mutableStateOf(false) }
    var i2pReady by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    WhileVisible {
        while (true) {
            withContext(Dispatchers.IO) {
                joined = engines.chatStore.rooms()
                // the state of the network the rooms open on: the anonymous one's while the switch is on
                why = if (anonymous) engines.chatWhy(VuzeI2pChat.anonymousRoom("")) else engines.chatWhy()
                i2pReady = engines.chatAnonymousAvailable()
            }
            delay(CHAT_REFRESH_MS)
        }
    }
    val current = open
    // OA-93: the gesture closes the room as its button does
    androidx.activity.compose.BackHandler(enabled = current != null) { open = null }
    if (current != null) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton({ open = null }, Modifier.testTag("chat-bt-retour")) { Text(stringResource(R.string.chat_bt_salons)) }
                TextButton({
                    scope.launch(Dispatchers.IO) { engines.leaveChat(current) }
                    open = null
                }, Modifier.testTag("chat-bt-quitter")) { Text(stringResource(R.string.chat_bt_quitter)) }
            }
            ChatRoomPane(vm, current) { other -> open = other }
        }
        return
    }
    // never the public room in place of an anonymous one: while I2P is down the room says why and waits
    fun roomKey(name: String) = if (anonymous) VuzeI2pChat.anonymousRoom(name) else name
    // the app's language as Compose sees it (follows a change of language without a restart)
    val language = VuzeChat.languageRoom(LocalConfiguration.current.locales[0])
    val suggested = (VuzeChat.GENERAL_ROOMS + language).filter { roomKey(it) !in joined }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp).testTag("chat-bt-salons")) {
        item {
            Text(stringResource(R.string.chat_bt_salons_aide), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
            why?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("chat-bt-salons-etat")) }
            AnonymousSwitch(anonymous, i2pReady || anonymous, Modifier.testTag("chat-i2p-interrupteur")) { anonymous = it }
        }
        if (joined.isNotEmpty()) item { Text(stringResource(R.string.chat_bt_rejoints), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp)) }
        items(joined, key = { "j$it" }) { r ->
            val label = if (VuzeI2pChat.isAnonymous(r)) stringResource(R.string.chat_i2p_nom, VuzeI2pChat.nameOf(r)) else r
            TextButton({ open = r }, Modifier.fillMaxWidth()) { Text(label, Modifier.fillMaxWidth()) }
        }
        item { Text(stringResource(R.string.chat_bt_generaux), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp)) }
        items(suggested, key = { "s$it" }) { r ->
            val label = if (anonymous) stringResource(R.string.chat_i2p_nom, r) else r
            TextButton({ open = roomKey(r) }, Modifier.fillMaxWidth()) { Text(label, Modifier.fillMaxWidth()) }
        }
        item {
            OutlinedTextField(other, { other = it }, Modifier.fillMaxWidth().padding(top = 8.dp).testTag("chat-bt-autre"), singleLine = true, label = { Text(stringResource(R.string.chat_bt_autre)) })
            Button({ open = roomKey(other.trim()) }, Modifier.padding(vertical = 6.dp), enabled = other.isNotBlank() && other.trim().toByteArray().size <= VuzeChat.MAX_NAME) {
                Text(stringResource(R.string.chat_bt_ouvrir))
            }
        }
    }
}

/**
 * LF-19: « Anonyme (I2P) »: off and greyed while I2P does not run on this phone, with what to do;
 * [enabled] stays true for an anonymous room, so that it can always be switched back to the public one.
 */
@Composable
private fun AnonymousSwitch(checked: Boolean, enabled: Boolean, modifier: Modifier, onChange: (Boolean) -> Unit) {
    Row(modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.chat_i2p_interrupteur), style = MaterialTheme.typography.bodyMedium)
            Text(
                stringResource(if (enabled) R.string.chat_i2p_interrupteur_aide else R.string.chat_i2p_indisponible),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked, onChange, Modifier.named(stringResource(R.string.chat_i2p_interrupteur)), enabled = enabled)
    }
}

private const val CHAT_REFRESH_MS = 2_500L
private const val AUTHOR_SHOWN = 6
