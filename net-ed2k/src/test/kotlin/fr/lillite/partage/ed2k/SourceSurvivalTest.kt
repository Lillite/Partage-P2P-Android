package fr.lillite.partage.ed2k

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** AE-6 and the eMule part of BD-13: what sources of each origin bring, and how long they last. */
class SourceSurvivalTest {
    @get:Rule val folder = TemporaryFolder()

    private val hour = 3_600_000L
    private val day = 24 * hour
    private val start = 1_800_000_000_000L
    private val awake = 50 * hour

    /** eMule started at [at]; the machine's running time goes on from one run to the next, [asleep] left out. */
    private inner class Run(var at: Long, val id: String = "f") {
        val survival = SourceSurvival(folder.root)
        var asleep = 0L
        val running get() = awake + (at - start) - asleep
        private val said = HashMap<String, SourceSurvival.Sighting>()

        fun answer(address: String) {
            said[address] = SourceSurvival.Sighting(running)
        }

        fun known(address: String) {
            said[address] = SourceSurvival.Sighting(0)
        }

        fun look(active: Boolean = true) = survival.look(id, said, at, running, active)

        /** Time goes by, looked at every five minutes as the engine does. */
        fun during(ms: Long, active: Boolean = true, sleep: Long = 0) {
            val until = at + ms
            while (at < until) {
                at += STEP + sleep
                asleep += sleep
                look(active)
            }
        }

        fun age(days: Int) = survival.ages().first { it.days == days }.let { it.asked to it.back }
    }

    @Test fun aSilenceEndedByAnAnswerCountsForEveryAgeItReached() {
        Run(start).apply {
            answer("1.1.1.1:1")
            answer("2.2.2.2:2")
            look()
        }
        // eight days later, after a restart: one answers, the other does not
        val r = Run(start + 8 * day)
        r.known("1.1.1.1:1")
        r.known("2.2.2.2:2")
        r.look()
        r.answer("1.1.1.1:1")
        r.during(3 * hour)
        assertEquals(listOf(2 to 1, 2 to 1, 2 to 1, 0 to 0, 0 to 0), r.survival.ages().map { it.asked to it.back })
        assertTrue("annoncé comme un minimum", r.survival.ages().all { it.minimum })
        r.during(day / 2)
        assertEquals("chaque silence une seule fois", 2 to 1, r.age(7))
        // the silent one comes back in the end
        r.answer("2.2.2.2:2")
        r.look()
        assertEquals(2 to 2, r.age(7))
    }

    @Test fun shortRunsCountNeitherSilencesNorAnswers() {
        Run(start).apply {
            answer("1.1.1.1:1")
            answer("2.2.2.2:2")
            look()
        }
        val r = Run(start + 4 * day)
        r.known("2.2.2.2:2")
        r.answer("1.1.1.1:1")
        r.during(hour)
        assertEquals(0 to 0, r.age(3))
        r.during(2 * hour)
        assertEquals(2 to 1, r.age(3))
    }

    /** jed2k drops a source that no longer answers within hours: it must still count as silent. */
    @Test fun deadSourcesDroppedFromTheListCount() {
        Run(start).apply {
            repeat(10) { answer("1.1.1.$it:1") }
            look()
        }
        val r = Run(start + 2 * day)
        r.answer("1.1.1.0:1")
        r.during(3 * hour)
        assertEquals("une sur dix, pas une sur une", 10 to 1, r.age(1))
    }

    @Test fun anAnswerWaitingOutlivesTheApp() {
        Run(start).apply {
            answer("1.1.1.1:1")
            look()
        }
        Run(start + 4 * day).apply {
            answer("1.1.1.1:1")
            during(hour)
        }
        val r = Run(start + 4 * day + 2 * hour)
        r.during(3 * hour)
        assertEquals(1 to 1, r.age(3))
    }

    @Test fun aWrongClockCountsNothing() {
        Run(start).apply {
            answer("1.1.1.1:1")
            look()
        }
        // without its date, then forty days ahead for one hour
        Run(1_000_000).apply { during(3 * hour) }
        Run(start + 40 * day).apply { during(hour) }
        val r = Run(start + hour)
        r.answer("1.1.1.1:1")
        r.during(3 * hour)
        assertTrue(r.survival.ages().all { it.asked == 0 })
        r.during(day)
        assertEquals("la source est encore suivie", 1 to 0, r.age(1))
        // set forward by ten days while running
        r.at += 10 * day
        r.asleep += 10 * day
        r.look()
        assertEquals("pas compté tout de suite", 0 to 0, r.age(7))
    }

