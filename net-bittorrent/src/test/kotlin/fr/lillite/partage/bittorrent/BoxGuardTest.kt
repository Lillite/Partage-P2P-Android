package fr.lillite.partage.bittorrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** OPT-16: the pace of the calls, in front of a simulated box whose table holds a fixed number of entries. */
class BoxGuardTest {
    private val wanted = BoxGuard.Wanted(perSecond = 100, burst = 500, boost = 255, hurry = true)

    /** A box of [size] entries; unanswered calls stay two minutes; [answering] of the nodes answer on a calm line. */
    private class House(val size: Int, val guard: BoxGuard, val answering: Double = 0.8, var dht: Boolean = true, seed: Long = 7, var stock: Int = Int.MAX_VALUE, val late: Int = 0) {
        var now = 1_000_000L
        var called = 0L
        var peak = 0
        var fullSeconds = 0
        var pings = 0
        var down = false

        /** The setting, when [dht] only tells whether nodes are there to be asked. */
        var setting = true
        var pace = BoxGuard.Pace(100, 0)
        private val entries = ArrayDeque<Pair<Long, Int>>()
        private var seq = 0L

        /** Answers on their way, [late] ms after the question. */
        private val coming = ArrayDeque<Pair<Long, Long>>()
        private val known = BoxWitnesses<Long>()
        private val random = java.util.Random(seed)

        private fun deliver() {
            while (coming.isNotEmpty() && coming.first().first <= now) guard.nodes.answered(coming.removeFirst().second)
        }

        /** [peers]: how many are left to call. */
        fun second(wanted: BoxGuard.Wanted, peers: Int = 1_000_000) {
            now += 1000
            deliver()
            while (entries.isNotEmpty() && now - entries.first().first >= 120_000) entries.removeFirst()
            val calls = minOf(pace.perSecond, peers)
            called += calls
            entries.addLast(now to calls * 2)
            val used = entries.sumOf { it.second }
            peak = maxOf(peak, used)
            val full = used >= size
            if (full) {
                fullSeconds++
                entries.removeLast()
                entries.addLast(now to maxOf(0, calls * 2 - (used - size)))
            }
            if (dht) repeat(minOf(stock, (guard.pingsWanted + 1) / 2)) {
                stock--
                pings++
                guard.nodes.asked(++seq, now)
                if (!full && !down && random.nextDouble() < answering) {
                    coming.addLast(now + late to seq)
                    known.asked(seq, seq)
                    known.answered(seq, now)
                }
            }
            // their entries are already in the table: a full one does not silence them, a cut line does
            if (dht) known.take(guard.witnessesWanted / 2, now).forEach {
                guard.nodes.askedAgain(++seq, now)
                known.asked(seq, it)
                if (!down && random.nextDouble() < 0.95) {
                    guard.nodes.answered(seq)
                    known.answered(seq, now)
                }
            }
            deliver()
            pace = guard.step(now, called, 0, wanted.copy(dht = setting))
        }
    }

    @Test fun aSmallBoxIsReleasedAndItsLimitRemembered() {
        val guard = BoxGuard()
        val house = House(1_000, guard)
        repeat(20) { house.second(wanted.copy(hurry = false), peers = 0) }
        repeat(300) { house.second(wanted) }
        println("OPT-16 : box de 1 000, première fois : pleine ${house.fullSeconds} s, plafond retenu ${guard.memory.ceiling}")
        assertTrue("de la place pour le reste de la maison", guard.memory.ceiling in BoxGuard.MIN_CEILING..700)
        // the next start, on the same network, never fills it
        val again = House(1_000, BoxGuard(guard.memory))
        repeat(20) { again.second(wanted.copy(hurry = false), peers = 0) }
        repeat(300) { again.second(wanted) }
        assertEquals(0, again.fullSeconds)
    }

    /** The limit kept is worth the box: neither too much for the house, nor far under what it holds. */
    @Test fun theLimitKeptFitsTheBox() {
        for (size in listOf(1_000, 2_000, 3_000, 4_000, 6_000, 8_000)) {
            val guard = BoxGuard()
            val house = House(size, guard)
            repeat(20) { house.second(wanted.copy(hurry = false), peers = 0) }
            repeat(400) { house.second(wanted) }
            println("OPT-16 : box de $size, plafond retenu ${guard.memory.ceiling}")
            assertTrue("box de $size : ${guard.memory.ceiling}", guard.memory.ceiling in size / 4..size * 3 / 4)
        }
    }

