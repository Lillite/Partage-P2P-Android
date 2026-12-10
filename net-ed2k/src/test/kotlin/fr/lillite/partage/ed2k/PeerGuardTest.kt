package fr.lillite.partage.ed2k

import org.dkf.jed2k.protocol.RawPacket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * Two paths that skipped the usual guards: Partage-only frames must never reach a plain eMule
 * (a directory entry may lie about what runs at its address), and the IPv6 link must apply the
 * IP filter and bans like every other way into jed2k.
 */
class PeerGuardTest {
    @Test fun chatFramesArePrivate() {
        assertTrue(Community.isPrivate(RawPacket(Community.EMULE, Community.OP_PPCHAT, ByteArray(3))))
        // ordinary eD2k / eMule packets (message, shared files request) stay allowed for anyone
        assertFalse(Community.isPrivate(RawPacket(Community.EDONKEY, 0x4E, ByteArray(3))))
        assertFalse(Community.isPrivate(RawPacket(Community.EMULE, 0x60, ByteArray(3))))
        assertFalse(Community.isPrivate(RawPacket(Community.EDONKEY, Community.OP_PPCHAT, ByteArray(3))))
    }

    /** ::1 when the machine has IPv6, else 127.0.0.1: the guard does not depend on the family. */
    private fun loopback(): InetAddress = runCatching {
        (InetAddress.getByName("::1") as Inet6Address).also { a -> ServerSocket(0, 1, a).close() }
    }.getOrElse { InetAddress.getByName("127.0.0.1") }

    private fun freePort(a: InetAddress) = ServerSocket(0, 1, a).use { it.localPort }

    private fun accepted(blocked: Boolean): Int {
        val a = loopback()
        val port = freePort(a)
        val asked = ArrayList<InetAddress>()
        val link = Ipv6Link({ port }, PeerBridge(), { InetSocketAddress(InetAddress.getLoopbackAddress(), 1) }, { listOf(a) },
            blocked = { synchronized(asked) { asked += it }; blocked })
        try {
            link.refresh(true)
            Socket().use { s ->
                s.connect(InetSocketAddress(a, port), 2_000)
                val end = System.currentTimeMillis() + 3_000
                while (System.currentTimeMillis() < end && link.accepted == 0 && synchronized(asked) { asked.isEmpty() }) Thread.sleep(20)
                Thread.sleep(100)
            }
            assertEquals("adresse vérifiée", listOf(a.hostAddress.substringBefore('%')), synchronized(asked) { asked.map { it.hostAddress.substringBefore('%') } })
            return link.accepted
        } finally {
            link.close()
        }
    }

    @Test fun ipv6IncomingFromBlockedAddressIsClosed() = assertEquals(0, accepted(blocked = true))

    @Test fun ipv6IncomingFromAllowedAddressIsAccepted() = assertEquals(1, accepted(blocked = false))
}