    @Test fun aPauseOrNoNetworkIsNotASilence() {
        Run(start).apply {
            answer("1.1.1.1:1")
            look()
        }
        val r = Run(start + 4 * day)
        r.known("1.1.1.1:1")
        r.during(day, active = false)
        assertEquals(0 to 0, r.age(3))
        r.during(hour)
        assertEquals("reprise trop récente pour l'avoir recontactée", 0 to 0, r.age(3))
        r.during(2 * hour)
        assertEquals(1 to 0, r.age(3))
    }

    /** The machine's running time stops while the phone sleeps: the date worked out of it moves, the source did not answer. */
    @Test fun aSleepingPhoneMakesNoAnswer() {
        val r = Run(start)
        r.answer("1.1.1.1:1")
        r.look()
        r.during(4 * day, sleep = 25 * 60_000L)
        assertEquals(1 to 0, r.age(1))
        assertEquals(1 to 0, r.age(3))
    }

    @Test fun moreSourcesThanFollowedAreNotCountedAgain() {
        val r = Run(start)
        repeat(1_500) { r.answer("1.1.${it / 250}.${it % 250}:1") }
        r.look()
        r.during(26 * hour)
        assertEquals(1_000 to 0, r.age(1))
    }

    @Test fun anOpenConnectionIsNotSilent() {
        val s = SourceSurvival(folder.root)
        fun during(looks: IntRange, connected: Boolean) = looks.forEach { i ->
            s.look("f", mapOf("1.1.1.1:1" to SourceSurvival.Sighting(awake, connected)), start + i * STEP, awake + i * STEP, active = true)
        }
        // open for two days, then closed: the silence starts there
        during(0..576, connected = true)
        during(577..700, connected = false)
        assertEquals(0, s.ages().first().asked)
        during(701..900, connected = false)
        assertEquals(1, s.ages().first().asked)
    }

    @Test fun totalsOutliveTheDownloadAndNoAddressIsWritten() {
        val r = Run(start)
        r.answer("91.121.14.7:4662")
        r.look()
        r.during(26 * hour)
        val written = folder.root.listFiles().orEmpty().filter { it.name != "sel" }.joinToString("") { it.readText() }
        assertTrue(written.isNotEmpty() && "91.121" !in written)
        r.survival.keepOnly(setOf("f"))
        assertTrue(folder.root.resolve("f.src").isFile)
        r.survival.keepOnly(setOf("autre"))
        assertEquals(setOf("totaux.txt", "sel"), folder.root.list()?.toSet())
        assertEquals(1, SourceSurvival(folder.root).ages().first().asked)
    }

    @Test fun damagedFilesAreHarmless() {
        folder.root.resolve("f.src").writeText("n'importe quoi\n1.1.1.1:1 abc 0\n")
        folder.root.resolve("totaux.txt").writeText("1 x\n")
        val r = Run(start)
        r.known("1.1.1.1:1")
        r.during(3 * hour)
        assertTrue(r.survival.ages().all { it.asked == 0 && it.back == 0 })
    }

    @Test fun everyOriginOfASourceCounts() {
        fun source(port: Int, reached: Boolean, vararg o: SourceOrigin) = SourceInfo(
            address = "1.1.1.1", port = port, client = null, userHash = null, origins = o.toList(), connected = false, downRate = 0, downloaded = 0, parts = null,
            totalParts = 1, queueRank = 0, queueFull = false, noNeededParts = false, obfuscation = false, lowId = false, a4af = false, failures = 0, lastSeen = 0, reached = reached,
        )
        val tally = SourceTally.of(listOf(source(1, true, SourceOrigin.SERVER, SourceOrigin.KAD), source(2, false, SourceOrigin.KAD), source(3, true, SourceOrigin.KAD), source(1, false, SourceOrigin.KAD)))
        assertEquals(listOf(SourceTally(SourceOrigin.SERVER, 1, 1, 0, 0), SourceTally(SourceOrigin.KAD, 3, 2, 2, 1)), tally)
    }

    /** jed2k dates what answers now by the machine's running time, and what it read back by the calendar. */
    @Test fun bothClocksGiveTheSameDate() {
        val now = System.currentTimeMillis()
        val running = org.dkf.jed2k.Time.currentTimeHiRes()
        assertEquals(now - 60_000, answeredAt(running - 60_000, now, running))
        assertEquals(now - 60_000, answeredAt(now - 60_000, now, running))
        assertEquals(0, answeredAt(0, now, running))
    }

    private companion object {
        const val STEP = 300_000L
    }
}
