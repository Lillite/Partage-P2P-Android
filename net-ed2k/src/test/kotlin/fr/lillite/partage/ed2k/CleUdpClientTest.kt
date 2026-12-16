package fr.lillite.partage.ed2k

import org.dkf.jed2k.crypt.UdpObfuscation
import org.dkf.jed2k.kad.DhtTracker
import org.dkf.jed2k.protocol.Hash
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.Random

/**
 * #127: a client that does not know its public address keys its obfuscated client UDP with the
 * address it believes it has. aMule takes its host name's address, which Debian and Ubuntu map to
 * 127.0.1.1 in /etc/hosts: its OP_REASKACK must still be read, or our place in its queue is lost.
 */
class CleUdpClientTest {
    private val ours = Hash.random(true)

    // OP_REASKACK: part status (none) then the rank
    private val plain = byteArrayOf(0xC5.toByte(), 0x91.toByte(), 0, 0, 1, 0)

    private fun ip(a: String) = InetAddress.getByName(a).address

    private fun from(a: String) = InetSocketAddress(InetAddress.getByName(a), 4672)

    private fun sealed(keyIp: String) = UdpObfuscation.encryptClient(plain, ours.value, ip(keyIp), Random(7))

    @Test fun keyedWithTheSendingAddress() {
        assertArrayEquals(plain, DhtTracker.decryptClientFrom(sealed("198.51.100.7"), ours, from("198.51.100.7")))
    }

    @Test fun keyedWithTheDebianHostNameAddress() {
        // aMule on a LAN machine whose host name is 127.0.1.1 (the failing CI runner)
        assertArrayEquals(plain, DhtTracker.decryptClientFrom(sealed("127.0.1.1"), ours, from("10.77.0.1")))
        // and from the Internet: the key does not depend on where it comes from
        assertArrayEquals(plain, DhtTracker.decryptClientFrom(sealed("127.0.1.1"), ours, from("198.51.100.7")))
    }

    @Test fun keyedWithTheOtherFallbacks() {
        assertArrayEquals(plain, DhtTracker.decryptClientFrom(sealed("127.0.0.1"), ours, from("10.77.0.1")))
        assertArrayEquals(plain, DhtTracker.decryptClientFrom(sealed("0.0.0.0"), ours, from("198.51.100.7")))
    }

    @Test fun anotherKeyIsRefused() {
        assertNull(DhtTracker.decryptClientFrom(sealed("203.0.113.9"), ours, from("198.51.100.7")))
        assertNull(DhtTracker.decryptClientFrom(sealed("127.0.1.1"), Hash.random(true), from("10.77.0.1")))
    }
}
