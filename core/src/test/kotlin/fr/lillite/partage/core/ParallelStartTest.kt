package fr.lillite.partage.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** CX-15: BitTorrent and eMule start together; one failing never stops the other. */
class ParallelStartTest {
    private fun step(name: String, ms: Long, fail: Boolean = false, seen: MutableList<String>? = null) = ParallelStart.Step(name) {
        seen?.add(Thread.currentThread().name)
        Thread.sleep(ms)
        if (fail) error("$name en panne")
    }

    /** Measure: two starts of 600 and 400 ms last the longest, not the sum. */
    @Test fun lastsAsLongAsTheSlowest() {
        fun time(parallel: Boolean): Long {
            val t0 = System.nanoTime()
            ParallelStart.run(listOf(step("BitTorrent", 600), step("eMule", 400)), parallel)
            return (System.nanoTime() - t0) / 1_000_000
        }
        val before = time(parallel = false)
        val after = time(parallel = true)
        println("Mesure CX-15 : démarrage 600 ms + 400 ms, l'un après l'autre $before ms, ensemble $after ms")
        assertTrue("avant : la somme ($before ms)", before >= 1000)
        assertTrue("après : le plus lent seulement ($after ms)", after < 900)
    }

    @Test fun aFailureStopsNothing() {
        val done = CopyOnWriteArrayList<String>()
        val errors = ParallelStart.run(listOf(
            ParallelStart.Step("BitTorrent") { error("panne") },
            ParallelStart.Step("eMule") { Thread.sleep(100); done += "eMule" },
        ))
        assertEquals("panne", errors[0]!!.message)
        assertNull(errors[1])
        assertEquals(listOf("eMule"), done)
    }

    /** The last step stays on the caller's thread (the one the stuck-start watchdog follows). */
    @Test fun threadsAreNamedAndKnown() {
        val seen = CopyOnWriteArrayList<String>()
        var helpersDuring = emptySet<Thread>()
        ParallelStart.run(listOf(
            step("BitTorrent", 300, seen = seen),
            ParallelStart.Step("eMule") { seen += Thread.currentThread().name; Thread.sleep(100); helpersDuring = ParallelStart.helpers },
        ))
        assertTrue(seen.contains("demarrage-bittorrent"))
        assertTrue(seen.contains(Thread.currentThread().name))
        assertEquals(listOf("demarrage-bittorrent"), helpersDuring.map { it.name })
        assertTrue("plus aucun fil auxiliaire après", ParallelStart.helpers.isEmpty())
    }

    @Test fun sequentialFallbackKeepsTheOrder() {
        val order = CopyOnWriteArrayList<String>()
        ParallelStart.run(listOf(
            ParallelStart.Step("BitTorrent") { Thread.sleep(50); order += "BitTorrent" },
            ParallelStart.Step("eMule") { order += "eMule" },
        ), parallel = false)
        assertEquals(listOf("BitTorrent", "eMule"), order)
    }
}
