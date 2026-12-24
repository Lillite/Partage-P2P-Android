package fr.lillite.partage.search.irc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** LF-21: the announce client against a fake IRC server on this machine. */
class IrcAnnounceClientTest {
    private val definition = """
        <trackerinfo type="ex" shortName="EX" longName="Exemple" siteName="tracker.example">
          <settings><passkey/></settings>
          <servers><server serverNames="irc.example" channelNames="#annonces" announcerNames="Robot"/></servers>
          <parseinfo>
            <linepatterns>
              <extract><regex value="^New: (.+) - https://tracker.example/t/(\d+)$"/><vars><var name="torrentName"/><var name="${'$'}id"/></vars></extract>
            </linepatterns>
            <linematched>
              <var name="torrentUrl"><string value="https://tracker.example/dl/"/><var name="${'$'}id"/><string value="?pk="/><var name="passkey"/></var>
            </linematched>
            <ignore><regex value="^Bienvenue"/></ignore>
          </parseinfo>
        </trackerinfo>
    """.trimIndent()

    @Test
    fun itIdentifiesJoinsAndHandsOnlyTheAnnouncersLines() {
        val server = ServerSocket(0)
        val fromClient = LinkedBlockingQueue<String>()
        val got = LinkedBlockingQueue<AutodlAnnounces.Announce>()
        val logs = Collections.synchronizedList(ArrayList<String>())
        Thread {
            server.accept().use { s ->
                val out = PrintWriter(s.getOutputStream(), true)
                val input = BufferedReader(InputStreamReader(s.getInputStream()))
                fun next() = input.readLine().also { fromClient.put(it) }
                next() // NICK
                next() // USER
                out.print(":irc.example 433 * moi :Nickname is already in use\r\n")
                out.flush()
                next() // NICK moi_
                out.print(":irc.example 001 moi_ :Welcome\r\n")
                out.flush()
                next() // IDENTIFY
                next() // perform
                next() // JOIN
                out.print(":moi_!u@h JOIN #annonces\r\nPING :abc\r\n")
                out.flush()
                next() // PONG
                out.print(":Robot!r@h PRIVMSG #annonces :Bienvenue sur le salon\r\n")
                out.print(":Robot!r@h PRIVMSG #annonces :ligne inconnue\r\n")
                out.print(":Intrus!x@h PRIVMSG #annonces :New: Faux - https://tracker.example/t/1\r\n")
                out.print(":Robot!r@h PRIVMSG moi_ :New: En privé - https://tracker.example/t/2\r\n")
                out.print(":Robot!r@h PRIVMSG #annonces :\u000304New: Vrai\u0003 - https://tracker.example/t/3\r\n")
                out.flush()
                Thread.sleep(2_000)
            }
        }.apply { isDaemon = true }.start()
        val config = IrcAnnounceClient.Config(
            "127.0.0.1", server.localPort, tls = false, nick = "moi", nickServPassword = "secret",
            channels = listOf("#annonces"), announcers = listOf("robot"), perform = listOf("PRIVMSG Bot :invite moi"),
        )
        val announces = AutodlAnnounces(AutodlTracker.parse(definition), mapOf("passkey" to "PK"))
        val client = IrcAnnounceClient(config, announces, { got.put(it) }, { logs += it }, connect = { c, opened -> Socket().also(opened).apply { connect(java.net.InetSocketAddress(c.host, c.port)) } }, sleep = { Thread.sleep(60_000) })
        client.start()
        try {
            val a = got.poll(10, TimeUnit.SECONDS)
            assertEquals("Vrai", a?.torrentName)
            assertEquals("https://tracker.example/dl/3?pk=PK", a?.torrentUrl)
            assertEquals("seule l'annonce du robot dans le salon passe", null, got.poll(500, TimeUnit.MILLISECONDS))
            val sent = fromClient.toList()
            assertTrue("pseudo pris : le même avec 3 chiffres ($sent)", Regex("NICK moi\\d{3}").matches(sent.getOrElse(2) { "" }))
            assertEquals(
                listOf("NICK moi", "USER moi 0 * :moi", "PRIVMSG NickServ :IDENTIFY secret", "PRIVMSG Bot :invite moi", "JOIN #annonces", "PONG :abc"),
                sent.filterIndexed { i, _ -> i != 2 },
            )
            assertTrue(logs.toString(), logs.any { "non reconnue : ligne inconnue" in it })
            assertTrue("la ligne attendue d'accueil n'est pas dite", logs.none { "Bienvenue" in it })
            assertTrue("la clé n'est jamais écrite au journal", logs.none { "PK" in it || "secret" in it })
        } finally {
            client.close()
            server.close()
        }
    }

    @Test
    fun linesAreReadAsRfc1459() {
        val m = IrcAnnounceClient.IrcMessage.parse(":n!u@h PRIVMSG #c :bonjour : le monde")!!
        assertEquals("n", m.nick)
        assertEquals("PRIVMSG", m.command)
        assertEquals(listOf("#c", "bonjour : le monde"), m.params)
        assertEquals(listOf("x"), IrcAnnounceClient.IrcMessage.parse("ping x")!!.params)
    }

    @Test
    fun aLineHasABoundAndNoLineBreakIsEverSent() {
        val long = ("x".repeat(100_000) + "\nPING :ok\r\n").byteInputStream()
        assertEquals("une ligne trop longue est jetée entière", "", IrcAnnounceClient.readLine(long))
        assertEquals("PING :ok", IrcAnnounceClient.readLine(long))
        assertNull(IrcAnnounceClient.readLine(long))
    }
}
