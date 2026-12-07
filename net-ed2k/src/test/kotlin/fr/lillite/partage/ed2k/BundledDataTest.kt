package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Category
import fr.lillite.partage.core.Links
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.ParsedLink
import org.dkf.jed2k.protocol.Hash
import org.dkf.jed2k.protocol.SearchEntry
import org.dkf.jed2k.protocol.kad.KadNodesDat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class BundledDataTest {
    private val assets = File("../app/src/main/assets")

    @Test fun bundledNodesDatIsReadableByKad() {
        val nodes = KadNodesDat()
        nodes.get(ByteBuffer.wrap(File(assets, "nodes.dat").readBytes()).order(ByteOrder.LITTLE_ENDIAN))
        val count = nodes.contacts.size + (nodes.bootstrapEntries?.list?.size ?: 0)
        assertTrue("contacts Kad : $count", count >= 50)
    }

    @Test fun searchEntryBecomesValidEd2kLink() {
        val entry = object : SearchEntry {
            override fun getHash() = Hash.fromString("0123456789ABCDEF0123456789ABCDEF")
            override fun getSource() = SearchEntry.SOURCE_SERVER
            override fun getFileName() = "dossier/../Film|spécial.mkv"
            override fun getFileSize() = 1234L
            override fun getSources() = 7
            override fun getCompleteSources() = 3
            override fun getMediaBitrate() = 0
            override fun getMediaLength() = 0
            override fun getMediaCodec() = ""
            override fun getMediaAlbum() = ""
        }
        val hit = Ed2kEngine.hit(entry, NetworkId.ED2K, "Serveur")
        val link = Links.parse(hit.link) as ParsedLink.Ed2kFile
        assertEquals("0123456789abcdef0123456789abcdef", link.hash.hex)
        assertEquals(1234L, link.size)
        assertTrue(!link.name.contains("/"))
        assertEquals(7, hit.sources)
    }

    @Test fun categoriesMapToEmuleTypes() {
        assertEquals("Video", Ed2kEngine.ed2kType(Category.VIDEO))
        assertEquals("", Ed2kEngine.ed2kType(Category.ALL))
    }
}
