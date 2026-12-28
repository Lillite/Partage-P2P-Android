package fr.lillite.partage.bittorrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * OPT-3 on a simulated line: an uplink of [capacity] behind a modem queue of [bufferMs]
 * (bufferbloat, as on ADSL and 4G boxes). Seeding would send far more than the line takes.
 * Without the controller the queue stays full and every round trip waits behind it.
 */
class AutoUploadTest {
    private class Line(var capacity: Int, val bufferMs: Int = 2000, val baseRtt: Int = 40) {
        var queue = 0.0
        val rtt: Int get() = baseRtt + (queue * 1000 / capacity).toInt()
        /** One tenth of a second: what [limit] (0 = none) lets through for a demand of [demand]; returns the rate accepted. */
        fun tick(limit: Int, demand: Int): Double {
            val dt = 0.1
            val offered = (if (limit > 0) minOf(limit, demand) else demand) * dt
            val room = capacity * bufferMs / 1000.0 - queue + capacity * dt
            val accepted = minOf(offered, room)
            queue = maxOf(0.0, queue + accepted - capacity * dt)
            return accepted / dt
        }
    }

    private class Run(val rtts: List<Int>, val uploads: List<Double>)

    /** [seconds] of seeding, a step every 2 s as in the engine; [auto] = controller on. */
    private fun simulate(line: Line, auto: AutoUpload?, seconds: Int, demand: Int, download: Int = 0, downloadDelay: (Int) -> Int = { 0 }, change: ((Int) -> Unit)? = null): Run {
        val rnd = Random(3)
        val rtts = ArrayList<Int>(); val ups = ArrayList<Double>()
        var limit = 0; var sent = 0.0
        for (t in 0 until seconds * 10) {
            change?.invoke(t / 10)
            sent += line.tick(limit, demand)
            if (t % 20 == 19) {
                val rate = sent / 20; sent = 0.0
                val rtt = line.rtt + downloadDelay(t / 10) + rnd.nextInt(-5, 6)
                rtts += rtt; ups += rate
                if (auto != null) limit = auto.step(t * 100L, rtt, rate.toInt(), download)
            }
        }
        return Run(rtts, ups)
    }

    private fun List<Int>.median() = sorted()[size / 2]

    @Test fun keepsTheLineResponsiveAndStillShares() {
        val capacity = 125_000 // 1 Mbit/s
        val without = simulate(Line(capacity), null, 300, demand = 10 * capacity)
        val auto = AutoUpload()
        val with = simulate(Line(capacity), auto, 300, demand = 10 * capacity)
        val lastWithout = without.rtts.takeLast(60); val lastWith = with.rtts.takeLast(60)
        val share = with.uploads.takeLast(60).average() / capacity
        println("OPT-3 : délai médian ${lastWithout.median()} ms sans, ${lastWith.median()} ms avec ; envoi à ${"%.0f".format(share * 100)} % de la ligne ; limite ${auto.limit / 1024} Kio/s")
        assertTrue("sans contrôle, la file du modem reste pleine", lastWithout.median() > 1500)
        assertTrue("délai médian ${lastWith.median()} ms", lastWith.median() < 40 + 200)
        assertTrue("on partage encore : ${share * 100} %", share >= 0.7)
    }

    @Test fun leavesAFreeLineAlone() {
        val auto = AutoUpload()
        simulate(Line(125_000), auto, 300, demand = 60_000)
        assertEquals(0, auto.limit)
    }

    @Test fun followsALineThatSlowsDown() {
        val auto = AutoUpload()
        val line = Line(250_000)
        val run = simulate(line, auto, 400, demand = 2_000_000) { s -> if (s == 200) line.capacity = 60_000 }
        val after = run.rtts.takeLast(50)
        println("OPT-3 : après une ligne passée de 2 Mbit/s à 480 kbit/s, délai médian ${after.median()} ms, limite ${auto.limit / 1024} Kio/s")
        assertTrue("délai médian ${after.median()} ms", after.median() < 40 + 250)
        assertTrue("limite ${auto.limit}", auto.limit in 16 * 1024..70_000)
    }

    @Test fun neverBelowTheFloor() {
        val auto = AutoUpload(floor = 16 * 1024)
        var now = 0L
        auto.step(now, 40, 1000) // a quiet moment: baseline 40 ms
        repeat(50) { now += 2000; auto.step(now, 3000, 20_000) }
        assertEquals(16 * 1024, auto.limit)
    }

