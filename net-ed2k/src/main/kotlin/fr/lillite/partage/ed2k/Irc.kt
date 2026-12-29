package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.i18n.Texts
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLSocketFactory

/** IRC settings (eMule's IRC window). Off by default: the maintainer's choice. */
data class IrcConfig(
    val server: String = DEFAULT_SERVER,
    val port: Int = 6667,
    val tls: Boolean = false,
    val nick: String = "",
    /** Channels joined right after connecting. */
    val autoJoin: List<String> = listOf("#emule"),
    /** Messages from the network and users shown, or only those of joined channels and private ones. */
    val showJoins: Boolean = false,
) {
    companion object { const val DEFAULT_SERVER = "ircchat.emule-project.net" }
}

data class IrcLine(val time: Long, val from: String, val text: String, val own: Boolean = false, val notice: Boolean = false)

/** A channel, or a private conversation when [name] does not start with # or &. */
data class IrcChat(val name: String, val topic: String = "", val users: List<String> = emptyList(), val lines: List<IrcLine> = emptyList(), val unread: Int = 0)

data class IrcState(
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val nick: String = "",
    val error: String? = null,
    /** "(serveur)" holds the server's messages; then channels and private chats. */
    val chats: List<IrcChat> = emptyList(),
    /** Answers to /list: name, users, topic. */
    val channelList: List<Triple<String, Int, String>> = emptyList(),
)

/**
 * A small IRC client (RFC 1459/2812 basics): connect (TLS optional), nick, join, part,
 * messages, private messages, /list, ping. ed2k links in messages are just text the
 * screen makes clickable. Lines are capped (500 per chat) so a busy channel cannot fill
 * the memory; a nick in use gets a number added.
 */
class IrcClient(private val now: () -> Long = System::currentTimeMillis) {
    private val _state = MutableStateFlow(IrcState())
    val state: StateFlow<IrcState> = _state.asStateFlow()
    @Volatile private var socket: Socket? = null
    @Volatile private var out: OutputStream? = null
    @Volatile private var config = IrcConfig()
    private val chats = ConcurrentHashMap<String, IrcChat>()
    private val listing = ArrayList<Triple<String, Int, String>>()
    private val pendingNames = ConcurrentHashMap<String, MutableList<String>>()

    @Synchronized
    fun connect(c: IrcConfig) {
        disconnect()
        config = c
        val nick = clean(c.nick).ifEmpty { "Partage" + (1000..9999).random() }
        _state.value = IrcState(connecting = true, nick = nick)
        chats.clear()
        chats[SERVER] = IrcChat(SERVER)
        // Known from now on, so that disconnect() also ends a connection still being made (DG-49).
        val raw = Socket()
        socket = raw
        Thread({ run(c, nick, raw) }, "irc").apply {
            isDaemon = true
            start()
        }
    }

    @Synchronized
    fun disconnect() {
        val s = socket ?: return
        runCatching { send("QUIT :Partage P2P") }
        socket = null; out = null
        runCatching { s.close() }
        _state.value = _state.value.copy(connected = false, connecting = false)
    }

