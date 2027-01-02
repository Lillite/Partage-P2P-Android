package fr.lillite.partage.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** VT-T15: the phone, the engine and the limits together, second by second, with a phone made of variables. */
class SecondPathPilotTest {
    private var facts = SecondPathFacts(on = true)
    private var limits = 5 to 50
    private var now = 0L
    private val troubles = mutableListOf<String>()
    private var day = LocalDate.of(2026, 12, 31)
    private val log = mutableListOf<String>()
    private var saved = MobileBudget.State()
    private val told = mutableListOf<SecondPathHold>()

    private val engine = object : SecondPathEngine {
        override var counts = SecondPathEngine.Counts(peers = 10, totalPeers = 20)
        var path: SecondPath? = null
        var broken = false
        override fun use(path: SecondPath?) {
            if ((path == null) != (this.path == null)) log += if (path == null) "moteur sans" else "moteur avec"
            if (path != null && broken) error("moteur en panne")
            this.path = path
        }

        /** One second of traffic on each side, as the second network carries only when in use. */
        fun carry(wifi: Long, mobile: Long) {
            val m = if ((path?.share ?: 0) > 0) mobile else 0
            counts = counts.copy(received = counts.received + m, totalReceived = counts.totalReceived + wifi + m)
        }
    }

    private val phone = object : MobileNetwork {
        var asked = false
        var given: SecondPath? = SecondPath("77")
        override val path get() = given.takeIf { asked }
        override fun request() {
            if (!asked) log += "demandé"
            asked = true
        }

        override fun release() {
            if (asked) log += "rendu"
            asked = false
        }
    }

    private val pilot = SecondPathPilot(
        { facts }, { limits }, engine, phone, MobileBudget { day }, save = { s, _ -> saved = s }, tell = { told += it }, clock = { now },
        rest = SecondPathRest(60_000), trouble = { troubles += it.message.orEmpty() },
    )

    private fun run(seconds: Int, wifi: Long = 1_000_000, mobile: Long = 0) = repeat(seconds) {
        now += 1_000
        engine.carry(wifi, mobile)
        pilot.step()
    }

    private val hold get() = pilot.state.value.hold

    /** P1, P9. */
    @Test fun offNothingIsAskedOfThePhone() {
        facts = SecondPathFacts(on = false)
        run(3)
        assertEquals(SecondPathHold.OFF, hold)
        assertTrue(log.isEmpty())
    }

    /** P9: asked for only when it has work, given back after. */
    @Test fun theMobileNetworkIsAskedForOnlyDuringADownload() {
        facts = facts.copy(work = false)
        run(2)
        assertFalse(phone.asked)
        facts = facts.copy(work = true)
        phone.given = null
        run(2)
        assertEquals(SecondPathHold.NO_MOBILE, hold)
        assertNull(engine.path)
        phone.given = SecondPath("77")
        run(1)
        assertNull(hold)
        assertEquals("77", engine.path!!.network)
        facts = facts.copy(work = false)
        run(1)
        assertEquals(listOf("demandé", "moteur avec", "moteur sans", "rendu"), log)
    }

    /** P2, P3, P5 to P8, P10: whatever the reason, the engine lets go first, in the same step. */
    @Test fun anyRuleCutsItAtOnce() {
        val rules = listOf<SecondPathFacts.() -> SecondPathFacts>(
            { copy(vpn = true) }, { copy(killSwitch = true) }, { copy(wifiOnly = true) }, { copy(onWifi = false) }, { copy(roaming = true) },
            { copy(ownRoute = true) }, { copy(dataSaver = true) }, { copy(quotaFull = true) }, { copy(on = false) }, { copy(hot = true) },
        )
        for (rule in rules) {
            facts = SecondPathFacts(on = true)
            run(1)
            assertNull(hold)
            log.clear()
            facts = facts.rule()
            pilot.step()
            assertEquals("${facts.hold()}", listOf("moteur sans", "rendu"), log)
            assertEquals(facts.hold(), hold)
        }
    }

    /** P11. */
    @Test fun afterHeatItRestsBeforeAskingAgain() {
        run(1)
        facts = facts.copy(hot = true)
        run(1)
        facts = facts.copy(hot = false)
        run(59)
        assertEquals(SecondPathHold.RESTING, hold)
        assertFalse(phone.asked)
        run(1)
        assertNull(hold)
    }

