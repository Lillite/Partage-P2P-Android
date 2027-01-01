package fr.lillite.partage.core.index

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

/** RS-143, part 2: the pages of the public eMule index sent between users of the app. */
class Ed2kIndexShareTest {
    private fun md4(i: Int) = "%032x".format(i + 1)

    private fun file(i: Int, name: String = "Fichier $i.mkv", sources: Int = 3) =
        Ed2kStoredFile(md4(i), name, 1_000L + i, sources, 1, seen = 1_700_000_000_000L)

    /** [n] rows with ids 1..n; [page] reads them as the base does (after a row id, a count). */
    private fun rows(n: Int, name: (Int) -> String = { "Fichier $it.mkv" }) = (1..n).map { it.toLong() to file(it, name(it)) }

    private fun page(all: List<Pair<Long, Ed2kStoredFile>>) = { after: Long, n: Int -> all.filter { it.first > after }.take(n) }

    private val now = 1_800_000_000_000L

    @Test fun rs143ARequestIsOnlyACursor() {
        val r = Ed2kIndexShare.encodeRequest(42)
        assertEquals(9, r.size)
        assertEquals(42L, Ed2kIndexShare.decodeRequest(r))
        assertNull(Ed2kIndexShare.decodeRequest(r + 0))
        assertNull(Ed2kIndexShare.decodeRequest(byteArrayOf(9) + r.copyOfRange(1, 9)))
        assertNull(Ed2kIndexShare.decodeRequest(ByteArray(0)))
        assertNull(Ed2kIndexShare.serve(byteArrayOf(1, 2), page(rows(3)), emptySet()))
    }

    @Test fun rs143AWholeIndexComesPageByPageWithoutLossNorTwice() {
        // long names: an answer holds far fewer than 1 000 files, the cursor says where the next starts
        val all = rows(2_500) { "Un nom assez long pour remplir la page ".repeat(4) + it }
        val got = ArrayList<Ed2kIndexShare.Entry>()
        var after = 0L
        var pages = 0
        while (true) {
            val bytes = Ed2kIndexShare.serve(Ed2kIndexShare.encodeRequest(after), page(all), emptySet())!!
            assertTrue(bytes.size <= Ed2kIndexShare.MAX_ANSWER)
            val a = Ed2kIndexShare.decodeAnswer(bytes, after, now)!!
            got += a.entries
            pages++
            after = a.next
            if (!a.more) break
        }
        assertEquals(2_500, got.size)
        assertEquals(all.map { it.second.md4 }, got.map { it.md4 })
        assertTrue("pages : $pages", pages > 3)
        assertEquals(all.last().second.name, got.last().name)
    }

    @Test fun rs143AFileNamedWithAPersonalWordNeverGoesOutButTheCursorMovesOn() {
        val all = rows(5) { if (it == 2 || it == 5) "Mon Œuvre Cherchée $it.avi" else "Autre $it.avi" }
        val bytes = Ed2kIndexShare.serve(Ed2kIndexShare.encodeRequest(0), page(all), setOf("cherchee"))!!
        val a = Ed2kIndexShare.decodeAnswer(bytes, 0, now)!!
        assertEquals(listOf(md4(1), md4(3), md4(4)), a.entries.map { it.md4 })
        // the last one left out still moves the cursor: the next request does not read it again
        assertEquals(5L, a.next)
        assertFalse(a.more)
    }

    @Test fun rs143WhatAMemberSendsIsCheckedBeforeItIsKept() {
        val zero = Ed2kStoredFile("0".repeat(32), "zéro.avi", 10)
        val sent = listOf(
            file(1),
            zero,
            Ed2kStoredFile(md4(2), "vide.avi", 0),
            Ed2kStoredFile(md4(3), "trop grand.iso", Ed2kIndexShare.MAX_SIZE + 1),
            Ed2kStoredFile(md4(4), "something pthc something", 100),
            Ed2kStoredFile(md4(5), "   ", 100),
            Ed2kStoredFile(md4(6), "demain\u0001.avi", 100, sources = 10, complete = 50, seen = now + 10 * 86_400_000L),
            file(1),
        ).mapIndexed { i, f -> (i + 1).toLong() to f }
        val a = Ed2kIndexShare.decodeAnswer(Ed2kIndexShare.serve(Ed2kIndexShare.encodeRequest(0), page(sent), emptySet())!!, 0, now)!!
        assertEquals(listOf(md4(1), md4(6)), a.entries.map { it.md4 })
        val odd = a.entries.last()
        assertEquals("demain .avi", odd.name)
        // more complete sources than sources, a date after tomorrow: bounded, never believed
        assertEquals(10, odd.complete)
        assertEquals(0L, odd.seen)
    }

    @Test fun rs143AMalformedAnswerIsRefusedWhole() {
        val good = Ed2kIndexShare.serve(Ed2kIndexShare.encodeRequest(0), page(rows(3)), emptySet())!!
        assertNotNull(Ed2kIndexShare.decodeAnswer(good, 0, now))
        assertNull(Ed2kIndexShare.decodeAnswer(good + 7, 0, now))
        assertNull(Ed2kIndexShare.decodeAnswer(good.copyOf(good.size - 3), 0, now))
        assertNull(Ed2kIndexShare.decodeAnswer(byteArrayOf(2) + good.copyOfRange(1, good.size), 0, now))
        assertNull(Ed2kIndexShare.decodeAnswer(ByteArray(Ed2kIndexShare.MAX_ANSWER + 1), 0, now))
        // a cursor going back, or standing still while « more », would make the receiver loop
        assertNull(Ed2kIndexShare.decodeAnswer(answer(more = true, next = 10), 10, now))
        assertNull(Ed2kIndexShare.decodeAnswer(answer(more = false, next = 5), 10, now))
        assertNotNull(Ed2kIndexShare.decodeAnswer(answer(more = false, next = 10), 10, now))
    }

    @Test fun rs143MoreWhenThePageWasFull() {
        val a = Ed2kIndexShare.decodeAnswer(Ed2kIndexShare.serve(Ed2kIndexShare.encodeRequest(0), page(rows(Ed2kIndexShare.PAGE + 5)), emptySet())!!, 0, now)!!
        assertTrue(a.more)
        val b = Ed2kIndexShare.decodeAnswer(Ed2kIndexShare.serve(Ed2kIndexShare.encodeRequest(a.next), page(rows(Ed2kIndexShare.PAGE + 5)), emptySet())!!, a.next, now)!!
        assertFalse(b.more)
        assertEquals(Ed2kIndexShare.PAGE + 5, a.entries.size + b.entries.size)
    }

    /** An empty answer as a member could write it. */
    private fun answer(more: Boolean, next: Long): ByteArray = ByteArrayOutputStream().also { b ->
        DataOutputStream(b).use { o ->
            o.writeByte(Ed2kIndexShare.VERSION)
            o.writeBoolean(more)
            o.writeLong(next)
            o.writeShort(0)
        }
    }.toByteArray()
}
