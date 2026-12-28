package fr.lillite.partage.ed2k

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

class IrcTest {
    @Test fun parsesLines() {
        val m = IrcClient.parse(":Bob!b@h PRIVMSG #emule :salut à tous")!!
        assertEquals("Bob!b@h", m.prefix); assertEquals("PRIVMSG", m.command); assertEquals(listOf("#emule", "salut à tous"), m.params)
        assertEquals(listOf("x"), IrcClient.parse("PING :x")!!.params)
        assertEquals("Partage_1", IrcClient.clean("9Partage_1 é"))
    }

    /** DG-49 : couper le chat pendant la connexion la ferme ; il se connectait quand même ensuite. */
    @Test fun disconnectEndsAConnectionStillBeingMade() {
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { srv ->
            srv.soTimeout = 10_000
            val c = IrcClient()
            c.connect(IrcConfig(server = "127.0.0.1", port = srv.localPort, tls = true, nick = "Moi")) // the TLS handshake never gets its answer
            srv.accept().use { s ->
                s.soTimeout = 10_000
                assertTrue(s.getInputStream().read() >= 0)
                c.disconnect()
                val ended = runCatching { while (s.getInputStream().read() >= 0) Unit }.exceptionOrNull()
                assertTrue("la connexion est restée ouverte", ended !is java.net.SocketTimeoutException)
            }
            assertTrue(!c.state.value.connecting && !c.state.value.connected)
        }
    }

    @Test fun talksWithAServer() {
        val srv = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val got = java.util.concurrent.LinkedBlockingQueue<String>()
        thread(isDaemon = true) {
            srv.accept().use { s ->
                val r = s.getInputStream().bufferedReader(); val w = s.getOutputStream()
                fun say(l: String) { w.write((l + "\r\n").toByteArray()); w.flush() }
                val nick = r.readLine().removePrefix("NICK "); r.readLine()
                say(":srv 433 * $nick :Nickname is already in use")
                val nick2 = r.readLine().removePrefix("NICK ")
                say(":srv 001 $nick2 :Bienvenue"); say("PING :abc")
                while (true) { val l = r.readLine() ?: break; got.add(l)
                    if (l.startsWith("JOIN")) { say(":$nick2!u@h JOIN #emule"); say(":srv 353 $nick2 = #emule :@Op $nick2 Alice"); say(":srv 366 $nick2 #emule :End"); say(":Alice!a@h PRIVMSG #emule :ed2k://|file|a.bin|10|0123456789abcdef0123456789abcdef|/") }
                }
            }
        }
        val c = IrcClient()
        c.connect(IrcConfig(server = "127.0.0.1", port = srv.localPort, nick = "Moi", autoJoin = listOf("#emule")))
        val until = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < until && c.state.value.chats.firstOrNull { it.name == "#emule" }?.lines?.isNotEmpty() != true) Thread.sleep(50)
        val ch = c.state.value.chats.first { it.name == "#emule" }
        assertTrue(c.state.value.connected)
        assertEquals(listOf("@Op", "Alice", c.state.value.nick).sorted(), ch.users.sorted())
        assertTrue(ch.lines.single().text.startsWith("ed2k://"))
        assertEquals(1, ch.unread)
        c.say("#emule", "bonjour")
        var l: String?
        val sent = ArrayList<String>()
        while (got.poll(3, java.util.concurrent.TimeUnit.SECONDS).also { l = it } != null) { sent += l!!; if (l!!.startsWith("PRIVMSG")) break }
        assertTrue(sent.toString(), sent.contains("PONG :abc"))
        assertTrue(sent.toString(), sent.contains("PRIVMSG #emule :bonjour"))
        c.disconnect(); srv.close()
    }
}
