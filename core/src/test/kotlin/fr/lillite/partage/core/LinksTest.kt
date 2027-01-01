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

    /** Any character at all in a hash: either a right hash, or not a link. */
    @Test fun aMagnetHashIsRightOrRefused() {
        for (c in Char.MIN_VALUE..Char.MAX_VALUE) {
            for (length in listOf(40, 32)) {
                val hash = "$c$c" + "a".repeat(length - 2)
                val hex = Links.parseMagnet("magnet:?xt=urn:btih:$hash")?.infoHash?.hex ?: continue
                assertEquals(40, hex.length)
                if (length == 40) assertEquals(hash.lowercase(), hex)
            }
        }
    }

    @Test fun ed2kFile() {
        val l = Links.parse("ed2k://|file|Some%20File.mkv|734003200|0123456789ABCDEF0123456789ABCDEF|h=ABCDEFGHIJKLMNOPQRSTUVWXYZ234567|sources,1.2.3.4:4662|/") as ParsedLink.Ed2kFile
        assertEquals("Some File.mkv", l.name)
        assertEquals(734003200L, l.size)
        assertEquals("0123456789abcdef0123456789abcdef", l.hash.hex)
        assertEquals(listOf("1.2.3.4" to 4662), l.sources)
        assertEquals("ABCDEFGHIJKLMNOPQRSTUVWXYZ234567", l.aichRoot)
    }

    @Test fun ed2kFullLink() {
        val p1 = "11111111111111111111111111111111"
        val p2 = "22222222222222222222222222222222"
        val text = Links.ed2kLink("Été 2026.mkv", 12_000_000, "0123456789ABCDEF0123456789ABCDEF", "abcdefghijklmnopqrstuvwxyz234567", listOf(p1, p2), listOf("81.2.3.4:4662"))
        val l = Links.parse(text) as ParsedLink.Ed2kFile
        assertEquals("Été 2026.mkv", l.name)
        assertEquals(listOf(p1, p2), l.partHashes)
        assertEquals("ABCDEFGHIJKLMNOPQRSTUVWXYZ234567", l.aichRoot)
        assertEquals(listOf("81.2.3.4" to 4662), l.sources)
        // a bad AICH root or part hash is dropped, not the link
        val bad = Links.parse("ed2k://|file|a.bin|10|0123456789abcdef0123456789abcdef|p=zz|h=123|/") as ParsedLink.Ed2kFile
        assertEquals(emptyList<String>(), bad.partHashes)
        assertEquals(null, bad.aichRoot)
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

    @Test fun friendSearchAndStyledLinks() {
        assertEquals(ParsedLink.Ed2kFriend("Léa", "1.2.3.4", 4662), Links.parse(Links.friendLink("Léa", "1.2.3.4", 4662)))
        assertEquals(ParsedLink.Ed2kSearch("grand voyage"), Links.parse(Links.searchLink("grand voyage")))
        val l = Links.ed2kLink("a<b>.mkv", 1024, "0123456789abcdef0123456789abcdef")
        assertEquals(true, Links.styled(l, "a<b>.mkv", 1024, Links.LinkStyle.HTML).contains("a&lt;b&gt;.mkv"))
        assertEquals(true, Links.styled(l, "x", 1024, Links.LinkStyle.BBCODE).startsWith("[url=ed2k://"))
    }

    @Test fun ed2kOnlyMagnet() {
        val l = Links.parse("magnet:?xt=urn:ed2k:0123456789ABCDEF0123456789ABCDEF&xl=1234&dn=Film%20vacances.mkv&xt=urn:aich:ABCDEFGHIJKLMNOPQRSTUVWXYZ234567") as ParsedLink.Ed2kFile
        assertEquals("0123456789abcdef0123456789abcdef", l.hash.hex)
        assertEquals(1234L, l.size); assertEquals("Film vacances.mkv", l.name)
        assertEquals("ABCDEFGHIJKLMNOPQRSTUVWXYZ234567", l.aichRoot)
        assertTrue(Links.parse("magnet:?xt=urn:ed2khash:0123456789abcdef0123456789abcdef&xl=5&dn=a") is ParsedLink.Ed2kFile)
        // Without size or name eMule cannot start it either.
        assertNull(Links.parse("magnet:?xt=urn:ed2k:0123456789abcdef0123456789abcdef&dn=a"))
        // A BitTorrent hash wins: the magnet stays a BitTorrent one.
        assertTrue(Links.parse("magnet:?xt=urn:btih:C12FE1C06BBA254A9DC9F519B335AA7C1367A88A&xt=urn:ed2k:0123456789abcdef0123456789abcdef&xl=5&dn=a") is ParsedLink.Magnet)
    }

    @Test fun encryptedLinkSources() {
        val l = Links.parse("ed2k://|file|a.bin|10|0123456789abcdef0123456789abcdef|/|sources,1.2.3.4:4662:128:0123456789ABCDEF0123456789ABCDEF,host.example.org:4662|/") as ParsedLink.Ed2kFile
        assertEquals(listOf("1.2.3.4" to 4662, "host.example.org" to 4662), l.sources)
    }

    @Test fun ipv6SourcesOfEmuleQt() {
        val h = "0123456789ABCDEF0123456789ABCDEF"
        val l = Links.parse("ed2k://|file|test.mp3|12345|$h|/|s6=[2a01:4f8::1]:4662,[2a01:4f8::2],2a01:4f8::3:4662,1.2.3.4:4662,[nope]:1,[2a01:4f8::5]:99999|sources,5.6.7.8:4662|/") as ParsedLink.Ed2kFile
        // bracketed with port, bracketed without (4662), a bare literal taken whole, never split
        assertEquals(listOf("2a01:4f8:0:0:0:0:0:1" to 4662, "2a01:4f8:0:0:0:0:0:2" to 4662, "2a01:4f8:0:0:0:0:3:4662" to 4662), l.sourcesV6)
        assertEquals(listOf("5.6.7.8" to 4662), l.sources)
        // emission: after the « / », before « sources, », so stock eMule never reads it
        val out = Links.ed2kLink("a.bin", 10, h, null, emptyList(), listOf("1.2.3.4:4662"), listOf("[2a01:4f8::1]:4662"))
        assertTrue(out.endsWith("|/|s6=[2a01:4f8::1]:4662|sources,1.2.3.4:4662|/"))
        assertTrue(out.indexOf("s6=") < out.indexOf("sources"))
        val only6 = Links.ed2kLink("a.bin", 10, h, null, emptyList(), emptyList(), listOf("[2a01:4f8::1]:4662"))
        assertTrue(!only6.contains("sources"))
        assertEquals(1, (Links.parse(only6) as ParsedLink.Ed2kFile).sourcesV6.size)
    }

    @Test fun ipv6ServerLinks() {
        assertEquals(ParsedLink.Ed2kServer("2001:db8:0:0:0:0:0:1", 4661), Links.parse("ed2k://|server|[2001:db8::1]|4661|/"))
        assertEquals(ParsedLink.Ed2kServer("2001:db8:0:0:0:0:0:1", 4661), Links.parse("ed2k://|server|2001:db8::1|4661|/"))
        // « host:1234 » pasted in the address field is refused
        assertNull(Links.parse("ed2k://|server|host:1234|4661|/"))
        val dual = Links.parse("ed2k://|server|203.0.113.7|4661|/|v6=[2001:db8::7]|/") as ParsedLink.Ed2kServer
        assertEquals("203.0.113.7", dual.host)
        assertEquals("2001:db8:0:0:0:0:0:7", dual.ipv6)
        // a hint with another port, or an IPv4, drops only the hint
        assertNull((Links.parse("ed2k://|server|203.0.113.7|4661|/|v6=[2001:db8::7]:4662|/") as ParsedLink.Ed2kServer).ipv6)
        assertNull((Links.parse("ed2k://|server|203.0.113.7|4661|/|V6=1.2.3.4|/") as ParsedLink.Ed2kServer).ipv6)
        assertEquals("2001:db8:0:0:0:0:0:7", (Links.parse("ed2k://|server|203.0.113.7|4661|/|v6=[2001:db8::7]:4661|/") as ParsedLink.Ed2kServer).ipv6)
    }
}
