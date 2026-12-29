package fr.lillite.partage.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

/** JD-32: lines turned on several threads come back in their order, and nothing waits unbounded. */
class OrderedLinesTest {
    @Test fun linesComeBackInTheirOrder() {
        val lines = List(20_000) { "ligne $it" }
        val out = ArrayList<String>()
        val threads = Collections.synchronizedSet(HashSet<String>())
        val n = OrderedLines.map(lines.iterator(), turn = { l ->
            threads += Thread.currentThread().name
            listOf(l.uppercase(), "-")
        }, emit = { out += it }, threads = 4)
        assertEquals(20_000L, n)
        assertEquals(lines.flatMap { listOf(it.uppercase(), "-") }, out)
        assertTrue("plusieurs fils", threads.size > 1)
    }

    @Test fun firstRunsOnEachLineBeforeItIsTurned() {
        val seen = Collections.synchronizedSet(HashSet<String>())
        val lines = List(5_000) { "v$it" }
        OrderedLines.map(lines.iterator(), turn = { l ->
            check(l in seen) { "non appris : $l" }
            listOf(l)
        }, emit = {}, first = { seen += it }, threads = 3)
        assertEquals(5_000, seen.size)
    }

    @Test fun stopEndsEarlyAndAnErrorComesBack() {
        val out = ArrayList<String>()
        var asked = 0
        OrderedLines.map(generateSequence(0) { it + 1 }.map { "$it" }.iterator(), turn = { listOf(it) }, emit = { out += it }, stop = { ++asked > 10 }, threads = 2)
        assertTrue(out.size <= 10 * OrderedLines.BATCH)
        val e = runCatching {
            OrderedLines.map(List(3_000) { "$it" }.iterator(), turn = { if (it == "2000") error("ligne cassée") else listOf(it) }, emit = {}, threads = 2)
        }.exceptionOrNull()
        assertEquals("ligne cassée", e?.message)
    }

    @Test fun oneThreadStaysOnTheCaller() {
        val out = ArrayList<String>()
        val caller = Thread.currentThread().name
        OrderedLines.map(listOf("a", "b").iterator(), turn = {
            check(Thread.currentThread().name == caller)
            listOf(it)
        }, emit = { out += it }, threads = 1)
        assertEquals(listOf("a", "b"), out)
    }
}