    /** A long cut uses up the nodes never asked: the calls must not start again into a dead line. */
    @Test fun aLongCutWithoutNewNodesStaysQuiet() {
        val guard = BoxGuard()
        val house = House(100_000, guard)
        repeat(20) { house.second(wanted.copy(hurry = false), peers = 0) }
        repeat(30) { house.second(wanted) }
        house.down = true
        house.stock = 60
        repeat(20) { house.second(wanted) }
        repeat(120) {
            house.second(wanted)
            assertEquals(0, house.pace.perSecond)
        }
        house.down = false
        house.stock = Int.MAX_VALUE
        repeat(130) { house.second(wanted) }
        assertEquals(0, guard.memory.ceiling)
        assertTrue(house.pace.perSecond > 0 || house.guard.load > 5_000)
    }

    /** The DHT turned off later on: the ordinary pace comes back, as without it from the start. */
    @Test fun theDhtTurnedOffGivesTheOrdinaryPaceBack() {
        for (setting in listOf(false, true)) {
            val house = House(100_000, BoxGuard())
            repeat(8) { house.second(wanted) }
            house.dht = false
            house.setting = setting
            repeat(if (setting) 900 else 300) { house.second(wanted) }
            assertEquals("réglage $setting", 100, house.pace.perSecond)
        }
    }

    @Test fun withoutTheGuardTheSameBoxStaysFull() {
        val house = House(1_000, BoxGuard())
        repeat(300) {
            house.pace = BoxGuard.Pace(100, 0)
            house.second(wanted)
        }
        assertTrue("pleine ${house.fullSeconds} s", house.fullSeconds > 250)
    }

    @Test fun anOrdinaryBoxIsNeverFilled() {
        val house = House(16_384, BoxGuard())
        repeat(20) { house.second(wanted.copy(hurry = false), peers = 0) }
        repeat(600) { house.second(wanted) }
        assertEquals(0, house.fullSeconds)
        assertTrue("au plus ${BoxGuard.MAX_CAP} : ${house.peak}", house.peak <= BoxGuard.MAX_CAP + 1000)
    }

    @Test fun aKnownNetworkStartsAtFullPace() {
        val guard = BoxGuard()
        val first = House(16_384, guard)
        repeat(20) { first.second(wanted.copy(hurry = false), peers = 0) }
        assertTrue("prudent au premier essai : ${first.pace}", first.pace.perSecond <= 200)
        repeat(60) { first.second(wanted) }
        assertTrue("déjà prouvé : ${guard.memory}", guard.memory.proven >= 4_000)
        val again = House(16_384, BoxGuard(guard.memory))
        repeat(20) { again.second(wanted.copy(hurry = false), peers = 0) }
        again.second(wanted)
        assertEquals(500, again.pace.perSecond)
    }

    /** OPT-21: on a network never seen, the answers of the new nodes raise the load within seconds. */
    @Test fun aNewNetworkIsProvenWithinSeconds() {
        val house = House(100_000, BoxGuard())
        repeat(20) { house.second(wanted.copy(hurry = false), peers = 0) }
        var seconds = 0
        while (house.guard.memory.proven < 2_500 && seconds < 60) {
            house.second(wanted)
            seconds++
        }
        println("OPT-21 : 2 500 entrées prouvées en $seconds s")
        assertTrue("$seconds s", seconds <= 16)
        assertEquals(0, house.guard.memory.ceiling)
    }

