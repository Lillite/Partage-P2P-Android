package fr.lillite.partage.search.notify

import fr.lillite.partage.core.i18n.Texts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.coroutines.coroutineContext

/** What the bot may do on the phone (LE-48): the app gives it its engines. */
interface BotHost {
    /** One line per torrent: number (from 1), name, progress, state. */
    fun list(): List<String>

    /** Down and up speeds, written. */
    fun speeds(): String

    /** [which] = a number of [list], or null for all; returns how many changed. */
    fun pause(which: Int?): Int

    fun resume(which: Int?): Int

    /** Switches the turtle mode; returns it now. */
    fun turtle(): Boolean

    /** Adds a magnet; returns the name, or throws with a reason. */
    suspend fun add(magnet: String): String
}

/**
 * LE-48: the bot's commands, obeyed only from the conversation the user saved: /liste, /vitesse,
 * /pause and /reprise (one or all), /tortue, /ajouter <aimant>, /aide. Any other sender is
 * ignored and said to [onStranger] (the app's log). English names are understood too.
 */
class TelegramCommands(private val chat: Long, private val host: BotHost, private val onStranger: (TelegramBot.Update) -> Unit = {}) {
    /** The answer to [u], or null when nothing is to be said (a stranger, or not a command). */
    suspend fun answer(u: TelegramBot.Update): String? {
        // a private conversation only (its id is positive): in a group, any member could command
        if (u.chat != chat || chat <= 0L) {
            onStranger(u)
            return null
        }
        val words = u.text.trim().split(Regex("""\s+"""), limit = 2)
        val cmd = words[0].substringBefore('@').lowercase()
        val arg = words.getOrNull(1)?.trim().orEmpty()
        return runCatching { run(cmd, arg) }.getOrElse {
            if (it is CancellationException) throw it
            Texts.get("search.notify.bot.failed", it.message ?: it.javaClass.simpleName)
        }
    }

    private suspend fun run(cmd: String, arg: String): String? = when (cmd) {
        "/liste", "/list" -> host.list().ifEmpty { listOf(Texts.get("search.notify.bot.empty")) }.joinToString("\n").take(MAX)

        "/vitesse", "/speed" -> host.speeds()

        "/pause" -> which(arg) { host.pause(it) }?.let { Texts.get("search.notify.bot.paused", it) }

        "/reprise", "/resume" -> which(arg) { host.resume(it) }?.let { Texts.get("search.notify.bot.resumed", it) }

        "/tortue", "/turtle" -> Texts.get(if (host.turtle()) "search.notify.bot.turtleOn" else "search.notify.bot.turtleOff")

        "/ajouter", "/add" -> if (arg.startsWith("magnet:?", ignoreCase = true)) {
            Texts.get("search.notify.bot.added", host.add(arg))
        } else {
            Texts.get("search.notify.bot.addHow")
        }

        "/aide", "/help", "/start" -> Texts.get("search.notify.bot.help")

        else -> if (cmd.startsWith("/")) Texts.get("search.notify.bot.unknown") else null
    }

    /** « tous », « all » or nothing = every torrent; a number = that one; anything else = how to say it. */
    private fun which(arg: String, act: (Int?) -> Int): Int? = when {
        arg.isEmpty() || arg.lowercase() in setOf("tous", "tout", "all") -> act(null)
        arg.toIntOrNull()?.let { it >= 1 } == true -> act(arg.toInt())
        else -> null
    }

    private companion object {
        const val MAX = 3900
    }
}

/**
 * LE-48: the long call of getUpdates, only while [on] says so. Every update is confirmed (its
 * offset), so a command is never run twice; on errors, a growing pause (5 s to 5 min).
 */
suspend fun TelegramBot.listen(
    commands: TelegramCommands,
    on: () -> Boolean,
    firstPauseMs: Long = FIRST_PAUSE_MS,
    onError: (Throwable) -> Unit = {},
) {
    var offset = 0L
    var pause = firstPauseMs
    // the messages sent while the app was closed are not obeyed: only what comes after. Until
    // that skip succeeds (no network yet, VPN not up), nothing is obeyed at all.
    while (true) {
        val skipped = runCatching { updates(-1, 0).lastOrNull()?.let { offset = it.id + 1 } }
        val error = skipped.exceptionOrNull() ?: break
        if (error is CancellationException) throw error
        onError(error)
        delay(pause)
        pause = (pause * 2).coerceAtMost(MAX_PAUSE_MS)
    }
    pause = firstPauseMs
    while (coroutineContext.isActive && on()) {
        val got = runCatching { updates(offset, TelegramBot.LONG_POLL_S.toInt()) }
        val error = got.exceptionOrNull()
        if (error != null) {
            if (error is CancellationException) throw error
            onError(error)
            delay(pause)
            pause = (pause * 2).coerceAtMost(MAX_PAUSE_MS)
            continue
        }
        pause = firstPauseMs
        for (u in got.getOrThrow()) {
            offset = maxOf(offset, u.id + 1)
            commands.answer(u)?.let { reply -> runCatching { send(u.chat, reply) }.onFailure(onError) }
        }
    }
}

private const val FIRST_PAUSE_MS = 5_000L
private const val MAX_PAUSE_MS = 300_000L
