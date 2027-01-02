package fr.lillite.partage.notify

import fr.lillite.partage.PartageApp
import fr.lillite.partage.UserSettings
import fr.lillite.partage.core.BackgroundErrors
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.files.writeBytesAtomically
import fr.lillite.partage.search.notify.NotifyEvent
import fr.lillite.partage.search.notify.NotifyKind
import fr.lillite.partage.search.notify.OnceUntilBack
import fr.lillite.partage.search.notify.TelegramCommands
import fr.lillite.partage.search.notify.TransferWatch
import fr.lillite.partage.search.notify.listen
import fr.lillite.partage.update.Updater
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.io.File

/** LE-46..LE-48: what [RemoteNotify] watches, each in its own coroutine, and the bot's long call. */
internal object RemoteNotifyWatch {

    suspend fun transfers(app: PartageApp) {
        var w = TransferWatch()
        var looks = 0
        var running = 0
        while (true) {
            BackgroundErrors.guarded(TAG, "téléchargements finis ou en erreur") {
                if (RemoteNotify.channels().isEmpty() || !app.engines.started) {
                    // turned off: what happens meanwhile is not told in a burst when it is turned on again;
                    // networks stopped: their lists are empty, and come back whole
                    w = TransferWatch()
                    looks = 0
                } else {
                    // one network alone started again: its list fills up again too
                    val up = app.engines.engines.count { it.status.value.running }
                    if (up > running) looks = 0
                    running = up
                    val now = app.engines.transfers.value.map {
                        TransferWatch.Seen(it.network.name + it.id, it.name, it.state == TransferState.SEEDING || it.state == TransferState.FINISHED, it.state == TransferState.ERROR, it.state in UNSURE)
                    }
                    w.update(now, learning = looks++ < LEARNING).forEach(RemoteNotify::post)
                }
            }
            delay(TRANSFERS_MS)
        }
    }

    suspend fun spaceAndTrackers(app: PartageApp) {
        val space = OnceUntilBack<String>()
        val trackers = OnceUntilBack<String>()
        while (true) {
            BackgroundErrors.guarded(TAG, "espace et trackers") {
                val s = RemoteNotify.settings()
                if (s != null && RemoteNotify.channels().isNotEmpty()) {
                    runCatching { checkSpace(app, s, space) }
                    runCatching { checkTrackers(app, trackers) }
                }
            }
            delay(SLOW_MS)
        }
    }

    private fun checkSpace(app: PartageApp, s: UserSettings, once: OnceUntilBack<String>) {
        listOf(app.engines.btDownloadDir).filter { it.isDirectory }.forEach { dir ->
            val free = dir.usableSpace
            // 0 is a full disk, the worst case: told too
            if (once.bad(dir.absolutePath, free < s.remoteNotifyDiskMiB * MIB)) {
                RemoteNotify.post(NotifyEvent(NotifyKind.DISK_LOW, detail = Format.size(free)))
            }
        }
    }

    /** A torrent whose own trackers all fail (the app's added public ones aside); never their address. */
    private fun checkTrackers(app: PartageApp, once: OnceUntilBack<String>) {
        val active = app.engines.torrent.transfers.value
            .filter { it.state in setOf(TransferState.DOWNLOADING, TransferState.STALLED, TransferState.SEEDING) }
            .take(MAX_TRACKED)
        active.forEach { t ->
            val rows = app.engines.torrent.detail(t.id)?.trackers.orEmpty().filter { !it.addedByApp }
            val down = rows.isNotEmpty() && rows.none { it.working } && rows.all { it.fails >= FAILS }
            if (once.bad(t.id, down)) RemoteNotify.post(NotifyEvent(NotifyKind.TRACKER_DOWN, t.name))
        }
        once.keep(active.map { it.id }.toSet())
    }

    /** Each new version told once, also across restarts (the last one told is kept in a file). */
    suspend fun updates(app: PartageApp) {
        val file = File(app.filesDir, TOLD_FILE)
        var told: String? = runCatching { file.readText().trim() }.getOrNull()
        app.updater.state.collect { st ->
            BackgroundErrors.guarded(TAG, "nouvelle version") {
                if (st is Updater.State.Available && st.release.tag != told) {
                    // kept as told only when it really goes out, so a channel set up later still hears of it
                    val s = RemoteNotify.settings()
                    if (s != null && NotifyKind.UPDATE.key in s.remoteNotifyKinds && RemoteNotify.channels().isNotEmpty()) {
                        told = st.release.tag
                        runCatching { file.writeBytesAtomically(st.release.tag.toByteArray()) }
                        RemoteNotify.post(NotifyEvent(NotifyKind.UPDATE, detail = st.release.tag))
                    }
                }
            }
        }
    }

    /** LE-48: the long call to Telegram only while the commands are on, with a saved conversation. */
    suspend fun bot(app: PartageApp) {
        val wanted = app.prefs.settings.map { (it.telegramOn && it.telegramCommands) to it.telegramChat }.distinctUntilChanged()
        combine(wanted, RemoteNotify.secrets.state, RemoteNotify.finding) { (on, chat), secrets, finding -> Triple(on && !finding, chat, secrets.telegramToken) }
            .distinctUntilChanged()
            .collectLatest { (on, chat, _) ->
                while (true) {
                    // ended by itself: nothing more to do until a setting changes; failed: again a minute later
                    BackgroundErrors.guarded(TAG, "bot Telegram") { return@collectLatest listen(app, on, chat) }
                    delay(BOT_RETRY_MS)
                }
            }
    }

    private suspend fun listen(app: PartageApp, on: Boolean, chat: Long) {
        val bot = RemoteNotify.bot()
        if (!on || chat <= 0L || bot == null) return
        val strangers = HashMap<Long, Long>()
        val commands = TelegramCommands(chat, RemoteBotHost(app)) { u ->
            // one line per conversation and per hour: a stranger cannot fill the log
            val now = System.currentTimeMillis()
            if (now - (strangers[u.chat] ?: 0L) >= STRANGER_LOG_MS && (strangers.size < MAX_STRANGERS || u.chat in strangers)) {
                strangers[u.chat] = now
                Journal.w(TAG, "Commande Telegram ignorée : conversation ${Journal.hidden(u.chat.toString())} (${Journal.hidden(u.from)}) n'est pas la tienne")
            }
        }
        Journal.i(TAG, "Bot Telegram à l'écoute")
        bot.listen(commands, on = { RemoteNotify.settings()?.let { it.telegramOn && it.telegramCommands } == true }) { e ->
            Journal.w(TAG, "Bot Telegram : ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private val UNSURE = setOf(TransferState.CHECKING, TransferState.QUEUED, TransferState.PAUSED, TransferState.ERROR)
    private const val TAG = RemoteNotify.TAG
    private const val BOT_RETRY_MS = 60_000L
    private const val TRANSFERS_MS = 15_000L


    /** Looks (a minute) during which the lists fill up after a start. */
    private const val LEARNING = 4
    private const val SLOW_MS = 300_000L
    private const val MIB = 1024L * 1024
    private const val TOLD_FILE = "notify-update-told.txt"
    private const val STRANGER_LOG_MS = 3_600_000L
    private const val MAX_STRANGERS = 1_000
    private const val MAX_TRACKED = 30
    private const val FAILS = 2
}
