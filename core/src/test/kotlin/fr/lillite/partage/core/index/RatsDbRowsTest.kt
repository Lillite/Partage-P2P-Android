package fr.lillite.partage.core.index

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.Deflater

/**
 * RS-107: rats-search's `.ratsdb` dump, written here byte for byte as its DumpWriter does
 * (src/services/database_dump.cpp: magic, version, header block, qCompress'd frames of 500
 * JSON lines, zero, footer block), then read back.
 */
class RatsDbRowsTest {
    private fun hash(i: Int) = "%040x".format(i)

    private fun line(i: Int, checked: Boolean = true) =
        """{"hash":"${hash(i).uppercase()}","name":"Linux distro $i","size":${1000 + i},"files":2,"pieceLength":262144,""" +
            """"added":1700000000000,"contentType":"software","contentCategory":"","seeders":${i % 7},"leechers":3,"completed":0,""" +
            """"trackersChecked":${if (checked) 1700000100000 else 0},"good":0,"bad":0,"info":{},""" +
            """"files_list":[{"path":"distro/a.iso","size":900},{"path":"distro/b.txt","size":${100 + i}}]}"""

    /** Qt's qCompress: the plain size as a big-endian uint32, then a zlib stream. */
    private fun qCompress(data: ByteArray): ByteArray {
        val d = Deflater(6)
        d.setInput(data)
        d.finish()
        val out = ByteArrayOutputStream()
        DataOutputStream(out).writeInt(data.size)
        val buf = ByteArray(8192)
        while (!d.finished()) out.write(buf, 0, d.deflate(buf))
        return out.toByteArray()
    }

    private fun dump(lines: List<String>, version: Int = 1, end: Boolean = true): ByteArray {
        val out = ByteArrayOutputStream()
        val d = DataOutputStream(out)
        d.write(RatsDbRows.MAGIC)
        d.writeInt(version)
        val header = """{"format":"rats-search-db","version":$version,"client":"2.1.0","peerId":"","created":"2026-12-31T10:00:00","torrents":${lines.size},"compression":"zlib"}""".toByteArray()
        d.writeInt(header.size)
        d.write(header)
        for (frame in lines.chunked(500)) {
            val c = qCompress(frame.joinToString("") { it + "\n" }.toByteArray())
            d.writeInt(c.size)
            d.write(c)
        }
        if (end) {
            d.writeInt(0)
            val footer = """{"torrents":${lines.size},"files":0,"totalSize":0}""".toByteArray()
            d.writeInt(footer.size)
            d.write(footer)
        }
        return out.toByteArray()
    }

    @Test fun rs107ADumpIsToldByItsMagicAndReadWithoutLosingAHash() {
        val bytes = dump((1..1201).map { line(it) })
        assertEquals(DataSetFormats.Kind.RATSDB, DataSetFormats.detect(bytes.copyOf(64)))
        // the older import (CSV, magnetico) is asked first: it must not take it
        assertNull(IndexImport.detect(bytes.copyOf(64)))
        val tally = DataSetFormats.Tally()
        val rows = DataSetFormats.read(DataSetFormats.Kind.RATSDB, bytes.inputStream(), now = 1_800_000_000_000, tally = tally).toList()
        // three frames (500, 500, 201), every hash back, lower case, in order
        assertEquals((1..1201).map { hash(it) }, rows.map { it.hash })
        assertEquals(0, tally.unreadable)
        val r = rows[6]
        assertEquals("Linux distro 7", r.name)
        assertEquals(1007L, r.size)
        assertEquals(2, r.files)
        assertEquals(listOf("distro/a.iso", "distro/b.txt"), r.paths)
        assertEquals(1_700_000_000_000L, r.published)
        assertEquals(0, r.seeds)
        assertEquals(3, r.peers)
        assertEquals(1_700_000_100_000L, r.scraped)
    }

    @Test fun rs107ACountNeverCheckedIsNoCount() {
        val r = DataSetFormats.read(DataSetFormats.Kind.RATSDB, dump(listOf(line(1, checked = false))).inputStream()).single()
        assertNull(r.seeds)
        assertNull(r.peers)
        assertNull(r.scraped)
    }

    @Test fun rs107ACutFileGivesItsWholeFramesAndSaysSo() {
        val full = dump((1..1000).map { line(it) }, end = false)
        // no end marker: both frames, counted once
        val t1 = DataSetFormats.Tally()
        assertEquals(1000, RatsDbRows.read(full.inputStream(), 0, t1).count())
        assertEquals(1, t1.unreadable)
        // cut inside the second frame: the first frame whole, the cut counted once, no error
        val t2 = DataSetFormats.Tally()
        val cut = full.copyOf(full.size - 200)
        val got = RatsDbRows.read(cut.inputStream(), 0, t2).map { it.hash }.toList()
        assertTrue("${got.size}", got.size in 500 until 1000)
        assertTrue(got.containsAll((1..500).map { hash(it) }))
        assertEquals(1, t2.unreadable)
    }

