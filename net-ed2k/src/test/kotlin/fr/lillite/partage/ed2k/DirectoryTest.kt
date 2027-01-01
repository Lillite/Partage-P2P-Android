package fr.lillite.partage.ed2k

import org.dkf.jed2k.protocol.Hash
import org.dkf.jed2k.protocol.kad.KadId
import org.dkf.jed2k.protocol.kad.KadSearchEntry
import org.dkf.jed2k.protocol.tag.Tag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class DirectoryTest {
    private val me = DirectoryMe(Hash.fromString("0123456789ABCDEF0123456789ABCDEF"), "203.0.113.7", 4662, 42, false)

    /** Through the wire format, as a Kad node stores and returns it. */
    private fun wire(e: KadSearchEntry): KadSearchEntry {
        val b = ByteBuffer.allocate(e.bytesCount()).order(ByteOrder.LITTLE_ENDIAN)
        e.put(b); b.flip()
        return KadSearchEntry().also { it.get(b) }
    }

    @Test fun discreetProfileShowsOnlyNicknameAndFileCount() {
        val got = Directory.parse(listOf(wire(Directory.entryOf(DirectoryConfig(enabled = true, pseudo = "Idée", country = "FR"), me)))).single()
        assertEquals("Idée", got.pseudo)
        assertEquals(42, got.fileCount)
        assertNull("pays caché par défaut", got.country)
        assertFalse(got.openList)
        assertEquals("203.0.113.7" to 4662, got.host to got.port)
        assertEquals(KadId(me.userHash).toString().lowercase(), got.userHash)
    }

    @Test fun eachFieldFollowsTheUsersChoice() {
        val c = DirectoryConfig(enabled = true, pseudo = "x\u0007y", showFileCount = false, showCountry = true, openList = true, country = "be")
        val got = Directory.parse(listOf(wire(Directory.entryOf(c, me.copy(firewalled = true))))).single()
        assertEquals("xy", got.pseudo)
        assertNull("nombre de fichiers caché", got.fileCount)
        assertEquals("BE", got.country)
        assertTrue(got.openList)
        assertTrue(got.firewalled)
    }

    @Test fun ordinaryFilesAndBrokenProfilesAreIgnored() {
        val file = KadSearchEntry(KadId(Hash.fromString("00000000000000000000000000000001"))).apply {
            info.add(Tag.tag(Tag.TAG_FILENAME, null, "partagep2pannuaire.avi"))
            info.add(Tag.varInt(Tag.TAG_FILESIZE, 700_000_000))
        }
        val badAddress = Directory.entryOf(DirectoryConfig(enabled = true, pseudo = "a"), me.copy(host = "pas une ip"))
        val good = Directory.entryOf(DirectoryConfig(enabled = true, pseudo = "b"), me)
        assertEquals(listOf("b"), Directory.parse(listOf(wire(file), wire(badAddress), wire(good), wire(good))).map { it.pseudo })
    }

    /** LF-14 : la clé de la liste de torrents (tag PPdk) n'est sur la fiche que si le membre publie sa liste. */
    @Test fun theTorrentListKeyIsOnTheProfileOnlyWhenPublishedAndStrictlyChecked() {
        val key = "ab".repeat(32)
        val off = Directory.entryOf(DirectoryConfig(enabled = true, pseudo = "a"), me)
        assertTrue(off.info.none { it.name() == Directory.TAG_TORRENTS })
        assertEquals("", Directory.parse(listOf(wire(off))).single().torrentList)
        val on = Directory.parse(listOf(wire(Directory.entryOf(DirectoryConfig(enabled = true, pseudo = "a", torrentList = key), me)))).single()
        assertEquals(key, on.torrentList)
        // a key not of 64 hex digits is never sent, and never read from another member's profile
        assertTrue(Directory.entryOf(DirectoryConfig(enabled = true, torrentList = "ab".repeat(31)), me).info.none { it.name() == Directory.TAG_TORRENTS })
        for (bad in listOf("ab".repeat(31), "zz".repeat(32), "ab".repeat(33), "AB".repeat(32), "")) {
            val e = Directory.entryOf(DirectoryConfig(enabled = true, pseudo = "b"), me).apply { info.add(Tag.tag(0.toByte(), Directory.TAG_TORRENTS, bad)) }
            assertEquals(bad, "", Directory.parse(listOf(wire(e))).single().torrentList)
        }
        // a profile of a newer version with a tag this one does not know is still read
        val newer = Directory.entryOf(DirectoryConfig(enabled = true, pseudo = "c"), me).apply { info.add(Tag.tag(0.toByte(), "PPzz", "plus tard")) }
        assertEquals("c", Directory.parse(listOf(wire(newer))).single().pseudo)
    }

    /** RS-143: the profile says how many files of its public eMule index the member gives; nothing when not shared. */
    @Test fun rs143TheProfileCarriesTheSharedEmuleIndexAndKeepsIt() {
        val shared = Directory.parse(listOf(wire(Directory.entryOf(DirectoryConfig(enabled = true, pseudo = "x", sharedEd2kIndex = 20_000), me)))).single()
        assertEquals(20_000, shared.ed2kEntries)
        val not = Directory.parse(listOf(wire(Directory.entryOf(DirectoryConfig(enabled = true, pseudo = "x"), me)))).single()
        assertEquals(0, not.ed2kEntries)
        assertFalse(Directory.entryOf(DirectoryConfig(enabled = true, pseudo = "x"), me).info.any { it.name() == Directory.TAG_ED2K_INDEX })
        // kept on the phone between launches; a line of an older version (15 fields) reads as « not shared »
        val line = DirectoryLine.encode(shared)
        assertEquals(20_000, DirectoryLine.decode(line)!!.ed2kEntries)
        val old = line.substringBeforeLast('\t')
        assertEquals(0, DirectoryLine.decode(old)!!.ed2kEntries)
        assertEquals(shared.copy(ed2kEntries = 0), DirectoryLine.decode(old))
    }
}
