package fr.lillite.partage.ed2k

import org.dkf.jed2k.kad.KadRequestPace
import org.dkf.jed2k.protocol.kad.Kad2Ping
import org.dkf.jed2k.protocol.kad.Kad2Req
import org.dkf.jed2k.protocol.kad.Kad2SearchKeysReq
import org.dkf.jed2k.protocol.kad.Kad2SearchNotesReq
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Our Kad requests to one node stay within eMule's per-IP flood limits (PacketTracking.cpp). */
class KadRequestPaceTest {
    private val ip = 0x2D0B0102
    private val keys = Kad2SearchKeysReq()

    /** 3 keyword searches a minute: the 4th is held back, one more every 22 s (eMule's 20 s and 2 s for the way). */
    @Test fun threeKeywordSearchesAMinuteThenOneEvery20s() {
        val p = KadRequestPace()
        repeat(3) { assertTrue(p.allow(keys, ip, 1_000L + it)) }
        assertFalse(p.allow(keys, ip, 2_000L))
        assertEquals(1L, p.held.get())
        assertFalse(p.allow(keys, ip, 22_000L))
        assertTrue(p.allow(keys, ip, 23_100L))
        assertFalse(p.allow(keys, ip, 23_200L))
        // 70 s later all 3 are forgotten: 3 more
        repeat(3) { assertTrue(p.allow(keys, ip, 95_000L + it)) }
    }

    /** The harvest never takes a node's last allowed search of the minute: the user's search still goes. */
    @Test fun backgroundSearchesLeaveTheLastOneToTheUser() {
        val p = KadRequestPace()
        assertTrue(p.allow(keys, ip, 0L, true))
        assertTrue(p.allow(keys, ip, 1L, true))
        assertFalse(p.allow(keys, ip, 2L, true))
        assertTrue(p.allow(keys, ip, 3L, false))
        assertFalse(p.allow(keys, ip, 4L, false))
    }

    /** Each packet kind and each node has its own count; the packets not paced here (ping…) go as before. */
    @Test fun eachKindAndNodeApart() {
        val p = KadRequestPace()
        repeat(3) { p.allow(keys, ip, 0L) }
        assertFalse(p.allow(keys, ip, 1L))
        assertTrue(p.allow(keys, ip + 1, 1L))
        assertTrue(p.allow(Kad2SearchNotesReq(), ip, 1L))
        repeat(10) { assertTrue(p.allow(Kad2Req(), ip, 1L)) }
        assertFalse(p.allow(Kad2Req(), ip, 1L))
        repeat(20) { assertTrue(p.allow(Kad2Ping(), ip, 1L)) }
    }
}