    @Test fun rs107BadLinesAreCountedAndANewerFormatIsRefused() {
        val tally = DataSetFormats.Tally()
        val rows = RatsDbRows.read(dump(listOf(line(1), "{pas du json", """{"hash":"abc","name":"x"}""", """{"hash":"${hash(2)}","name":""}""", line(3))).inputStream(), 0, tally).toList()
        assertEquals(listOf(hash(1), hash(3)), rows.map { it.hash })
        assertEquals(3, tally.unreadable)
        try {
            RatsDbRows.read(dump(listOf(line(1)), version = 2).inputStream(), 0, DataSetFormats.Tally()).toList()
            fail("a newer format must be refused")
        } catch (e: DataSetFormats.Refused) {
            assertTrue(e.message!!, e.message!!.contains("format 2"))
        }
    }

    @Test fun rs107ACutHeaderAndAnOutOfRangeLengthAreRefusedWithAMessage() {
        val good = dump(listOf(line(1)))
        for (cut in listOf(9, 13, 20)) {
            val e = runCatching { RatsDbRows.read(good.copyOf(cut).inputStream(), 0, DataSetFormats.Tally()).toList() }.exceptionOrNull()
            assertTrue("$cut: $e", e is DataSetFormats.Refused && e.message!!.contains("coupée"))
        }
        val huge = good.copyOf()
        val headerLen = java.nio.ByteBuffer.wrap(good, 11, 4).int
        java.nio.ByteBuffer.wrap(huge, 15 + headerLen, 4).putInt(Int.MAX_VALUE)
        val e = runCatching { RatsDbRows.read(huge.inputStream(), 0, DataSetFormats.Tally()).toList() }.exceptionOrNull()
        assertTrue("$e", e is DataSetFormats.Refused && e.message!!.contains("limite"))
    }

    @Test fun rs107AFrameTooShortForItsSizeIsCountedAndTheNextRead() {
        val out = ByteArrayOutputStream()
        val d = DataOutputStream(out)
        val body = dump(listOf(line(2)))
        val headerEnd = 15 + java.nio.ByteBuffer.wrap(body, 11, 4).int
        d.write(body, 0, headerEnd)
        // a frame of 3 bytes: no room for qCompress's size
        d.writeInt(3)
        d.write(byteArrayOf(1, 2, 3))
        d.write(body, headerEnd, body.size - headerEnd)
        val tally = DataSetFormats.Tally()
        assertEquals(listOf(hash(2)), RatsDbRows.read(out.toByteArray().inputStream(), 0, tally).map { it.hash }.toList())
        assertEquals(1, tally.unreadable)
    }

    @Test fun rs107AnEnormousLineIsCountedOnceAndTheOthersKept() {
        val big = """{"hash":"${hash(9)}","name":"${"x".repeat(RatsDbRows.MAX_LINE + 10)}"}"""
        val tally = DataSetFormats.Tally()
        val rows = RatsDbRows.read(dump(listOf(line(1), big, line(3))).inputStream(), 0, tally).toList()
        assertEquals(listOf(hash(1), hash(3)), rows.map { it.hash })
        assertEquals(1, tally.unreadable)
    }

    @Test fun rs107TheOldKeysOfRatsSearchAreReadToo() {
        val old = """{"hash":"","info_hash":"${hash(5).uppercase()}","name":"Ancien","size":5,"files":0,"filesList":[{"path":"a","size":1},{"path":"b","size":4}]}"""
        val r = RatsDbRows.read(dump(listOf(old)).inputStream(), 0, DataSetFormats.Tally()).single()
        assertEquals(hash(5), r.hash)
        assertEquals(2, r.files)
        assertEquals(listOf("a", "b"), r.paths)
    }

    @Test fun rs107AFrameGivingMoreThanItsSizeIsStopped() {
        // a frame that says 10 plain bytes but inflates to far more: stopped at its own size, counted
        val plain = (1..50).joinToString("") { line(it) + "\n" }.toByteArray()
        val c = qCompress(plain)
        java.nio.ByteBuffer.wrap(c, 0, 4).putInt(10)
        val body = dump(listOf(line(60)))
        val headerEnd = 15 + java.nio.ByteBuffer.wrap(body, 11, 4).int
        val out = ByteArrayOutputStream()
        val d = DataOutputStream(out)
        d.write(body, 0, headerEnd)
        d.writeInt(c.size)
        d.write(c)
        d.write(body, headerEnd, body.size - headerEnd)
        val tally = DataSetFormats.Tally()
        assertEquals(listOf(hash(60)), RatsDbRows.read(out.toByteArray().inputStream(), 0, tally).map { it.hash }.toList())
        assertEquals(1, tally.unreadable)
    }

    @Test fun rs107ABrokenFrameIsPassedAndTheNextOneRead() {
        val good = dump((1..1000).map { line(it) })
        // spoil the zlib bytes of the first frame (after magic 7, version 4, header block, frame length 4, plain size 4)
        val headerLen = java.nio.ByteBuffer.wrap(good, 11, 4).int
        val spoilt = good.copyOf()
        for (i in 0 until 40) spoilt[11 + 4 + headerLen + 4 + 4 + 2 + i] = 0x55
        val tally = DataSetFormats.Tally()
        val rows = RatsDbRows.read(spoilt.inputStream(), 0, tally).toList()
        assertTrue(rows.map { it.hash }.containsAll((501..1000).map { hash(it) }))
        assertTrue(tally.unreadable >= 1)
    }
}
