package fr.lillite.partage.core

import fr.lillite.partage.core.ResumeReport.Cause
import fr.lillite.partage.core.ResumeReport.Reason
import fr.lillite.partage.core.net.InternetCheck
import fr.lillite.partage.core.net.NoInternet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** PN-20 to PN-23 and PN-29: the decisions taken after a crash, a dying battery, a Wi-Fi without Internet. */
class ApresUnePanneTest {
    private val min = 60_000L
    private fun CrashStreak.crash(at: Long, version: Long = 1) = next(1, at, version)

    @Test fun `one isolated crash changes nothing, a second close one pauses, a third opens the rescue page`() {
        val (one, first) = CrashStreak(version = 1).crash(100 * min)
        assertEquals(StartMode.NORMAL, first)
        val (two, second) = one.crash(102 * min)
        assertEquals(StartMode.CAREFUL, second)
        val (three, third) = two.crash(103 * min)
        assertEquals(StartMode.RESCUE, third)
        // the page stays until the user chooses, whatever closes it
        assertEquals(StartMode.RESCUE, three.next(0, 200 * min, 1).second)
    }

    @Test fun `opening the app again without a new crash does not pause again`() {
        val two = CrashStreak(2, 100 * min, 1)
        assertEquals(StartMode.NORMAL, two.next(0, 101 * min, 1).second)
        assertEquals(StartMode.RESCUE, two.next(0, 101 * min, 1).first.crash(102 * min).second)
    }

    @Test fun `a day or a new version ends the row, a clock that goes back does not`() {
        val three = CrashStreak(3, 100 * min, 1)
        assertEquals(StartMode.NORMAL, three.next(0, 100 * min + CrashStreak.FORGOTTEN_MS, 1).second)
        assertEquals(StartMode.NORMAL, three.next(1, 101 * min, 2).second)
        assertEquals(StartMode.RESCUE, three.next(0, 1, 1).second)
    }

    @Test fun `the choice of the rescue page is used once, and one more crash brings the page back`() {
        val (after, mode) = CrashStreak(5, 100 * min, 1).next(0, 101 * min, 1, asked = StartMode.OFFLINE)
        assertEquals(StartMode.OFFLINE, mode)
        assertEquals(StartMode.RESCUE, after.crash(102 * min).second)
        // it crashed at once: the choice is not taken a second time
        assertEquals(StartMode.RESCUE, after.next(1, 102 * min, 1, asked = StartMode.OFFLINE).second)
    }

    @Test fun `why the networks stopped`() {
        val on = ResumeReport.Mark(true, "a", 1)
        assertEquals(Cause.CRASH, ResumeReport.causeOf(on, "a", 1, crashed = true))
        assertEquals(Cause.PHONE_OFF, ResumeReport.causeOf(on, "b", 1, crashed = false))
        assertEquals(Cause.STOPPED, ResumeReport.causeOf(on, "a", 1, crashed = false))
        assertNull(ResumeReport.causeOf(on, "a", 2, crashed = false))
        assertNull(ResumeReport.causeOf(on.copy(running = false), "b", 1, crashed = false))
    }

    @Test fun `what goes on, what waits and why`() {
        val states = listOf(TransferState.DOWNLOADING, TransferState.STALLED, TransferState.SEEDING, TransferState.PAUSED, TransferState.FINISHED, TransferState.ERROR)
        val r = ResumeReport.of(Cause.CRASH, 5, states, started = true, online = true, careful = 1, held = 0)
        assertEquals(3, r.resumed)
        assertEquals(mapOf(Reason.CAREFUL to 1, Reason.ERROR to 1), r.waiting)
        val offline = ResumeReport.of(Cause.CRASH, 5, states, started = true, online = false, careful = 0, held = 2)
        assertEquals(0, offline.resumed)
        assertEquals(mapOf(Reason.NO_INTERNET to 3, Reason.HELD to 2, Reason.ERROR to 1), offline.waiting)
        assertEquals(setOf(Reason.NETWORKS_OFF), ResumeReport.of(Cause.STOPPED, 0, states.take(1), false, false, 0, 0).waiting.keys)
    }

    @Test fun `a login page is said at once, a silent network after a while and never while data comes`() {
        val c = InternetCheck()
        c.changed(validated = false, portal = true, vpn = false, now = 1_000)
        assertEquals(NoInternet.LOGIN, c.state(1_000, receiving = false))
        assertNull(c.state(1_000, receiving = true))
        c.changed(validated = true, portal = false, vpn = false, now = 2_000)
        assertNull(c.state(60_000, receiving = false))
        c.changed(validated = false, portal = false, vpn = false, now = 60_000)
        c.changed(validated = false, portal = false, vpn = false, now = 70_000) // Android repeats itself: the wait goes on
        assertNull(c.state(79_000, receiving = false))
        assertEquals(NoInternet.SILENT, c.state(80_000, receiving = false))
        assertNull(c.state(80_000, receiving = true))
        c.lost()
        assertNull(c.state(200_000, receiving = false))
    }

    @Test fun `a VPN that Android cannot check is not a network without Internet`() {
        val c = InternetCheck()
        c.changed(validated = false, portal = false, vpn = true, now = 0)
        assertNull(c.state(600_000, receiving = false))
    }

    @Test fun `a dying battery asks for a save once at each step`() {
        val b = BatteryAlarm()
        assertEquals(listOf(5, 3, 2, 1), (20 downTo 0).filter { b.due(it, charging = false) })
        assertFalse(b.due(1, charging = true))
        assertTrue(b.due(4, charging = false))
        assertFalse(b.due(4, charging = false))
    }
}
