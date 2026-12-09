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
}