    /** OPT-12: the box's queue is filled by what we receive, not by what we send: the upload is left alone. */
    @Test fun aDelayMadeByTheDownloadDoesNotCutTheUpload() {
        val auto = AutoUpload()
        val run = simulate(Line(1_000_000), auto, 600, demand = 700_000, download = 35_000_000, downloadDelay = { s -> if (s > 10) 240 else 0 })
        val mean = run.uploads.average()
        println("OPT-12 : envoi moyen ${(mean / 1024).toInt()} Kio/s sur ${700_000 / 1024} demandés, limite ${auto.limit}")
        assertTrue("envoi moyen $mean", mean >= 0.85 * 700_000)
        assertEquals("rien ne reste limité", 0, auto.limit)
    }

    /** OPT-12: downloading does not hide an uplink that really chokes: the queue still empties. */
    @Test fun aChokedUplinkIsStillCutWhileDownloading() {
        val auto = AutoUpload()
        val run = simulate(Line(125_000), auto, 300, demand = 1_250_000, download = 2_000_000)
        assertTrue("délai médian ${run.rtts.takeLast(60).median()} ms", run.rtts.takeLast(60).median() < 40 + 200)
        assertTrue("envoi ${run.uploads.takeLast(60).average()}", run.uploads.takeLast(60).average() >= 0.7 * 125_000)
    }

    /** OPT-12: both at once: the modem's own queue empties, and the upload does not end at the floor. */
    @Test fun bothDelaysTogetherKeepAUsefulUpload() {
        val auto = AutoUpload()
        val run = simulate(Line(125_000), auto, 600, demand = 1_250_000, download = 2_000_000, downloadDelay = { s -> if (s > 10) 240 else 0 })
        val last = run.rtts.takeLast(150).median()
        val share = run.uploads.takeLast(150).average() / 125_000
        println("OPT-12 : deux files à la fois, délai médian $last ms, envoi à ${(share * 100).toInt()} % de la ligne")
        assertTrue("délai médian $last ms", last < 1_000)
        assertTrue("envoi à ${share * 100} %", share >= 0.4)
    }

    /** OPT-12: a slower line while downloading is still followed. */
    @Test fun aLineThatSlowsDownWhileDownloadingIsFollowed() {
        val auto = AutoUpload()
        val line = Line(250_000)
        val run = simulate(line, auto, 500, demand = 2_000_000, download = 2_000_000) { s -> if (s == 200) line.capacity = 60_000 }
        assertTrue("délai médian ${run.rtts.takeLast(50).median()} ms", run.rtts.takeLast(50).median() < 40 + 250)
    }

    /** OPT-12: the download ends while the upload is let go: an uplink that chokes is cut again at once, not 10 minutes later. */
    @Test fun theUploadIsHeldAgainOnceTheDownloadEnds() {
        val auto = AutoUpload()
        var demand: Int
        val line = Line(125_000, bufferMs = 450)
        var now = 0L
        var limit = 0
        var held = false
        val after = ArrayList<Int>()
        for (step in 0 until 200) {
            val downloading = step < 60
            demand = if (step < 5) 1_000 else if (downloading) 120_000 else 1_250_000
            var sent = 0.0
            repeat(20) { sent += line.tick(limit, demand) }
            now += 2000
            limit = auto.step(now, line.rtt + if (downloading && step > 5) 240 else 0, (sent / 20).toInt(), if (downloading) 2_000_000 else 0)
            held = held || auto.holding
            if (step in 90..119) after += line.rtt
        }
        assertTrue("la limite a bien été mise à l'écart pendant la réception", held)
        assertTrue("délai médian ${after.median()} ms une minute après la fin", after.median() < 40 + 250)
    }

    /** OPT-12: already at the floor when the big download starts: it does not stay there. */
    @Test fun theFloorIsLeftWhenOnlyTheDownloadDelays() {
        val auto = AutoUpload()
        var now = 0L
        auto.step(now, 40, 1000)
        repeat(60) { now += 2000
            auto.step(now, 3000, 20_000) }
        assertEquals(16 * 1024, auto.limit)
        repeat(200) { now += 2000
            auto.step(now, 280, auto.limit, 5_000_000) }
        assertTrue("limite ${auto.limit}", auto.limit > 32 * 1024)
    }
}