    /** OPT-21: new nodes that fall silent hold the calls back at once, long before the verdict. */
    @Test fun silentNodesHoldTheCallsBackBeforeTheVerdict() {
        val guard = BoxGuard()
        val house = House(1_000, guard)
        repeat(20) { house.second(wanted.copy(hurry = false), peers = 0) }
        var seconds = 0
        while (house.fullSeconds == 0 && seconds++ < 60) house.second(wanted.copy(answerMs = 100))
        assertEquals("pleine", 1, house.fullSeconds)
        while (house.pace != BoxGuard.Pace(0, 0) && house.fullSeconds < 10) house.second(wanted.copy(answerMs = 100))
        println("OPT-21 : appels suspendus ${house.fullSeconds} s après le début du silence")
        assertTrue("${house.fullSeconds} s", house.fullSeconds <= 4)
        assertFalse("pas encore de verdict ni de doute : $guard", guard.saturated || "doute" in guard.toString())
    }

    /** OPT-21: a satellite or a loaded phone line answers late, which is not silence. */
    @Test fun aSlowLineIsNotHeldBack() {
        val quick = House(100_000, BoxGuard(), answering = 0.9)
        val slow = House(100_000, BoxGuard(), answering = 0.9, late = 2_200)
        for (house in listOf(quick, slow)) {
            val line = wanted.copy(answerMs = if (house === slow) 2_200 else 100)
            repeat(20) { house.second(line.copy(hurry = false), peers = 0) }
            repeat(30) { house.second(line) }
        }
        println("OPT-21 : après 30 s, ${quick.peak} entrées sur une ligne vive, ${slow.peak} sur une ligne lente")
        assertTrue("${slow.peak} contre ${quick.peak}", slow.peak > quick.peak / 2)
    }

    /** OPT-21: asking for the pace again, for each torrent resumed together, teaches nothing. */
    @Test fun askingForThePaceTeachesNothing() {
        val house = House(100_000, BoxGuard(), answering = 0.5)
        repeat(20) { house.second(wanted.copy(hurry = false), peers = 0) }
        repeat(5) { house.second(wanted) }
        val before = house.guard.toString()
        repeat(100) { house.guard.paceNow(house.now, wanted) }
        assertEquals(before, house.guard.toString())
    }

    /** Short or long, a cut is not the box's doing: nothing is remembered, and the calls go on once the line is back. */
    @Test fun anInternetCutIsNotBlamedOnTheBox() {
        for (seconds in listOf(4, 8, 10, 15, 20, 30, 45, 60, 100, 170, 175, 300)) {
            val guard = BoxGuard()
            val house = House(100_000, guard)
            repeat(20) { house.second(wanted.copy(hurry = false), peers = 0) }
            repeat(30) { house.second(wanted) }
            val known = guard.memory
            house.down = true
            repeat(seconds) {
                house.second(wanted)
                assertFalse("coupure de $seconds s", guard.saturated)
            }
            if (seconds in 15..100) assertEquals("aucun appel pendant la coupure", 0, house.pace.perSecond)
            house.down = false
            var called = 0
            repeat(130) {
                house.second(wanted)
                called += house.pace.perSecond
                assertFalse("après $seconds s", guard.saturated)
            }
            assertTrue("reprise après $seconds s : $called", called > 1_000)
            assertEquals(0, guard.memory.ceiling)
            assertTrue(guard.memory.proven >= known.proven)
        }
    }

    /** The DHT turned off in the middle of a doubt must not stop the calls for ever. */
    @Test fun aDoubtNobodyCanSettleEnds() {
        val guard = BoxGuard()
        val house = House(100_000, guard)
        repeat(20) { house.second(wanted.copy(hurry = false), peers = 0) }
        repeat(30) { house.second(wanted) }
        house.down = true
        repeat(9) { house.second(wanted) }
        assertEquals(0, house.pace.perSecond)
        house.dht = false
        repeat(40) { house.second(wanted) }
        assertFalse(guard.saturated)
        assertTrue("${house.pace}", house.pace.perSecond > 0)
    }

    /** Lines where only half of the nodes answer are common: chance alone must not stop the calls. */
    @Test fun aLineWithFewAnswersIsNotTakenForAFullBox() {
        for (seed in 1L..20L) {
            val guard = BoxGuard()
            val house = House(1_000_000, guard, answering = 0.5, seed = seed)
            repeat(20) { house.second(wanted.copy(hurry = false), peers = 0) }
            repeat(900) {
                house.second(wanted)
                assertFalse("tirage $seed", guard.saturated)
            }
            assertEquals(0, guard.memory.ceiling)
        }
    }

