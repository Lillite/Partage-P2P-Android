package fr.lillite.partage.tribler.tunnels

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** LH-16: what we carry for others: nothing by default, only on Wi-Fi and charging, a ceiling that holds for 5 minutes. */
class RelayPolicyTest {
    private val relay = TunnelFlags.RELAY or TunnelFlags.SPEED_TEST
    private val exit = relay or TunnelFlags.EXIT_BT or TunnelFlags.EXIT_IPV8 or TunnelFlags.EXIT_HTTP

    @Test fun nothingByDefault() {
        val p = RelayPolicy()
        assertEquals(0, p.flags(RelayRules(), onWifi = true, charging = true, counts = TunnelCounts(), now = 0))
        assertEquals(RelayHold.OFF, p.hold)
    }

    @Test fun relayAndExitFlagsAsTribler() {
        assertEquals(relay, RelayPolicy().flags(RelayRules(relay = true), true, true, TunnelCounts(), 0))
        assertEquals(exit, RelayPolicy().flags(RelayRules(exit = true), true, true, TunnelCounts(), 0))
    }

    @Test fun onlyOnWifiAndCharging() {
        val p = RelayPolicy()
        val rules = RelayRules(relay = true)
        assertEquals(0, p.flags(rules, onWifi = false, charging = true, counts = TunnelCounts(), now = 0))
        assertEquals(RelayHold.NOT_WIFI, p.hold)
        assertEquals(0, p.flags(rules, onWifi = true, charging = false, counts = TunnelCounts(), now = 1_000))
        assertEquals(RelayHold.NOT_CHARGING, p.hold)
        assertEquals(relay, p.flags(rules, onWifi = true, charging = true, counts = TunnelCounts(), now = 2_000))
        assertNull(p.hold)
        // the condition can be lifted by the user
        assertEquals(relay, p.flags(rules.copy(wifiAndChargingOnly = false), onWifi = false, charging = false, counts = TunnelCounts(), now = 3_000))
    }

    @Test fun ceilingHoldsForFiveMinutes() {
        val p = RelayPolicy()
        val rules = RelayRules(relay = true, ceilingKiB = 100)
        var t = 0L
        assertEquals(relay, p.flags(rules, true, true, TunnelCounts(relayBytes = 0), t))
        // 15 s later, 3 MiB carried: 200 KiB/s on average, above 100
        t += 15_000
        assertEquals(0, p.flags(rules, true, true, TunnelCounts(relayBytes = 3L * 1024 * 1024), t))
        assertEquals(RelayHold.CEILING, p.hold)
        // the circuits closed (their sums gone): never a negative rate, still held for 5 minutes
        t += 60_000
        assertEquals(0, p.flags(rules, true, true, TunnelCounts(relayBytes = 0), t))
        t += RelayPolicy.COOL_DOWN_MS
        assertEquals(relay, p.flags(rules, true, true, TunnelCounts(relayBytes = 0), t))
        assertNull(p.hold)
    }

    @Test fun averageOverTheTimeReallyCovered() {
        val p = RelayPolicy()
        val rules = RelayRules(relay = true, ceilingKiB = 0)
        p.flags(rules, true, true, TunnelCounts(relayBytes = 0), 0)
        p.flags(rules, true, true, TunnelCounts(relayBytes = 1_024_000), 10_000)
        // a circuit closed: the sum dropped, what the open ones carried since still counts
        p.flags(rules, true, true, TunnelCounts(relayBytes = 512_000), 20_000)
        assertEquals((1_024_000L + 512_000) * 1000 / 20_000, p.carriedPerSecond)
        // later on: the intervals that ended before the window no longer count, and the span is the time the rest covers
        p.flags(rules, true, true, TunnelCounts(relayBytes = 1_024_000), 140_000)
        p.flags(rules, true, true, TunnelCounts(relayBytes = 1_536_000), 150_000)
        assertEquals((512_000L + 512_000) * 1000 / 130_000, p.carriedPerSecond)
    }

    @Test fun noCeilingAtZero() {
        val p = RelayPolicy()
        val rules = RelayRules(relay = true, ceilingKiB = 0)
        p.flags(rules, true, true, TunnelCounts(), 0)
        assertEquals(relay, p.flags(rules, true, true, TunnelCounts(exitBytes = 1L shl 40), 10_000))
    }
}
