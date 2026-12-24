@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.notify.NotifySecrets
import fr.lillite.partage.notify.RemoteNotify
import fr.lillite.partage.search.notify.NotifyKind
import fr.lillite.partage.search.notify.TelegramBot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val REMOTE_NOTIFY_PAGE = "remote-notify"

/**
 * Réglages › Notifications à distance (LE-46..LE-51): what is told, Telegram (bot, conversation,
 * commands) and e-mail (account, application password). Everything off until set up; the token
 * and the password are sealed by the Keystore and never shown again once saved.
 */
@Composable
fun RemoteNotifyScreen(vm: MainViewModel) {
    // the sealed file is opened by the Keystore: never on the main thread
    val store by produceState<NotifySecrets?>(null) { value = withContext(Dispatchers.IO) { RemoteNotify.secrets } }
    store?.let { RemoteNotifyPage(vm, it) } ?: WSmall(stringResource(R.string.webui_chargement), "rn-chargement")
}

@Composable
private fun RemoteNotifyPage(vm: MainViewModel, store: NotifySecrets) {
    var message by remember { mutableStateOf<String?>(null) }
    var broken by remember { mutableStateOf(false) }
    LaunchedEffect(store) { broken = withContext(Dispatchers.IO) { store.unreadable() } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag(REMOTE_NOTIFY_PAGE)) {
        WSmall(stringResource(R.string.rn_intro))
        if (broken) {
            WSmall(stringResource(R.string.rn_illisible), "rn-illisible")
            Forget(R.string.rn_effacer_illisibles, "rn-effacer-illisibles", { message = it }, then = { broken = false }) { store.reset() }
        }
        WHeading(stringResource(R.string.rn_section_evenements))
        Kinds(vm)
        WHeading(stringResource(R.string.rn_section_telegram))
        TelegramPart(vm, store) { message = it }
        WHeading(stringResource(R.string.rn_section_mail))
        MailPart(vm, store) { message = it }
    }
    message?.let { m ->
        AlertDialog(onDismissRequest = { message = null }, text = { Text(m) }, confirmButton = { TextButton({ message = null }) { Text(stringResource(R.string.webui_fermer)) } })
    }
}

