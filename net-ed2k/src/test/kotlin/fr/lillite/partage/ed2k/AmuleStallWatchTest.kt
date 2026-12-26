package fr.lillite.partage.ed2k

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/** The watch of aMule's Asio stall on its connection to the server (#254), on real sockets. */
class AmuleStallWatchTest {
    private val loopback = InetAddress.getLoopbackAddress()

    /** A « server » that sends [bytes] at once to whoever connects, and a client that never reads them. */
    private fun unreadFromServer(bytes: Int, block: (server: ServerSocket, client: Socket) -> Unit) {
        assumeTrue("/proc/net/tcp absent : Linux seulement", File("/proc/net/tcp").exists())
        ServerSocket(0, 5, loopback).use { server ->
            Socket(loopback, server.localPort).use { client ->
                server.accept().use { inside ->
                    inside.getOutputStream().apply {
                        write(ByteArray(bytes))
                        flush()
                    }
                    Thread.sleep(300) // the bytes reach the client's receive queue
                    block(server, client)
                }
            }
        }
    }

    @Test fun a_frozen_connection_to_the_server_is_seen_when_it_is_amules() = unreadFromServer(29) { server, _ ->
        val watch = AmuleStallWatch(0, stuckMs = 1_000, serverPort = server.localPort, amulePid = { ProcessHandle.current().pid() })
        val t0 = System.currentTimeMillis()
        assertFalse("pas encore figée", watch.stalled(t0))
        assertTrue("29 octets non lus depuis plus d'une seconde", watch.stalled(t0 + 1_500))
        assertEquals("sa connexion au serveur", watch.lastOn)
    }

    @Test fun the_same_queue_held_by_another_process_is_not_amules() = unreadFromServer(29) { server, _ ->
        // the socket belongs to this JVM, not to its parent (the Gradle daemon): like our own connection
        // to the same server. Where /proc/<pid>/fd of the parent is unreadable this only shows nothing
        // is seen; the positive case is checked above.
        val other = ProcessHandle.current().parent().map { it.pid() }.orElse(-1L)
        val watch = AmuleStallWatch(0, stuckMs = 1_000, serverPort = server.localPort, amulePid = { other })
        val t0 = System.currentTimeMillis()
        watch.stalled(t0)
        assertFalse(watch.stalled(t0 + 1_500))
    }

    @Test fun without_a_server_port_the_server_connection_is_not_watched() = unreadFromServer(29) { _, _ ->
        val watch = AmuleStallWatch(0, stuckMs = 1_000, amulePid = { ProcessHandle.current().pid() })
        val t0 = System.currentTimeMillis()
        watch.stalled(t0)
        assertFalse(watch.stalled(t0 + 1_500))
    }

    @Test fun a_frozen_connection_to_our_port_is_still_seen() = unreadFromServer(29) { server, _ ->
        val watch = AmuleStallWatch(server.localPort, stuckMs = 1_000)
        val t0 = System.currentTimeMillis()
        watch.stalled(t0)
        assertTrue(watch.stalled(t0 + 1_500))
        assertEquals("notre connexion", watch.lastOn)
    }
}
