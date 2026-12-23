package fr.lillite.partage.search.irc

import java.io.BufferedReader
import java.io.Closeable
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * LF-21: one IRC connection that only listens to announces: TLS with the server's name checked
 * (never a plain connection unless [Config.tls] is off by the user's choice), NickServ identification,
 * the definition's commands after the welcome (an invitation asked to a bot), then the channels.
 * Only the announcers' messages in those channels go to the parser; nothing is ever said in them.
 * Reconnects by itself, waiting longer each time (30 s to 10 min).
 */
class IrcAnnounceClient(
    private val config: Config,
    private val announces: AutodlAnnounces,
    private val onAnnounce: (AutodlAnnounces.Announce) -> Unit,
    private val log: (String) -> Unit,
    private val connect: (Config) -> Socket = ::tlsSocket,
    private val sleep: (Long) -> Unit = Thread::sleep,
) : Closeable {
    data class Config(
        val host: String,
        val port: Int = 6697,
        val tls: Boolean = true,
        val nick: String,
        val nickServPassword: String = "",
        val channels: List<String>,
        val announcers: List<String>,
        /** Raw IRC commands sent after the welcome, before joining (« PRIVMSG Bot :invite … »). */
        val perform: List<String> = emptyList(),
        /** A password for the server itself (PASS), empty: none. */
        val serverPassword: String = "",
    )

    enum class State { STOPPED, CONNECTING, CONNECTED, WAITING }

    @Volatile var state: State = State.STOPPED
        private set

    @Volatile private var running = false

    @Volatile private var socket: Socket? = null
    private var thread: Thread? = null

    @Synchronized fun start() {
        if (running) return
        running = true
        thread = Thread(::loop, "irc-annonces").apply {
            isDaemon = true
            start()
        }
    }

    override fun close() {
        running = false
        runCatching { socket?.close() }
        thread?.interrupt()
        state = State.STOPPED
    }

    private fun loop() {
        var wait = FIRST_WAIT_MS
        while (running) {
            state = State.CONNECTING
            val joined = runCatching { session() }.onFailure { if (running) log("IRC : ${it.message ?: it.javaClass.simpleName}") }.getOrDefault(false)
            if (!running) break
            if (joined) wait = FIRST_WAIT_MS
            state = State.WAITING
            runCatching { sleep(wait) }
            wait = minOf(wait * 2, MAX_WAIT_MS)
        }
        state = State.STOPPED
    }

    /** One connection's state: what is sent, the nickname in use, whether the channels were joined. */
    private class Session(val send: (String) -> Unit, var nick: String) {
        var joined = false
    }

    /** One connection, until it ends; true when the channels were joined (the next wait starts short). */
    private fun session(): Boolean {
        val s = connect(config).also { socket = it }
        s.soTimeout = READ_TIMEOUT_MS
        s.use {
            val out = OutputStreamWriter(s.getOutputStream(), Charsets.UTF_8)
            val session = Session({ line ->
                out.write(line.take(MAX_LINE) + "\r\n")
                out.flush()
            }, config.nick)
            val input = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
            if (config.serverPassword.isNotEmpty()) session.send("PASS ${config.serverPassword}")
            session.send("NICK ${config.nick}")
            session.send("USER ${config.nick} 0 * :${config.nick}")
            while (running) {
                val line = input.readLine() ?: break
                IrcMessage.parse(line.takeIf { it.length <= MAX_LINE }.orEmpty())?.let { handle(session, it) }
            }
            return session.joined
        }
    }

    private fun handle(session: Session, m: IrcMessage) {
        when (m.command) {
            "PING" -> session.send("PONG :${m.params.lastOrNull().orEmpty()}")

            "001" -> welcome(session)

            "433" -> {
                session.nick = session.nick.take(MAX_NICK - 1) + "_"
                session.send("NICK ${session.nick}")
            }

            "JOIN" -> if (m.nick.equals(session.nick, ignoreCase = true)) {
                session.joined = true
                log("IRC : salon ${m.params.firstOrNull().orEmpty()} rejoint")
            }

            "INVITE" -> m.params.getOrNull(1)?.takeIf { c -> config.channels.any { it.equals(c, ignoreCase = true) } }?.let { session.send("JOIN $it") }

            "471", "473", "474", "475", "477" -> log("IRC : salon refusé (${m.command}) : ${m.params.lastOrNull().orEmpty()}")

            "PRIVMSG" -> onMessage(m)
        }
    }

    /** After the welcome: NickServ, the definition's commands, then the channels. */
    private fun welcome(session: Session) {
        state = State.CONNECTED
        log("IRC : connecté à ${config.host}")
        if (config.nickServPassword.isNotEmpty()) session.send("PRIVMSG NickServ :IDENTIFY ${config.nickServPassword}")
        config.perform.forEach { session.send(it) }
        config.channels.forEach { session.send("JOIN $it") }
    }

    private fun onMessage(m: IrcMessage) {
        val target = m.params.getOrNull(0) ?: return
        val text = m.params.getOrNull(1) ?: return
        val fromAnnouncer = config.announcers.any { it.equals(m.nick, ignoreCase = true) }
        val inChannel = config.channels.any { it.equals(target, ignoreCase = true) }
        if (!fromAnnouncer || !inChannel) return
        val a = runCatching { announces.onLine(text) }.getOrNull()
        when {
            a != null -> onAnnounce(a)
            !announces.isIgnored(text) -> log("IRC : ligne d'annonce non reconnue : ${AutodlAnnounces.clean(text).take(LOGGED)}")
        }
    }

    /** One IRC line (RFC 1459): prefix, command, parameters, the last one after « : ». */
    data class IrcMessage(val prefix: String, val command: String, val params: List<String>) {
        val nick: String get() = prefix.substringBefore('!').substringBefore('@')

        companion object {
            fun parse(line: String): IrcMessage? {
                var rest = line.trimEnd('\r', '\n')
                if (rest.isEmpty()) return null
                var prefix = ""
                if (rest.startsWith(':')) {
                    prefix = rest.substring(1).substringBefore(' ')
                    rest = rest.substringAfter(' ', "")
                }
                val trailing = rest.indexOf(" :").takeIf { it >= 0 }
                val head = if (trailing != null) rest.substring(0, trailing) else rest
                val params = head.split(' ').filter { it.isNotEmpty() }.toMutableList()
                val command = params.removeFirstOrNull()?.uppercase() ?: return null
                if (trailing != null) params += rest.substring(trailing + 2)
                return IrcMessage(prefix, command, params)
            }
        }
    }

    companion object {
        const val FIRST_WAIT_MS = 30_000L
        const val MAX_WAIT_MS = 10 * 60_000L
        private const val READ_TIMEOUT_MS = 6 * 60_000
        private const val CONNECT_TIMEOUT_MS = 30_000
        private const val MAX_LINE = 4096
        private const val MAX_NICK = 30
        private const val LOGGED = 200

        /** TLS with the certificate's name checked against [Config.host] (an SSLSocket alone does not). */
        fun tlsSocket(c: Config): Socket {
            val raw = Socket().apply { connect(InetSocketAddress(c.host, c.port), CONNECT_TIMEOUT_MS) }
            if (!c.tls) return raw
            val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, c.host, c.port, true) as SSLSocket
            ssl.sslParameters = ssl.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
            ssl.startHandshake()
            return ssl
        }
    }
}
