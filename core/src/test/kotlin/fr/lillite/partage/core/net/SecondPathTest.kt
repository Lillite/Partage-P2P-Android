package fr.lillite.partage.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** VT-T15: Wi-Fi and mobile data together: the rules, the limits, the share and the measure (lines P1 to P11, M9, M11, E3, E6). */
class SecondPathTest {
    private val ready = SecondPathFacts(on = true)

    @Test fun nothingHoldsItWhenAllIsWell() = assertNull(ready.hold())

    @Test fun eachRuleHoldsItAlone() {
        val cases = mapOf(
            SecondPathHold.OFF to ready.copy(on = false),
            SecondPathHold.KILL_SWITCH to ready.copy(killSwitch = true),
            SecondPathHold.VPN to ready.copy(vpn = true),
            SecondPathHold.WIFI_ONLY to ready.copy(wifiOnly = true),
            SecondPathHold.OWN_ROUTE to ready.copy(ownRoute = true),
            SecondPathHold.NO_WIFI to ready.copy(onWifi = false),
            SecondPathHold.ROAMING to ready.copy(roaming = true),
            SecondPathHold.DAY_LIMIT to ready.copy(dayFull = true),
            SecondPathHold.MONTH_LIMIT to ready.copy(monthFull = true),
            SecondPathHold.QUOTA to ready.copy(quotaFull = true),
            SecondPathHold.HOT to ready.copy(hot = true),
            SecondPathHold.BATTERY to ready.copy(batteryPercent = 19),
            SecondPathHold.DATA_SAVER to ready.copy(dataSaver = true),
            SecondPathHold.NOTHING to ready.copy(work = false),
        )
        cases.forEach { (hold, facts) -> assertEquals(hold, facts.hold()) }
        assertEquals("toutes les raisons sauf celles posées ailleurs", SecondPathHold.entries.toSet() - SecondPathHold.RESTING - SecondPathHold.NO_PEER - SecondPathHold.NO_MOBILE - SecondPathHold.TROUBLE, cases.keys)
    }

    @Test fun aVpnWinsOverEverythingThatFollows() {
        val all = SecondPathFacts(true, vpn = true, wifiOnly = true, onWifi = false, roaming = true, dayFull = true, hot = true, batteryPercent = 1, work = false)
        assertEquals(SecondPathHold.VPN, all.hold())
    }

    @Test fun theBatteryCountsOnlyWithoutTheCharger() {
        assertNull(ready.copy(batteryPercent = 5, charging = true).hold())
        assertNull(ready.copy(batteryPercent = 20).hold())
        assertNull("niveau inconnu", ready.copy(batteryPercent = -1).hold())
    }

    @Test fun afterHeatItWaitsBeforeComingBack() {
        val rest = SecondPathRest(restMs = 1_000)
        assertEquals(SecondPathHold.HOT, rest.step(SecondPathHold.HOT, 0))
        assertEquals(SecondPathHold.HOT, rest.step(SecondPathHold.HOT, 500))
        assertEquals("le délai part de la dernière chaleur", SecondPathHold.RESTING, rest.step(null, 1_400))
        assertEquals("un VPN se dit tout de suite", SecondPathHold.VPN, rest.step(SecondPathHold.VPN, 1_450))
        assertNull(rest.step(null, 1_500))
        assertEquals(SecondPathHold.WIFI_ONLY, rest.step(SecondPathHold.WIFI_ONLY, 1_600))
        assertNull("les autres raisons n'attendent pas", rest.step(null, 1_601))
        rest.step(SecondPathHold.BATTERY, 2_000)
        rest.forget()
        assertNull(rest.step(null, 2_001))
    }

