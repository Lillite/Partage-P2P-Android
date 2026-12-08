package fr.lillite.partage.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinksTest {
    @Test fun magnetHex() {
        val m = Links.parse("magnet:?xt=urn:btih:C12FE1C06BBA254A9DC9F519B335AA7C1367A88A&dn=Debian%20ISO&xl=123&tr=udp%3A%2F%2Ftracker.opentrackr.org%3A1337%2Fannounce&tr=javascript:alert(1)") as ParsedLink.Magnet
        assertEquals("c12fe1c06bba254a9dc9f519b335aa7c1367a88a", m.infoHash!!.hex)
        assertEquals("Debian ISO", m.name)
        assertEquals(123L, m.size)
        assertEquals(listOf("udp://tracker.opentrackr.org:1337/announce"), m.trackers)
    }

    @Test fun magnetBase32() {
        val m = Links.parseMagnet("magnet:?xt=urn:btih:YEX6DQDLXISUVHOJ6UM3GNNKPQJWPKEK")!!
        assertEquals("c12fe1c06bba254a9dc9f519b335aa7c1367a88a", m.infoHash!!.hex)
    }

    @Test fun magnetRejectsGarbage() {
        assertNull(Links.parseMagnet("magnet:?xt=urn:btih:xyz"))
        assertNull(Links.parseMagnet("magnet:?dn=nothing"))
    }

    @Test fun ed2kFile() {
        val l = Links.parse("ed2k://|file|Some%20File.mkv|734003200|0123456789ABCDEF0123456789ABCDEF|h=ABCDEF|sources,1.2.3.4:4662|/") as ParsedLink.Ed2kFile
        assertEquals("Some File.mkv", l.name)
        assertEquals(734003200L, l.size)
        assertEquals("0123456789abcdef0123456789abcdef", l.hash.hex)
        assertEquals(listOf("1.2.3.4" to 4662), l.sources)
        assertEquals("ABCDEF", l.aichRoot)
    }

    @Test fun ed2kNameCannotEscapeFolder() {
        val l = Links.parse("ed2k://|file|..%2F..%2Fetc%2Fpasswd|10|0123456789abcdef0123456789abcdef|/") as ParsedLink.Ed2kFile
        assertEquals("passwd", l.name)
        assertEquals("fichier", Links.safeName(".."))
    }

    @Test fun ed2kServer() {
        assertEquals(ParsedLink.Ed2kServer("176.123.5.89", 4725), Links.parse("ed2k://|server|176.123.5.89|4725|/"))
        assertNull(Links.parse("ed2k://|server|1.2.3.4|99999|/"))
    }

    @Test fun ed2kNodesList() {
        assertEquals(ParsedLink.Ed2kNodesList("http://upd.emule-security.org/nodes.dat"), Links.parse("ed2k://|nodeslist|http://upd.emule-security.org/nodes.dat|/"))
        assertEquals(null, Links.parse("ed2k://|nodeslist|file:///etc/passwd|/"))
    }

    @Test fun ed2kLinkRoundTrip() {
        val link = Links.ed2kLink("a|b.txt", 5, "0123456789ABCDEF0123456789ABCDEF")
        assertTrue(Links.parse(link) is ParsedLink.Ed2kFile)
    }
}