    /** P4, E6. */
    @Test fun theDailyLimitStopsItSaysSoOnceAndTheNextDayItComesBack() {
        run(1)
        run(4, mobile = 1_000_000)
        assertNull(hold)
        run(5, mobile = 1_000_000)
        assertEquals(SecondPathHold.DAY_LIMIT, hold)
        assertNull(engine.path)
        assertEquals(listOf(SecondPathHold.DAY_LIMIT), told)
        assertEquals(5_000_000, saved.dayBytes)
        day = day.plusDays(1)
        run(1)
        assertNull(hold)
        assertEquals(0, pilot.state.value.used.dayBytes)
    }

    @Test fun theMonthlyLimitToo() {
        limits = 0 to 3
        run(9, mobile = 1_000_000)
        assertEquals(SecondPathHold.MONTH_LIMIT, hold)
        assertEquals(listOf(SecondPathHold.MONTH_LIMIT), told)
        limits = 0 to 0
        run(9, mobile = 1_000_000)
        assertNull("sans limite", hold)
    }

    @Test fun anEngineStartedAgainLosesNoCountAndCountsNothingTwice() {
        limits = 0 to 0
        run(1)
        run(3, mobile = 1_000)
        assertEquals(3_000, saved.dayBytes)
        engine.counts = SecondPathEngine.Counts(received = 200, sent = 100, totalReceived = 500)
        pilot.step()
        assertEquals(3_300, saved.dayBytes)
        run(1, mobile = 1_000)
        assertEquals(4_300, saved.dayBytes)
        assertEquals("pour l'historique du trafic", 4_200L to 100L, pilot.carried)
        pilot.step()
        assertEquals("ne recule jamais", 4_200L to 100L, pilot.carried)
    }

    /** E2. */
    @Test fun eachNetworkHasItsOwnRate() {
        limits = 0 to 0
        run(10, wifi = 2_000_000, mobile = 700_000)
        assertEquals(2_000_000, pilot.state.value.wifiRate)
        assertEquals(700_000, pilot.state.value.mobileRate)
    }

    /** E3: the first minute goes without the mobile network, the second with it. */
    @Test fun theGainIsMeasuredWithoutThenWith() {
        limits = 0 to 0
        run(2, mobile = 500_000)
        assertTrue(pilot.measure())
        assertEquals("en repos, ses adresses gardées", 0, engine.path!!.share)
        assertTrue("gardé pour la seconde minute", phone.asked)
        run(125, mobile = 500_000)
        val g = pilot.state.value.gain as PathGain.State.Done
        assertEquals(50, g.gain)
        assertTrue("reprend ensuite", engine.path!!.share > 0)
        facts = facts.copy(vpn = true)
        assertFalse("rien à mesurer sous un VPN", pilot.measure())
    }

    /** P9. */
    @Test fun nobodyAnsweringGivesTheNetworkBackUntilAMeasureIsAsked() {
        engine.counts = SecondPathEngine.Counts(peers = 0, totalPeers = 20)
        run(178)
        assertNull(hold)
        run(5)
        assertEquals(SecondPathHold.NO_PEER, hold)
        assertEquals(listOf("demandé", "moteur avec", "moteur sans", "rendu"), log)
        assertTrue(pilot.measure())
        assertTrue(phone.asked)
    }

    /** P1: a step that fails leaves the mobile data, says so once, and the next good one comes back. */
    @Test fun aFailureGivesTheNetworkBackAndIsToldOnce() {
        run(1)
        engine.broken = true
        run(3)
        assertEquals(SecondPathHold.TROUBLE, hold)
        assertNull(engine.path)
        assertFalse(phone.asked)
        assertEquals(listOf("moteur en panne"), troubles)
        engine.broken = false
        log.clear()
        run(50)
        assertTrue("une minute de calme", log.isEmpty())
        run(10)
        assertNull(hold)
        engine.broken = true
        run(1)
        facts = facts.copy(on = false)
        pilot.switched()
        assertEquals("éteint à la main : dit aussitôt", SecondPathHold.OFF, hold)
    }

    /** M11. */
    @Test fun theShareReachesTheEngine() {
        limits = 0 to 0
        engine.counts = SecondPathEngine.Counts(peers = 10, totalPeers = 20)
        run(25, wifi = 500_000, mobile = 5_000_000)
        assertTrue("${engine.path}", engine.path!!.share > PathShare.START)
        assertEquals(engine.path!!.share, pilot.state.value.share)
        phone.given = SecondPath("78")
        run(1)
        assertEquals("autre réseau mobile", PathShare.START, engine.path!!.share)
    }
}
