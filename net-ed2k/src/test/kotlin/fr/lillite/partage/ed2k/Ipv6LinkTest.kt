package fr.lillite.partage.ed2k

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket

/**
 * Cahier DG (rapport de plantage du 10 déc.) : le lien IPv6 d'eMule quand l'écoute de jed2k
 * (joker, double pile sur Android) occupe déjà le port sur toutes les adresses IPv6.
 * Adresse de test : la boucle locale ::1 (aucune adresse réelle).
 */
class Ipv6LinkTest {
    private val v6Loopback = InetAddress.getByName("::1") as Inet6Address

    /** jed2k's listener: the wildcard, dual-stack as on the phone. Null when the machine has no IPv6. */
    private fun dualStackListener(): ServerSocket? {
        // ::1 must exist too (some containers bind « :: » without an IPv6 loopback).
        val loop = runCatching { ServerSocket().use { it.bind(InetSocketAddress(v6Loopback, 0)) } }.isSuccess
        if (!loop) return null
        return runCatching { ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(InetAddress.getByName("::"), 0)) } }.getOrNull()
    }

    /** DG-9: the address is announced and outgoing IPv6 is allowed, eMule's own socket serving it. */
    @Test fun dualStackEmuleSocketServesIpv6() {
        val emule = dualStackListener()
        assumeTrue("pas d'IPv6 sur cette machine", emule != null)
        emule!!.use { e ->
            val port = e.localPort
            val link = Ipv6Link({ port }, PeerBridge(), { InetSocketAddress(InetAddress.getLoopbackAddress(), port) }, { listOf(v6Loopback) })
            assertNull(link.advertised())
            link.refresh(true)
            assertEquals("[0:0:0:0:0:0:0:1]:$port", link.advertised())
            // Refreshing again keeps it and opens nothing more.
            link.refresh(true)
            assertNotNull(link.advertised())
            link.close()
            assertNull(link.advertised())
        }
    }

    /** VP-4: cut, the connections already there close with the listener. */
    @Test fun cutClosesTheConnections() {
        assumeTrue("pas d'IPv6 sur cette machine", runCatching { ServerSocket().use { it.bind(InetSocketAddress(v6Loopback, 0)) } }.isSuccess)
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { jed2k ->
            val port = ServerSocket(0).use { it.localPort }
            val link = Ipv6Link({ port }, PeerBridge(), { InetSocketAddress("127.0.0.1", jed2k.localPort) }, { listOf(v6Loopback) })
            link.refresh(true)
            java.net.Socket(v6Loopback, port).use { client ->
                client.soTimeout = 5_000
                jed2k.accept().use { inside ->
                    inside.getOutputStream().write(7)
                    assertEquals(7, client.getInputStream().read())
                    link.cut()
                    assertEquals(-1, runCatching { client.getInputStream().read() }.getOrElse { if (it is java.net.SocketTimeoutException) throw it else -1 })
                }
            }
            assertNull(link.advertised())
        }
    }

    /** DG-8: every failed bind closes its socket (it used to leak one per address and per minute). */
    @Test fun failedBindClosesItsSocket() {
        val fds = File("/proc/self/fd")
        assumeTrue("pas de /proc/self/fd", fds.isDirectory)
        // A documentation address (2001:db8::/32) is never ours: the bind always fails, with or without IPv6 on the machine.
        val nowhere = InetAddress.getByName("2001:db8::dc8") as Inet6Address
        val port = ServerSocket(0).use { it.localPort }
        val link = Ipv6Link({ port }, PeerBridge(), { InetSocketAddress(InetAddress.getLoopbackAddress(), port + 1) }, { listOf(nowhere) })
        link.refresh(true)
        val before = fds.list()!!.size
        repeat(200) { link.refresh(true) }
        val after = fds.list()!!.size
        assertTrue("descripteurs ouverts : $before → $after", after - before < 20)
        assertNull(link.advertised())
    }
}
