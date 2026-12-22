package fr.lillite.partage.core.net

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** CX-59: the port test runs by itself once per network, at most once an hour. */
class AutoPortTestTest {
    private var t = 0L
    private val auto = AutoPortTest({ t })

    @Test
    fun cx59OncePerNetworkAndHour() {
        assertTrue(auto.take("wlan0|192.168.1.254|", enabled = true))
        t += 30 * 60_000L
        assertFalse("same network within the hour", auto.take("wlan0|192.168.1.254|", enabled = true))
        assertTrue("another network is tested at once", auto.take("rmnet0||", enabled = true))
        t += 31 * 60_000L
        assertTrue("the hour has passed", auto.take("wlan0|192.168.1.254|", enabled = true))
    }

    @Test
    fun cx59OffOrUnknownNetworkNeverRuns() {
        assertFalse(auto.take("wlan0||", enabled = false))
        assertFalse(auto.take(null, enabled = true))
        assertFalse(auto.take("", enabled = true))
        // a refused run is not counted: turned on again, the network is tested
        assertTrue(auto.take("wlan0||", enabled = true))
    }

    @Test
    fun cx59WaitsTwoMinutesByDefault() {
        assertTrue(auto.afterMs == 120_000L && auto.gapMs == 3_600_000L)
    }
}