    /** Too few answers to tell anything: the pings, each an entry in the box's table, do not go on for ever. */
    @Test fun aBlindLineIsNotPingedForEver() {
        val house = House(100_000, BoxGuard(), answering = 0.2)
        repeat(1_200) { house.second(wanted) }
        assertTrue("${house.pings} questions en 20 min", house.pings < 400)
        assertTrue(house.pace.perSecond >= 100)
    }

    /** A healthy box used for long is asked a little more each time: the ordinary pace is never held back for good. */
    @Test fun aHealthyBoxEndsUpWithoutALimit() {
        val house = House(1_000_000, BoxGuard())
        repeat(4 * 3600) { house.second(wanted) }
        println("OPT-16 : après 4 h, au plus ${house.guard.memory.top}, rythme ${house.pace.perSecond}/s")
        assertEquals(100, house.pace.perSecond)
    }

    @Test fun aCutWithFewCallsChangesNothing() {
        val guard = BoxGuard()
        val house = House(100_000, guard)
        repeat(30) { house.second(wanted, peers = 0) }
        house.down = true
        repeat(30) { house.second(wanted, peers = 0) }
        assertFalse(guard.saturated)
        assertEquals(0, guard.memory.ceiling)
    }

    @Test fun withoutDhtTheOrdinaryPaceStaysAndTheFastOneIsBounded() {
        val house = House(100_000, BoxGuard(), dht = false)
        house.second(wanted)
        assertTrue(house.pace.perSecond in 101..500)
        repeat(30) { house.second(wanted) }
        assertEquals(100, house.pace.perSecond)
    }

    @Test fun seedingAloneKeepsTheOrdinaryPace() {
        val house = House(100_000, BoxGuard(BoxGuard.Memory(proven = 10_000)))
        repeat(20) { house.second(wanted.copy(hurry = false), peers = 0) }
        assertEquals(100, house.pace.perSecond)
    }

    @Test fun aCeilingUsedForLongWithoutASignGoesUp() {
        val guard = BoxGuard(BoxGuard.Memory(ceiling = 1_000))
        val house = House(100_000, guard)
        repeat(1_500) { house.second(wanted) }
        println("OPT-16 : plafond 1 000 devenu ${guard.memory.ceiling} en 25 min")
        assertTrue(guard.memory.ceiling in 1_200..2_000)
    }

    @Test fun aNewSessionStartsItsCountAgain() {
        val guard = BoxGuard()
        guard.step(1_000, 5_000, 10, wanted)
        guard.step(2_000, 5_100, 10, wanted)
        assertEquals(210, guard.load)
        guard.step(3_000, 20, 0, wanted)
        assertEquals(0, guard.load)
    }

    @Test fun withoutTheProtectionNothingIsHeldBack() {
        val house = House(1_000, BoxGuard())
        repeat(20) { house.second(wanted.copy(protect = false)) }
        assertEquals(BoxGuard.Pace(100, 255), house.pace)
        assertFalse(house.guard.saturated)
    }

    @Test fun eachNetworkKeepsItsOwnBoxAndAnOldCeilingIsForgotten() {
        val file = java.io.File.createTempFile("box", ".json")
        file.delete()
        file.deleteOnExit()
        var now = 1_000_000_000_000L
        val store = BoxMemory(file) { now }
        store.save("maison", BoxGuard.Memory(ceiling = 600))
        store.save("travail", BoxGuard.Memory(proven = 5_000))
        store.save(null, BoxGuard.Memory(proven = 9_000))
        val read = BoxMemory(file) { now }
        assertEquals(600, read.of("maison").ceiling)
        assertEquals(5_000, read.of("travail").proven)
        assertEquals(BoxGuard.Memory(), read.of("ailleurs"))
        assertEquals(BoxGuard.Memory(), read.of(null))
        assertFalse("aucun nom de réseau sur le disque", "maison" in file.readText())
        now += 8 * 86_400_000L
        assertEquals(listOf(0, 600), read.of("maison").let { listOf(it.ceiling, it.proven) })
        file.writeText("{abîmé")
        assertEquals(BoxGuard.Memory(), BoxMemory(file).of("maison"))
    }
}