    @Test fun theEngineSettingSaysTheNetworkItsAddressesAndTheCap() {
        assertEquals("4311812 46 50 200", SecondPath("4311812").setting)
        assertEquals("7 6 20 200", SecondPath("7", v4 = false, share = 20).setting)
        assertEquals("en repos", "7 46 0 200 10.1.2.3,2a01::5 2a02:1::9", SecondPath("7", share = 0, own = listOf("10.1.2.3", "2a01::5"), near = listOf("2a02:1::9")).setting)
        assertEquals("7 46 50 200 - 2a02:1::9", SecondPath("7", near = listOf("2a02:1::9")).setting)
        assertEquals("", SecondPath("7", v4 = false, v6 = false).setting)
        assertEquals("", SecondPath("").setting)
    }

    private var day = LocalDate.of(2026, 12, 30)

    @Test fun aNewDayAndANewMonthStartAtZero() {
        val b = MobileBudget { day }
        b.add(4_000_000)
        assertFalse(b.dayFull(5))
        b.add(1_000_000)
        assertTrue(b.dayFull(5))
        assertFalse("0 : pas de limite", b.dayFull(0) || b.monthFull(0))
        day = LocalDate.of(2026, 12, 31)
        assertFalse(b.dayFull(5))
        b.add(2_000_000)
        assertTrue("le mois garde les deux jours", b.monthFull(7))
        val again = MobileBudget(MobileBudget.State.of(b.now().toString())) { day }
        assertEquals("gardé après un redémarrage", b.now(), again.now())
        day = LocalDate.of(2027, 1, 1)
        assertEquals(MobileBudget.State("2027-01-01", 0, "2027-01", 0), again.now())
    }

    @Test fun aDamagedCountIsZero() = listOf("", "a b", "2026-12-31 x 2026-12 3").forEach { assertEquals(MobileBudget.State(), MobileBudget.State.of(it)) }

    @Test fun eachLimitIsToldOnce() {
        val n = LimitNotices()
        val now = MobileBudget.State("2026-12-31", 0, "2026-12", 0)
        assertFalse(n.shouldTell(null, now, 5, 50) || n.shouldTell(SecondPathHold.VPN, now, 5, 50))
        assertTrue(n.shouldTell(SecondPathHold.DAY_LIMIT, now, 5, 50))
        assertFalse(n.shouldTell(SecondPathHold.DAY_LIMIT, now, 5, 50))
        assertTrue(n.shouldTell(SecondPathHold.MONTH_LIMIT, now, 5, 50))
        assertFalse("gardé après un redémarrage", LimitNotices(n.saved()).shouldTell(SecondPathHold.MONTH_LIMIT, now, 5, 50))
        assertTrue("limite relevée puis atteinte de nouveau", n.shouldTell(SecondPathHold.DAY_LIMIT, now, 8, 50))
        assertTrue("autre jour", n.shouldTell(SecondPathHold.DAY_LIMIT, now.copy(day = "2027-01-01", month = "2027-01"), 8, 50))
        assertEquals("les mois passés sont oubliés", 1, n.saved().size)
    }

    @Test fun theFasterNetworkGetsMoreConnections() {
        val s = PathShare(everyMs = 10)
        assertFalse(s.step(0, 1_000_000, 10, 9_000_000, 10))
        assertFalse("pas avant le délai", s.step(5, 1_000_000, 10, 9_000_000, 10))
        assertTrue(s.step(10, 1_000_000, 10, 9_000_000, 10))
        assertEquals(55, s.share)
        repeat(20) { s.step(20L + it * 10, 1_000_000, 10, 9_000_000, 10) }
        assertEquals(PathShare.MOST, s.share)
        repeat(20) { s.step(300L + it * 10, 9_000_000, 10, 1_000_000, 10) }
        assertEquals(PathShare.LEAST, s.share)
        s.reset()
        assertEquals(PathShare.START, s.share)
    }

    @Test fun equalNetworksOrTooFewPeersChangeNothing() {
        val s = PathShare(everyMs = 10)
        s.step(0, 1, 10, 1, 10)
        assertFalse(s.step(10, 1_000_000, 10, 1_100_000, 10))
        assertFalse(s.step(20, 1_000_000, 10, 9_000_000, 4))
        assertFalse(s.step(30, 10, 10, 1_000, 10))
        assertEquals(PathShare.START, s.share)
    }