@Composable
private fun Kinds(vm: MainViewModel) {
    val s by vm.settings.collectAsState()
    val labels = mapOf(
        NotifyKind.ADDED to R.string.rn_ajoute, NotifyKind.FINISHED to R.string.rn_termine, NotifyKind.ERROR to R.string.rn_erreur,
        NotifyKind.TRACKER_DOWN to R.string.rn_tracker, NotifyKind.DISK_LOW to R.string.rn_disque, NotifyKind.WEB_LOGIN to R.string.rn_connexion,
        NotifyKind.VPN_CUT to R.string.rn_vpn, NotifyKind.UPDATE to R.string.rn_maj,
    )
    NotifyKind.entries.forEach { k ->
        val on = k.key in s.remoteNotifyKinds
        val change = { v: Boolean -> vm.update { it.copy(remoteNotifyKinds = if (v) it.remoteNotifyKinds + k.key else it.remoteNotifyKinds - k.key) } }
        // the whole line is the target (TalkBack reads it once, a tap anywhere toggles it)
        Row(
            Modifier.fillMaxWidth().toggleable(on, role = Role.Checkbox, onValueChange = change).padding(horizontal = 8.dp).testTag("rn-sorte-${k.key}"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(on, null)
            Text(stringResource(labels.getValue(k)))
        }
    }
    WSmall(stringResource(R.string.rn_regroupe))
    WToggle(stringResource(R.string.rn_noms), stringResource(R.string.rn_noms_resume), s.remoteNotifyNames, "rn-noms") { v -> vm.update { it.copy(remoteNotifyNames = v) } }
}

@Composable
private fun TelegramPart(vm: MainViewModel, store: NotifySecrets, say: (String) -> Unit) {
    val s by vm.settings.collectAsState()
    val secrets by store.state.collectAsState()
    val scope = rememberCoroutineScope()
    val uri = LocalUriHandler.current
    var token by remember { mutableStateOf("") }
    var chats by remember { mutableStateOf<List<TelegramBot.Update>?>(null) }
    var busy by remember { mutableStateOf(false) }
    val saved = TelegramBot.TOKEN.matches(secrets.telegramToken)
    WToggle(stringResource(R.string.rn_telegram), stringResource(R.string.rn_telegram_resume), s.telegramOn, "rn-telegram") { v -> vm.update { it.copy(telegramOn = v) } }
    WSmall(stringResource(R.string.rn_telegram_aide))
    Row(Modifier.padding(horizontal = 8.dp)) {
        TextButton({ uri.openUri("https://core.telegram.org/bots") }) { Text(stringResource(R.string.rn_lien_bot)) }
        TextButton({ uri.openUri("https://core.telegram.org/bots/tutorial") }) { Text(stringResource(R.string.rn_lien_tuto)) }
    }
    OutlinedTextField(
        token, { token = it.trim() }, Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("rn-jeton"),
        label = { Text(stringResource(R.string.rn_jeton)) }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
        supportingText = if (saved) {
            { Text(stringResource(R.string.rn_jeton_garde)) }
        } else {
            null
        },
        isError = token.isNotEmpty() && !TelegramBot.TOKEN.matches(token),
    )
    val ok = stringResource(R.string.rn_enregistre)
    val noChat = stringResource(R.string.rn_aucune_conversation)
    Row(Modifier.padding(horizontal = 8.dp)) {
        TextButton(
            {
                val t = token
                busy = true
                scope.launch {
                    // checked first: a wrong token never replaces the good one already saved
                    val r = withContext(Dispatchers.IO) {
                        runCatching { TelegramBot(t).me().also { store.save(telegramToken = t) } }
                    }
                    busy = false
                    if (r.isSuccess && token == t) token = ""
                    say(r.fold({ "$ok (@$it)" }, { it.message ?: it.javaClass.simpleName }))
                }
            },
            Modifier.testTag("rn-jeton-enregistrer"),
            enabled = TelegramBot.TOKEN.matches(token) && !busy,
        ) { Text(stringResource(R.string.rn_verifier_jeton)) }
        TextButton(
            {
                busy = true
                scope.launch {
                    // the bot's own long call pauses meanwhile: Telegram serves one reader at a time
                    RemoteNotify.finding.value = true
                    val r = try {
                        withContext(Dispatchers.IO) { runCatching { requireNotNull(RemoteNotify.bot()).chats() } }
                    } finally {
                        RemoteNotify.finding.value = false
                    }
                    busy = false
                    r.onSuccess { if (it.isEmpty()) say(noChat) else chats = it }.onFailure { say(it.message ?: it.javaClass.simpleName) }
                }
            },
            Modifier.testTag("rn-trouver"),
            enabled = saved && !busy,
        ) { Text(stringResource(R.string.rn_trouver)) }
    }
    if (saved) {
        Forget(R.string.rn_oublier_jeton, "rn-oublier-jeton", say, then = { vm.update { it.copy(telegramChat = 0L) } }) {
            store.save(telegramToken = "")
        }
    }
    WSmall(
        if (s.telegramChat == 0L) stringResource(R.string.rn_conversation_aucune) else stringResource(R.string.rn_conversation, s.telegramChat.toString()),
        "rn-conversation",
    )
    chats?.let { list ->
        AlertDialog(
            onDismissRequest = { chats = null },
            title = { Text(stringResource(R.string.rn_choisir)) },
            text = {
                Column {
                    list.forEach { c ->
                        TextButton({
                            vm.update { it.copy(telegramChat = c.chat) }
                            chats = null
                        }) { Text("${c.chatTitle.ifEmpty { c.from }} (${c.chat}) : « ${c.text.take(40)} »") }
                    }
                }
            },
            confirmButton = { TextButton({ chats = null }) { Text(stringResource(R.string.rn_annuler)) } },
        )
    }
    TestButton(enabled = saved && s.telegramChat != 0L, tag = "rn-telegram-essai", say = say) { RemoteNotify.testTelegram(s.telegramChat) }
    WToggle(stringResource(R.string.rn_commandes), stringResource(R.string.rn_commandes_resume), s.telegramCommands, "rn-commandes") { v -> vm.update { it.copy(telegramCommands = v) } }
}

/** LE-49: a few well-known providers; their pages were checked when this was written. */
private data class Provider(val name: String, val host: String, val port: Int, val tls: Boolean, val help: String?, val note: Int?)

private val PROVIDERS = listOf(
    Provider("Gmail", "smtp.gmail.com", 587, false, "https://support.google.com/accounts/answer/185833", null),
    Provider("iCloud", "smtp.mail.me.com", 587, false, "https://support.apple.com/102654", null),
    Provider("Yahoo", "smtp.mail.yahoo.com", 465, true, "https://help.yahoo.com/kb/SLN15241.html", null),
    Provider("Fastmail", "smtp.fastmail.com", 465, true, "https://www.fastmail.com/help/articles/360058752854/", null),
    Provider("Free", "smtp.free.fr", 587, false, "https://assistance.free.fr/articles/609", R.string.rn_free_note),
    Provider("Outlook.com", "smtp-mail.outlook.com", 587, false, "https://support.microsoft.com/office/pop-imap-and-smtp-settings-8361e398-8af4-4e97-b147-6c6c4ac95353", R.string.rn_outlook_note),
)

@Composable
private fun MailPart(vm: MainViewModel, store: NotifySecrets, say: (String) -> Unit) {
    val s by vm.settings.collectAsState()
    val secrets by store.state.collectAsState()
    val scope = rememberCoroutineScope()
    val uri = LocalUriHandler.current
    var password by remember { mutableStateOf("") }
    var port by remember(s.smtpPort) { mutableStateOf(s.smtpPort.toString()) }
    var picked by remember { mutableStateOf(PROVIDERS.firstOrNull { it.host == s.smtpHost }) }
    WToggle(stringResource(R.string.rn_mail), stringResource(R.string.rn_mail_resume), s.mailOn, "rn-mail") { v -> vm.update { it.copy(mailOn = v) } }
    FlowRow(Modifier.padding(horizontal = 16.dp)) {
        PROVIDERS.forEach { p ->
            FilterChip(picked == p, {
                picked = p
                vm.update { it.copy(smtpHost = p.host, smtpPort = p.port, smtpTls = p.tls) }
            }, { Text(p.name) }, Modifier.padding(end = 4.dp).testTag("rn-fournisseur-${p.name}"))
        }
    }
    picked?.let { p ->
        p.note?.let { WSmall(stringResource(it)) }
        p.help?.let { h -> TextButton({ uri.openUri(h) }, Modifier.padding(horizontal = 8.dp)) { Text(stringResource(R.string.rn_mdp_appli_lien, p.name)) } }
    }
    MailField(s.smtpHost, R.string.rn_serveur, "rn-serveur") { v -> vm.update { it.copy(smtpHost = v.trim()) } }
    Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            port,
            { v ->
                port = v.filter(Char::isDigit).take(5)
                port.toIntOrNull()?.takeIf { it in 1..MAX_PORT }?.let { p -> vm.update { it.copy(smtpPort = p) } }
            },
            Modifier.weight(0.4f).testTag("rn-port"), label = { Text(stringResource(R.string.rn_port)) }, singleLine = true,
            isError = port.toIntOrNull() !in 1..MAX_PORT,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        FilterChip(!s.smtpTls, { vm.update { it.copy(smtpTls = false) } }, { Text("STARTTLS") }, Modifier.padding(start = 8.dp))
        FilterChip(s.smtpTls, { vm.update { it.copy(smtpTls = true) } }, { Text("TLS") }, Modifier.padding(start = 4.dp))
    }
    MailField(s.smtpUser, R.string.rn_identifiant, "rn-identifiant") { v -> vm.update { it.copy(smtpUser = v.trim()) } }
    OutlinedTextField(
        password, { password = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("rn-mdp"),
        label = { Text(stringResource(R.string.rn_mdp_appli)) }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
        supportingText = { Text(stringResource(if (secrets.smtpPassword.isNotEmpty()) R.string.rn_mdp_garde else R.string.rn_mdp_aide)) },
    )
    // « Nom <adresse> » is allowed: not trimmed while typed (it is when sent)
    MailField(s.mailFrom, R.string.rn_expediteur, "rn-de") { v -> vm.update { it.copy(mailFrom = v) } }
    MailField(s.mailTo, R.string.rn_destinataire, "rn-a") { v -> vm.update { it.copy(mailTo = v) } }
    val ok = stringResource(R.string.rn_enregistre)
    TextButton(
        {
            val p = password
            scope.launch {
                val r = withContext(Dispatchers.IO) { runCatching { store.save(smtpPassword = p) } }
                if (r.isSuccess && password == p) password = ""
                say(r.fold({ ok }, { it.message ?: it.javaClass.simpleName }))
            }
        },
        Modifier.padding(horizontal = 8.dp).testTag("rn-mdp-enregistrer"),
        enabled = password.isNotEmpty(),
    ) { Text(stringResource(R.string.rn_enregistrer_mdp)) }
    if (secrets.smtpPassword.isNotEmpty()) Forget(R.string.rn_oublier_mdp, "rn-oublier-mdp", say) { store.save(smtpPassword = "") }
    TestButton(enabled = secrets.smtpPassword.isNotEmpty() && s.smtpHost.isNotBlank() && s.mailTo.isNotBlank(), tag = "rn-mail-essai", say = say) { RemoteNotify.testMail(s) }
}

/** « Oublier… »: the sealed secret erased (off the main thread), after a confirmation. */
@Composable
private fun Forget(label: Int, tag: String, say: (String) -> Unit, then: () -> Unit = {}, forget: () -> Unit) {
    val scope = rememberCoroutineScope()
    var asking by remember { mutableStateOf(false) }
    val done = stringResource(R.string.rn_oublie)
    TextButton({ asking = true }, Modifier.padding(horizontal = 8.dp).testTag(tag)) { Text(stringResource(label)) }
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            text = { Text(stringResource(R.string.rn_oublier_question)) },
            confirmButton = {
                TextButton({
                    asking = false
                    scope.launch {
                        val r = withContext(Dispatchers.IO) { runCatching(forget) }
                        // the settings are changed back here, on the main thread, like every other change of the page
                        if (r.isSuccess) then()
                        say(r.fold({ done }, { it.message ?: it.javaClass.simpleName }))
                    }
                }, Modifier.testTag("$tag-oui")) { Text(stringResource(label)) }
            },
            dismissButton = { TextButton({ asking = false }) { Text(stringResource(R.string.rn_annuler)) } },
        )
    }
}

private const val MAX_PORT = 65_535

@Composable
private fun MailField(value: String, label: Int, tag: String, onChange: (String) -> Unit) {
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag(tag), label = { Text(stringResource(label)) }, singleLine = true)
}

/** « Message d'essai »: sent at once (not gathered), its error said as it is. */
@Composable
private fun TestButton(enabled: Boolean, tag: String, say: (String) -> Unit, send: suspend () -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    val sent = stringResource(R.string.rn_essai_envoye)
    TextButton(
        {
            busy = true
            scope.launch {
                val r = withContext(Dispatchers.IO) { runCatching { send() } }
                busy = false
                say(r.fold({ sent }, { it.message ?: it.javaClass.simpleName }))
            }
        },
        Modifier.padding(horizontal = 8.dp).testTag(tag),
        enabled = enabled && !busy,
    ) { Text(stringResource(R.string.rn_essai)) }
}
