package fr.lillite.partage.notify

import fr.lillite.partage.KeystoreSealer
import fr.lillite.partage.PartageApp
import fr.lillite.partage.UserSettings
import fr.lillite.partage.core.BackgroundErrors
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.search.notify.NotifyChannel
import fr.lillite.partage.search.notify.NotifyEvent
import fr.lillite.partage.search.notify.NotifyHub
import fr.lillite.partage.search.notify.NotifyKind
import fr.lillite.partage.search.notify.NotifyRules
import fr.lillite.partage.search.notify.SmtpAccount
import fr.lillite.partage.search.notify.SmtpClient
import fr.lillite.partage.search.notify.SmtpSecurity
import fr.lillite.partage.search.notify.TelegramBot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * LE-46..LE-51: the app's notifications by Telegram and e-mail, and the Telegram bot. Nothing is
 * sent and nothing listens until the user set a channel up. Events come from the transfer list,
 * the free space, the trackers, the web interface's sign-ins, the kill switch and the updater;
 * [NotifyHub] gathers them for a minute and sends without ever blocking the engines.
 */
object RemoteNotify {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + BackgroundErrors.handler("Notifications à distance"))

    @Volatile private var app: PartageApp? = null

    val secrets: NotifySecrets by lazy {
        val sealer = KeystoreSealer(NotifySecrets.ALIAS)
        NotifySecrets(requireNotNull(app).filesDir, sealer::seal, sealer::open)
    }

    private val hub = NotifyHub(scope, ::rules, ::channels, onFailure = { channel, attempt, e ->
        Journal.w(TAG, "$channel : envoi impossible (essai $attempt sur 3) : ${e.message ?: e.javaClass.simpleName}")
    })

    internal fun settings(): UserSettings? = app?.prefs?.settings?.value

    private fun rules(): NotifyRules = settings()?.let { s -> NotifyRules(s.remoteNotifyKinds.mapNotNull(NotifyKind::of).toSet(), s.remoteNotifyNames) } ?: NotifyRules(emptySet())

    @Volatile private var cached: Pair<String, TelegramBot>? = null

    /** The bot, when its token is saved and valid; one client per token, not one per call. */
    fun bot(): TelegramBot? {
        val token = secrets.state.value.telegramToken.takeIf { TelegramBot.TOKEN.matches(it) } ?: return null
        cached?.takeIf { it.first == token }?.let { return it.second }
        return TelegramBot(token).also { cached = token to it }
    }

    /** True while the page looks for the conversation: the bot's own long call must not compete (Telegram answers 409). */
    internal val finding = MutableStateFlow(false)

    /** The mail account, when complete. */
    fun mail(s: UserSettings): SmtpClient? {
        val password = secrets.state.value.smtpPassword
        if (s.smtpHost.isBlank() || s.mailTo.isBlank() || password.isEmpty()) return null
        // « Nom <a@b> » as sender: only « a@b » can be the user name
        val user = s.smtpUser.ifBlank { runCatching { SmtpClient.address(s.mailFrom) }.getOrDefault(s.mailFrom) }
        val account = SmtpAccount(s.smtpHost.trim(), s.smtpPort, if (s.smtpTls) SmtpSecurity.TLS else SmtpSecurity.STARTTLS, user.trim(), password, s.mailFrom.ifBlank { user }.trim(), s.mailTo.trim())
        return SmtpClient(account)
    }

    /** The channels set up now; the watchers do nothing while there is none. */
    internal fun channels(): List<Pair<String, NotifyChannel>> {
        val s = settings() ?: return emptyList()
        return listOfNotNull(
            bot()?.takeIf { s.telegramOn && s.telegramChat > 0L }?.let { b -> "Telegram" to NotifyChannel { b.send(s.telegramChat, it) } },
            mail(s)?.takeIf { s.mailOn }?.let { m -> "E-mail" to NotifyChannel { m.send(it.lineSequence().first(), it) } },
        )
    }

    /** From any engine or thread; returns at once. */
    fun post(e: NotifyEvent) {
        if (app != null) hub.post(e)
    }

    @Volatile private var cutAt = 0L

    /** LE-46: the kill switch stopped everything; said when the VPN is back, since nothing may leave before. */
    fun vpnCut() {
        if (cutAt == 0L) cutAt = System.currentTimeMillis()
    }

    fun vpnBack() {
        val at = cutAt.takeIf { it != 0L } ?: return
        cutAt = 0
        val f = java.text.SimpleDateFormat("HH:mm", java.util.Locale.ROOT)
        post(NotifyEvent(NotifyKind.VPN_CUT, detail = f.format(java.util.Date(at)) + " → " + f.format(java.util.Date())))
    }

    fun install(app: PartageApp) {
        if (this.app != null) return
        this.app = app
        // the sealed file is opened here, on IO, before anything may ask for it
        scope.launch { secrets }
        scope.launch { RemoteNotifyWatch.transfers(app) }
        scope.launch { RemoteNotifyWatch.spaceAndTrackers(app) }
        scope.launch { RemoteNotifyWatch.updates(app) }
        scope.launch { RemoteNotifyWatch.bot(app) }
    }

    // ---- The page's buttons (LE-47, LE-49): errors come back to the screen ----

    suspend fun testTelegram(chat: Long) = requireNotNull(bot()) { Texts.get("search.notify.telegram.badToken") }.send(chat, Texts.get("search.notify.test"))

    suspend fun testMail(s: UserSettings) = requireNotNull(mail(s)) { Texts.get("search.notify.smtp.incomplete") }
        .send(Texts.get("search.notify.testSubject"), Texts.get("search.notify.test"))

    internal const val TAG = "Notifications à distance"
}