    /** [wifi] and [mobile] in bytes per second, one step a second; [hold] by second. */
    private fun measure(wifi: Long, mobile: Long, peers: Int = 20, hold: (Int) -> SecondPathHold? = { null }): PathGain.State {
        val g = PathGain(phaseMs = 60_000, settleMs = 15_000)
        g.start(0)
        assertTrue(g.wifiAlone)
        var total = 0L
        var second = 0L
        for (t in 1..121) {
            total += wifi
            if (!g.wifiAlone) {
                total += mobile
                second += mobile
            }
            g.step(t * 1_000L, total, second, hold(t), if (g.wifiAlone) 0 else peers)
        }
        return g.state
    }

    @Test fun theGainComparesOneMinuteWithTheOther() {
        val r = measure(1_000_000, 500_000) as PathGain.State.Done
        assertEquals(1_000_000, r.wifiRate)
        assertEquals(1_500_000, r.bothRate)
        assertEquals(500_000, r.mobileRate)
        assertEquals(50, r.gain)
    }

    @Test fun noGainIsSaidToo() = assertEquals(0, (measure(1_000_000, 0) as PathGain.State.Done).gain)

    @Test fun aHoldEndsTheMeasureWithItsReason() {
        assertEquals(PathGain.State.Stopped(SecondPathHold.VPN), measure(1_000_000, 1) { t -> SecondPathHold.VPN.takeIf { t > 70 } })
        assertEquals("aucune source", PathGain.State.Stopped(null), measure(10, 0))
        assertTrue("le réseau mobile met quelques secondes à venir", measure(1_000_000, 9) { t -> SecondPathHold.NO_MOBILE.takeIf { t < 70 } } is PathGain.State.Done)
        assertEquals(PathGain.State.Stopped(SecondPathHold.NO_MOBILE), measure(1_000_000, 9) { SecondPathHold.NO_MOBILE })
    }

    /** Hardly anybody was reached through the mobile data: nothing is concluded. */
    @Test fun tooFewMobilePeersConcludeNothing() = assertEquals(PathGain.State.Stopped(null, fewMobile = true), measure(1_000_000, 5, peers = 2))

    /** The phone slept: both ends of a minute are read at the same time. */
    @Test fun aMinuteSleptThroughConcludesNothing() {
        val g = PathGain()
        g.start(0)
        g.step(1_000, 1_000_000, 0, null, 0)
        g.step(90_000, 90_000_000, 0, null, 0)
        assertEquals(PathGain.State.Stopped(null), g.state)
    }

    @Test fun eachMinuteCountsDownOnItsOwn() {
        val g = PathGain()
        g.start(0)
        g.step(16_000, 1, 0, null, 0)
        g.step(20_000, 1, 0, null, 0)
        assertEquals(PathGain.State.Running(false, 40_000), g.state)
        g.step(60_000, 1, 0, null, 0)
        g.step(70_000, 1, 0, null, 0)
        assertEquals(PathGain.State.Running(true, 50_000), g.state)
    }

    /** P9: nobody answers for three minutes, the network is given back for ten. */
    @Test fun nobodyAnsweringGivesItBackForAWhile() {
        val p = SecondPathPatience(waitMs = 100, pauseMs = 1_000)
        assertFalse(p.step(0, true, 0) || p.step(90, true, 0) || p.step(95, true, 1) || p.step(100, true, 0))
        assertFalse("compté depuis la dernière personne", p.step(199, true, 0))
        assertTrue(p.step(200, true, 0) && p.step(1_199, false, 0))
        assertFalse(p.step(1_200, false, 0))
        p.step(1_300, true, 0)
        assertTrue(p.step(1_400, true, 0))
        p.forget()
        assertFalse(p.step(1_401, true, 0))
    }

    @Test fun anEngineRestartEndsTheMeasure() {
        val g = PathGain()
        g.start(0)
        g.step(16_000, 5_000_000, 0, null, 0)
        g.step(17_000, 10, 0, null, 0)
        assertEquals(PathGain.State.Stopped(null), g.state)
    }
}
