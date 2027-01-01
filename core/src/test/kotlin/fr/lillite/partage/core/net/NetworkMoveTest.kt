package fr.lillite.partage.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

/** CX-65 and CX-66: what a change of network cut, and since when. */
class NetworkMoveTest {
    private var clock = 1_000L
    private val move = NetworkMove { clock }

    private fun addresses(vararg a: String): Set<InetAddress> = a.map { InetAddress.getByName(it) }.toSet()

    private val wifi = addresses("192.168.1.20", "2001:db8:1::20")
    private val mobile = addresses("10.20.30.40", "2001:db8:9::40")

    @Test fun anotherNetworkCutsBothFamilies() {
        move.start(wifi)
        val m = checkNotNull(move.moved(mobile))
        assertTrue(m.v4 && m.v6)
        assertEquals(mobile, m.trusted)
        assertEquals(30, m.windowS)
        assertNull("the same network told twice", move.moved(mobile))
    }

    @Test fun aNewPrivacyAddressCutsNothing() {
        move.start(wifi)
        assertNull(move.moved(wifi + addresses("2001:db8:1::99")))
    }

    @Test fun anotherIpv6PrefixCutsIpv6Only() {
        move.start(wifi)
        val m = checkNotNull(move.moved(addresses("192.168.1.20", "2001:db8:5::20")))
        assertFalse(m.v4)
        assertTrue(m.v6)
    }

    @Test fun theTimeWithoutNetworkCounts() {
        move.start(wifi)
        move.lost()
        clock += 60_000
        move.lost() // told again: the first loss counts
        clock += 60_000
        // back on the same addresses: everything was cut all the same
        val m = checkNotNull(move.moved(wifi))
        assertEquals(150, m.windowS)
        assertEquals("what left from them before is dead", emptySet<InetAddress>(), m.trusted)
        assertNull("the loss is settled", move.moved(wifi))
    }

    @Test fun aLongLossIsBounded() {
        move.start(wifi)
        move.lost()
        clock += 24 * 3_600_000L
        assertEquals(3_600, checkNotNull(move.moved(mobile)).windowS)
    }

    @Test fun unknownAddresses() {
        move.start(wifi)
        assertNull("nothing can be told", move.moved(emptySet()))
        move.lost()
        clock += 20_000
        assertNull("still no network: the loss goes on", move.moved(emptySet()))
        clock += 20_000
        assertEquals(70, checkNotNull(move.moved(wifi)).windowS)
    }

    @Test fun anotherNetworkWithTheSameAddresses() {
        move.start(wifi)
        move.replaced()
        val m = checkNotNull(move.moved(wifi))
        assertTrue(m.v4 && m.v6)
        assertEquals(emptySet<InetAddress>(), m.trusted)
        assertNull(move.moved(wifi))
    }

    @Test fun theTranslatedAddressOfAnIpv6OnlyNetwork() {
        val v6 = addresses("2001:db8:9::40")
        val device = addresses("127.0.0.1", "192.0.0.4", "192.0.1.4", "192.168.1.20")
        assertEquals(v6 + addresses("192.0.0.4"), NetworkMove.withTranslated(v6) { device })
        assertEquals("a network with its own IPv4 keeps to it", wifi, NetworkMove.withTranslated(wifi) { device })
        assertEquals(emptySet<InetAddress>(), NetworkMove.withTranslated(emptySet()) { device })
    }
}
