package fr.lillite.partage.ed2k

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class RateControlTest {
    @Test fun crossLimitsFollowEmule() {
        assertEquals(3 * 3 * 1024L, CrossLimit.downCap(3 * 1024L))
        assertEquals("1:3", CrossLimit.ratio(3 * 1024L))
        assertEquals(4 * 8 * 1024L, CrossLimit.downCap(8 * 1024L))
        assertEquals("1:4", CrossLimit.ratio(8 * 1024L))
        assertEquals(0L, CrossLimit.downCap(10 * 1024L))
        assertEquals(0L, CrossLimit.downCap(0))
        assertNull(CrossLimit.ratio(50 * 1024L))
        assertEquals(5L, minLimit(0, 5)); assertEquals(5L, minLimit(5, 0)); assertEquals(3L, minLimit(5, 3)); assertEquals(0L, minLimit(0, 0))
    }

    @Test fun scheduleRules() {
        // Monday 8 Dec. 2026 is a Tuesday: check with known dates.
        val tue23 = LocalDateTime.of(2026, 12, 8, 23, 30)
        val wed01 = LocalDateTime.of(2026, 12, 9, 1, 0)
        val wed12 = LocalDateTime.of(2026, 12, 9, 12, 0)
        val night = ScheduleRule(name = "Nuit", days = 1 shl 1, startMinute = 23 * 60, endMinute = 7 * 60, downKiB = 0)
        assertTrue(night.matches(tue23))
        assertTrue("la nuit de mardi continue mercredi matin", night.matches(wed01))
        assertFalse(night.matches(wed12))
        val office = ScheduleRule(days = 0x1F, startMinute = 9 * 60, endMinute = 18 * 60, upKiB = 10, pause = false)
        assertTrue(office.matches(wed12))
        assertFalse(office.matches(LocalDateTime.of(2026, 12, 12, 12, 0))) // Saturday
        val allDay = ScheduleRule(days = 0x60, startMinute = 0, endMinute = 0, connections = 50)
        assertTrue(allDay.matches(LocalDateTime.of(2026, 12, 13, 3, 0)))
        assertEquals(office, Schedule.active(listOf(night, office), wed12))
        assertEquals(night, Schedule.active(listOf(night.copy(), office.copy(enabled = false)), wed01))
        val back = Schedule.decode(Schedule.encode(night))
        assertEquals(night, back)
        assertEquals("mar, 23:00 à 07:00 : réception illimitée", night.copy(name = "").describe())
        assertEquals("en semaine, 09:00 à 18:00 : envoi 10 Kio/s", office.describe())
    }

    @Test fun speedSenseBacksOffOnLatency() {
        val ss = SpeedSense()
        val c = RateConfig(speedSense = SpeedSenseMode.LATENCY, pingTolerance = 50)
        var l = 0L
        // Quiet line, upload uses its limit: the limit stays at the user's ceiling.
        repeat(10) { l = ss.step(SpeedSenseMode.LATENCY, c, 100_000, 95_000, 20, null) }
        assertEquals(100_000L, l)
        // Bufferbloat: latency jumps, the limit drops.
        repeat(5) { l = ss.step(SpeedSenseMode.LATENCY, c, 100_000, 95_000, 400, null) }
        assertTrue("devrait baisser : $l", l < 50_000)
        val low = l
        // Quiet again and the limit is used: it climbs back.
        repeat(10) { l = ss.step(SpeedSenseMode.LATENCY, c, 100_000, l, 25, null) }
        assertTrue("devrait remonter : $low -> $l", l > low)
        // Never below the floor.
        repeat(100) { l = ss.step(SpeedSenseMode.LATENCY, c, 100_000, 95_000, null, null) }
        assertEquals(3 * 1024L, l)
    }

    @Test fun nafcLeavesRoomForOtherApps() {
        val ss = SpeedSense()
        val c = RateConfig(speedSense = SpeedSenseMode.DEVICE)
        var l = 0L
        // Device sends 80 KB/s, eMule 20 of them: others use 60, eMule gets 40 of the 100.
        repeat(20) { l = ss.step(SpeedSenseMode.DEVICE, c, 100_000, 20_000, null, 80_000) }
        assertTrue("$l", l in 39_000..41_000)
        assertEquals(60_000L, ss.otherUp)
    }
}