    private fun run(c: IrcConfig, firstNick: String, raw: Socket) {
        var mine = raw // another connection may have taken its place: its state is left alone
        try {
            raw.connect(InetSocketAddress(c.server, c.port), 20_000)
            val s = if (c.tls) {
                // A bare SSLSocket does not check the server name: ask for the HTTPS rule, then shake hands now.
                val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, c.server, c.port, true) as javax.net.ssl.SSLSocket
                ssl.sslParameters = ssl.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                ssl.startHandshake()
                ssl
            } else raw
            s.soTimeout = 300_000
            synchronized(this) {
                if (socket !== raw) return
                mine = s
                socket = s
                out = s.getOutputStream()
            }
            send("NICK $firstNick")
            send("USER ${firstNick.take(9).lowercase()} 0 * :Partage P2P")
            val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
            while (socket === s) {
                val line = reader.readLine() ?: break
                if (line.length > 4096) continue
                // a line read just before the end must not say « connected » again, nor speak for the next connection
                runCatching { synchronized(this) { if (socket === s) handle(line) } }.onFailure { Journal.d(TAG, "Ligne IRC ignorée : ${it.message}") }
            }
        } catch (e: Exception) {
            if (socket === mine) _state.value = _state.value.copy(error = e.message ?: e.javaClass.simpleName)
            Journal.w(TAG, "IRC : ${e.message}")
        } finally {
            runCatching { mine.close() }
            synchronized(this) {
                if (socket === mine) {
                    socket = null
                    out = null
                    _state.value = _state.value.copy(connected = false, connecting = false)
                }
            }
        }
    }

    /** One line from the server; public for tests. */
    fun handle(line: String) {
        val m = parse(line) ?: return
        val who = m.prefix.substringBefore('!')
        when (m.command) {
            "PING" -> send("PONG :" + m.params.lastOrNull().orEmpty())
            "001" -> {
                _state.value = _state.value.copy(connected = true, connecting = false, error = null, nick = m.params.firstOrNull() ?: _state.value.nick)
                config.autoJoin.filter { it.startsWith("#") || it.startsWith("&") }.forEach { join(it) }
                serverLine(m.params.drop(1).joinToString(" "))
            }
            "433" -> { // nick in use
                val next = _state.value.nick.take(12) + (10..99).random()
                _state.value = _state.value.copy(nick = next)
                send("NICK $next")
            }
            "332" -> m.params.getOrNull(1)?.let { ch -> update(ch) { it.copy(topic = m.params.lastOrNull().orEmpty()) } }
            "353" -> m.params.getOrNull(2)?.let { ch -> pendingNames.getOrPut(key(ch)) { ArrayList() }.addAll(m.params.last().split(' ').filter { it.isNotBlank() }) }
            "366" -> m.params.getOrNull(1)?.let { ch -> val names = pendingNames.remove(key(ch)).orEmpty(); update(ch) { it.copy(users = names.sortedBy { n -> n.trimStart('@', '+', '%').lowercase() }) } }
            "321" -> synchronized(listing) { listing.clear() }
            "322" -> synchronized(listing) { if (listing.size < 5000) listing += Triple(m.params.getOrNull(1).orEmpty(), m.params.getOrNull(2)?.toIntOrNull() ?: 0, m.params.lastOrNull().orEmpty()) }
            "323" -> _state.value = _state.value.copy(channelList = synchronized(listing) { listing.sortedByDescending { it.second } })
            "PRIVMSG", "NOTICE" -> {
                val target = m.params.firstOrNull() ?: return
                val text = m.params.lastOrNull().orEmpty()
                val chat = if (target.startsWith("#") || target.startsWith("&")) target else if (who.isEmpty() || !m.prefix.contains('!')) SERVER else who
                val shown = if (text.startsWith("\u0001ACTION ")) "* $who " + text.removePrefix("\u0001ACTION ").trimEnd('\u0001') else text
                if (text.startsWith("\u0001") && !text.startsWith("\u0001ACTION")) return // CTCP: no VERSION answer (nothing to tell strangers)
                add(chat, IrcLine(now(), who.ifEmpty { Texts.get("ed2k.irc.serveur") }, shown, notice = m.command == "NOTICE"), count = true)
            }
            "JOIN" -> {
                val ch = m.params.firstOrNull() ?: return
                if (who == _state.value.nick) update(ch) { it } else {
                    update(ch) { it.copy(users = (it.users + who).distinct()) }
                    if (config.showJoins) add(ch, IrcLine(now(), "", "$who arrive"))
                }
            }
            "PART", "KICK" -> {
                val ch = m.params.firstOrNull() ?: return
                val gone = if (m.command == "KICK") m.params.getOrNull(1).orEmpty() else who
                if (gone == _state.value.nick) { chats.remove(key(ch)); publish() } else {
                    update(ch) { it.copy(users = it.users.filter { u -> u.trimStart('@', '+', '%') != gone }) }
                    if (config.showJoins) add(ch, IrcLine(now(), "", "$gone part"))
                }
            }
            "QUIT" -> chats.keys.toList().forEach { k -> update(chats[k]?.name ?: return@forEach) { it.copy(users = it.users.filter { u -> u.trimStart('@', '+', '%') != who }) } }
            "NICK" -> if (who == _state.value.nick) _state.value = _state.value.copy(nick = m.params.firstOrNull() ?: who)
            "ERROR" -> _state.value = _state.value.copy(error = m.params.lastOrNull())
            else -> if (m.command.length == 3 && m.command.all(Char::isDigit) && m.command.toInt() in 1..399) serverLine(m.params.drop(1).joinToString(" "))
            else if (m.command.length == 3 && m.command.startsWith("4")) serverLine(Texts.get("ed2k.irc.erreur") + m.params.drop(1).joinToString(" "))
        }
    }

    fun join(channel: String) {
        val ch = channel.trim().let { if (it.startsWith("#") || it.startsWith("&")) it else "#$it" }
        if (ch.length < 2 || ch.any { it == ' ' || it == ',' }) return
        update(ch) { it }
        send("JOIN $ch")
    }

    fun part(name: String) {
        if (name.startsWith("#") || name.startsWith("&")) send("PART $name")
        chats.remove(key(name)); publish()
    }

    fun list() = send("LIST")

    /** Sends to a channel or a nick; "/me …", "/join #x", "/msg nick …", "/nick x" understood. */
    fun say(target: String, text: String) {
        val t = text.replace("\r", "").replace("\n", " ").trim()
        if (t.isEmpty()) return
        when {
            t.startsWith("/join ") -> join(t.removePrefix("/join "))
            t.startsWith("/nick ") -> clean(t.removePrefix("/nick ")).takeIf { it.isNotEmpty() }?.let { send("NICK $it"); _state.value = _state.value.copy(nick = it) }
            t.startsWith("/msg ") -> {
                val nick = t.removePrefix("/msg ").substringBefore(' ')
                val body = t.removePrefix("/msg ").substringAfter(' ', "")
                if (nick.isNotEmpty() && body.isNotEmpty()) say(nick, body)
            }
            t.startsWith("/me ") -> { send("PRIVMSG $target :\u0001ACTION ${t.removePrefix("/me ")}\u0001"); add(target, IrcLine(now(), _state.value.nick, "* ${_state.value.nick} " + t.removePrefix("/me "), own = true)) }
            target == SERVER -> send(t.removePrefix("/"))
            else -> {
                // IRC lines are 512 bytes at most, prefix included: long text goes in pieces.
                t.chunked(400).forEach { send("PRIVMSG $target :$it") }
                add(target, IrcLine(now(), _state.value.nick, t, own = true))
            }
        }
    }

    fun markRead(name: String) { chats[key(name)]?.let { if (it.unread > 0) { chats[key(name)] = it.copy(unread = 0); publish() } } }

    private fun send(line: String) {
        val o = out ?: return
        runCatching { synchronized(o) { o.write((line.take(510) + "\r\n").toByteArray(Charsets.UTF_8)); o.flush() } }
    }

    private fun serverLine(text: String) { if (text.isNotBlank()) add(SERVER, IrcLine(now(), "", text)) }

    private fun add(name: String, l: IrcLine, count: Boolean = false) = update(name) {
        val lines = (it.lines + l).let { x -> if (x.size > MAX_LINES) x.takeLast(MAX_LINES) else x }
        it.copy(lines = lines, unread = it.unread + if (count) 1 else 0)
    }

    private fun update(name: String, f: (IrcChat) -> IrcChat) {
        val k = key(name)
        chats.compute(k) { _, cur -> f(cur ?: IrcChat(name)) }
        publish()
    }

    private fun publish() {
        _state.value = _state.value.copy(chats = chats.values.sortedWith(compareBy({ it.name != SERVER }, { !(it.name.startsWith("#") || it.name.startsWith("&")) }, { it.name.lowercase() })))
    }

    private fun key(name: String) = name.lowercase()

    data class Message(val prefix: String, val command: String, val params: List<String>)

    companion object {
        private const val TAG = "IRC"
        const val SERVER = "(serveur)"
        const val MAX_LINES = 500

        /** Nick rules: letters, digits and []\`_^{|}-, not starting with a digit or '-', 30 at most. */
        fun clean(nick: String): String = nick.filter { it.isLetterOrDigit() && it.code < 128 || it in "[]\\`_^{|}-" }
            .trimStart { it.isDigit() || it == '-' }.take(30)

        fun parse(line: String): Message? {
            var rest = line.trimEnd('\r', '\n')
            if (rest.isEmpty()) return null
            if (rest.startsWith("@")) rest = rest.substringAfter(' ', "") // IRCv3 tags
            var prefix = ""
            if (rest.startsWith(":")) { prefix = rest.substring(1).substringBefore(' '); rest = rest.substringAfter(' ', "") }
            val trailing = if (rest.contains(" :")) rest.substringAfter(" :") else null
            val head = if (trailing != null) rest.substringBefore(" :") else rest
            val words = head.split(' ').filter { it.isNotEmpty() }
            if (words.isEmpty()) return null
            val params = words.drop(1) + listOfNotNull(trailing)
            return Message(prefix, words[0].uppercase(), params)
        }
    }
}
