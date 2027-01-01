package org.dkf.jed2k

import org.dkf.jed2k.protocol.Endpoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** CX-66: which sources are called again at once after a change of network, and which are not. */
class NetworkChangePolicyTest {
    private val now = 1_000_000L
    private val policy = Policy(null)

    private fun source(i: Int, lostAgo: Long, next: Long = 0, fails: Int = 1, speed: Long = 0) =
        Peer(Endpoint.fromString("10.0.0.$i", 4662), true, 0).apply {
            lastConnected = now - lostAgo
            nextConnection = next
            failCount = fails
            runPeakSpeed = speed
            policy.addPeer(this)
        }

    @Test fun lostWithTheNetworkIsCalledAtOnceTheBestFirst() {
        source(1, 5_000, speed = 10)
        val best = source(2, 5_000, speed = 900)
        assertNull(policy.findConnectCandidate(now))
        policy.networkChanged(now, 30_000)
        assertSame(best, policy.findConnectCandidate(now))
        assertEquals(0, best.failCount)
    }

    @Test fun aQueuedSourceKeepsItsTime() {
        val queued = source(1, 5_000, next = now + 60_000)
        policy.networkChanged(now, 30_000)
        assertNull(policy.findConnectCandidate(now))
        assertEquals(1, queued.failCount)
    }

    @Test fun lostLongBeforeIsNotForgiven() {
        val old = source(1, 40_000, fails = 6)
        policy.networkChanged(now, 30_000)
        assertNull(policy.findConnectCandidate(now))
        assertEquals(6, old.failCount)
    }

    @Test fun aNetworkThatFlapsCallsOnceAMinute() {
        val p = source(1, 5_000)
        policy.networkChanged(now, 30_000)
        p.lastConnected = now + 3_000
        policy.networkChanged(now + 4_000, 30_000)
        assertNull(policy.findConnectCandidate(now + 4_000))
        p.lastConnected = now + 61_000
        policy.networkChanged(now + 62_000, 30_000)
        assertSame(p, policy.findConnectCandidate(now + 62_000))
        // called at 0 and 1 already: three in any ten minutes, never a fourth
        for ((minute, called) in listOf(3L to true, 5L to false, 10L to true, 12L to true, 13L to true, 14L to false)) {
            val t = now + minute * 60_000
            p.lastConnected = t - 1_000
            policy.networkChanged(t, 30_000)
            assertEquals("minute $minute", called, policy.findConnectCandidate(t) === p)
        }
    }
}
