package fr.lillite.partage.tribler

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetSocketAddress

/** LH-1 to LH-6 against vectors made by the real py-ipv8 3.2.1 and Tribler 8.4 (interop/vecteurs.py). */
class TriblerWireTest {
    private val v: JsonObject = Json.parseToJsonElement(javaClass.getResource("/tribler-vecteurs.json")!!.readText()) as JsonObject
    private fun hex(k: String) = v[k]!!.jsonPrimitive.content.unhex()

    @Test fun keysAndSignaturesOfPyIpv8() {
        val sk = Ipv8PrivateKey.fromBin(hex("private_bin"))!!
        assertArrayEquals(hex("public_bin"), sk.public.bin)
        assertArrayEquals(hex("mid"), sk.public.mid)
        val pk = Ipv8PublicKey.fromBin(hex("public_bin"))!!
        assertTrue(pk.verify(hex("sig_msg"), hex("sig")))
        val bad = hex("sig_msg").also { it[0] = (it[0] + 1).toByte() }
        assertFalse(pk.verify(bad, hex("sig")))
        // ours, checked by our own verify (py-ipv8 checks it in the interop test)
        val msg = "x".toByteArray()
        assertTrue(pk.verify(msg, sk.sign(msg)))
        assertNull(Ipv8PublicKey.fromBin(ByteArray(74)))
    }

    @Test fun introductionRequestOfPyIpv8() {
        val p = hex("intro_new")
        assertTrue(Packets.hasPrefix(p, Packets.prefix(ContentDiscovery.COMMUNITY_ID)))
        assertEquals(Discovery.NEW_INTRO_REQUEST, Packets.msgId(p))
        val s = Packets.openSigned(p)!!
        assertArrayEquals(hex("public_bin"), s.sender.bin)
        val req = Discovery.readIntroRequest(s.body, newStyle = true)
        assertEquals(InetSocketAddress("1.2.3.4", 5), req.destination)
        assertEquals(InetSocketAddress("192.168.1.2", 6), req.sourceLan)
        assertEquals(InetSocketAddress("8.7.6.5", 4), req.sourceWan)
        assertEquals(1234, req.identifier)
        assertTrue(req.advice)
        assertTrue(req.supportsNewStyle)
        // one octet changed: refused
        val bad = p.copyOf().also { it[it.size - 70] = (it[it.size - 70] + 1).toByte() }
        assertNull(Packets.openSigned(bad))
    }

    @Test fun ourIntroductionRequestReadsBack() {
        val sk = Ipv8PrivateKey.generate()
        val req = Discovery.IntroRequest(InetSocketAddress("10.0.0.1", 7), InetSocketAddress("192.168.0.9", 8), InetSocketAddress("1.1.1.1", 9), true, 77, true, false)
        val prefix = Packets.prefix(ContentDiscovery.COMMUNITY_ID)
        val packet = Packets.signed(prefix, Discovery.INTRO_REQUEST, sk, Discovery.introRequest(5, req))
        val s = Packets.openSigned(packet)!!
        assertEquals(req, Discovery.readIntroRequest(s.body, newStyle = false))
    }

    @Test fun lz4FramesOfPythonLz4() {
        assertArrayEquals(hex("lz4_plain"), Lz4Frame.decode(hex("lz4_frame")).data)
        // linked blocks, block and content checksums
        val linked = Lz4Frame.decode(hex("lz4_linked")).data
        assertEquals(200_000, linked.size)
        assertArrayEquals(linked.copyOfRange(0, 100), linked.copyOfRange(100, 200))
        assertEquals(0, Lz4Frame.decode(Lz4Frame.EMPTY).data.size)
        val ours = "Partage P2P ".repeat(10_000).toByteArray()
        assertArrayEquals(ours, Lz4Frame.decode(Lz4Frame.encode(ours)).data)
    }

    @Test fun lz4RefusesWhatIsFalse() {
        val f = hex("lz4_frame")
        for (cut in listOf(3, 6, 12, f.size - 6)) {
            try {
                Lz4Frame.decode(f.copyOf(cut))
                fail("coupée à $cut")
            } catch (_: WireException) {
            }
        }
        val badSum = f.copyOf().also { it[6] = (it[6] + 1).toByte() }
        try {
            Lz4Frame.decode(badSum)
            fail()
        } catch (_: WireException) {
        }
        // a bomb: a match of 4 MiB from a few octets
        val bomb = java.io.ByteArrayOutputStream()
        bomb.write(byteArrayOf(0x04, 0x22, 0x4d, 0x18))
        val desc = byteArrayOf(0x60, 0x70)
        bomb.write(desc)
        bomb.write((Lz4Frame.xxh32(desc, 0, 2) ushr 8) and 0xFF)
        val block = java.io.ByteArrayOutputStream()
        block.write(0x1F)
        block.write('a'.code)
        block.write(1)
        block.write(0)
        repeat(20_000) { block.write(255) }
        block.write(0)
        val b = block.toByteArray()
        bomb.write(byteArrayOf(b.size.toByte(), (b.size shr 8).toByte(), (b.size shr 16).toByte(), 0))
        bomb.write(b)
        bomb.write(ByteArray(4))
        try {
            Lz4Frame.decode(bomb.toByteArray())
            fail("bombe acceptée")
        } catch (_: WireException) {
        }
    }

    @Test fun answerChunkOfTribler() {
        val blob = hex("chunk")
        val frame = Lz4Frame.decode(blob)
        val entries = TorrentMetadata.readAll(frame.data)
        assertEquals(v["chunk_count"]!!.jsonPrimitive.int, entries.size)
        assertEquals(v["first_title"]!!.jsonPrimitive.content, entries[0].title)
        assertTrue(entries.all { it.unsigned && it.valid() })
        val health = HealthItems.read(blob, frame.consumed)
        assertEquals(entries.size, health.size)
        assertEquals(Triple(3, 6, 1700000003L), health[3])
        assertEquals("udp://tracker.example.invalid:1337/announce", entries[0].trackerInfo)
        assertEquals("01".repeat(20), entries[0].infohashHex)
        // and our own writing of the same entries reads back the same
        val again = Lz4Frame.encode(entries.fold(ByteArray(0)) { a, e -> a + e.serialized() })
        assertEquals(entries.map { it.title }, TorrentMetadata.readAll(Lz4Frame.decode(again).data).map { it.title })
    }

    @Test fun signedEntryOfTribler() {
        val e = TorrentMetadata.readAll(hex("signed_entry")).single()
        assertFalse(e.unsigned)
        assertTrue(e.valid())
        assertEquals("Signed entry", e.title)
        assertEquals(4242L, e.size)
        assertArrayEquals(hex("signed_entry"), e.serialized())
        assertFalse(e.copy(title = "Signed entrY").valid())
        val sk = Ipv8PrivateKey.generate()
        assertTrue(TorrentMetadata.signedBy(sk, 1, ByteArray(20) { 7 }, 9, "t", "", 0, 1).valid())
    }

    @Test fun healthPayloadOfTribler() {
        val bytes = hex("health_payload")
        val items = ContentDiscovery.readHealth(WireReader(bytes))
        assertEquals(2, items.size)
        assertEquals("c3".repeat(20), items[0].infohash.hex())
        assertEquals(7, items[0].seeders)
        assertEquals(42, items[0].leechers)
        assertEquals(1337L, items[0].lastCheck)
        assertEquals("udp://tracker.example.invalid:80", items[0].tracker)
        assertEquals("", items[1].tracker)
        // and ours is the very same octets
        val ours = ContentDiscovery.healthPayload(
            2,
            listOf(
                TorrentMetadata.unsignedOf("c3".repeat(20).unhex(), 1, "a", "udp://tracker.example.invalid:80", 0).copy(seeders = 7, leechers = 42, lastCheck = 1337),
                TorrentMetadata.unsignedOf("c4".repeat(20).unhex(), 1, "b", "", 0).copy(seeders = 1, leechers = 2, lastCheck = 3),
            ),
        )
        assertArrayEquals(bytes, ours)
    }

    @Test fun deletedEntryIsSkippedNotBreaking() {
        val all = TorrentMetadata.readAll(hex("deleted_then_torrent"))
        assertEquals(listOf("Signed entry"), all.map { it.title })
        assertTrue(all.single().valid())
    }

    @Test fun reservedFlagsStaySigned() {
        val sk = Ipv8PrivateKey.generate()
        val e = TorrentMetadata.signedBy(sk, 1, ByteArray(20) { 3 }, 1, "t", "", 0, 1).copy(flags = 5)
        val signed = e.copy(signature = sk.sign(e.signedPart()))
        val back = TorrentMetadata.readAll(signed.serialized()).single()
        assertEquals(5, back.flags)
        assertTrue(back.valid())
    }

    @Test fun everyAnswerPacketFitsInOneDatagram() {
        val sk = Ipv8PrivateKey.generate()
        val cd = ContentDiscovery(Ipv8Node(sk), TriblerStore(10), bootstrap = { emptyList() })
        val entries = List(100) { i ->
            TorrentMetadata.signedBy(sk, i.toLong(), ByteArray(20) { (i + 1).toByte() }, 1L shl 40, "Titre assez long pour peser son poids, numéro $i, édition intégrale " + "x".repeat(i), "udp://tracker.example.invalid:6969/announce", 1_776_000_000, 1)
                .copy(seeders = 99_999, leechers = 99_999, lastCheck = 1_776_000_000)
        } + TorrentMetadata.unsignedOf(ByteArray(20) { 9 }, 1, "y".repeat(4000), "", 0)
        val chunks = cd.chunks(entries)
        assertEquals(100, chunks.sumOf { it.size }) // only the entry that can never fit is left out
        assertTrue(chunks.all { cd.packetSize(it) <= Packets.MAX_PACKET })
        assertTrue(chunks.size in 15..60)
    }

    @Test fun magnetOfAnEntry() {
        val e = TorrentMetadata.unsignedOf(ByteArray(20) { 0xab.toByte() }, 123, "Mon fichier", "udp://t.example.invalid:80/announce", 0)
        assertEquals("magnet:?xt=urn:btih:" + "ab".repeat(20) + "&dn=Mon%20fichier&xl=123&tr=udp%3A%2F%2Ft.example.invalid%3A80%2Fannounce", e.magnet())
    }

    @Test fun storeIsBoundedAndSearchesWords() {
        val s = TriblerStore(capacity = 3)
        fun e(i: Int, t: String, seeders: Int = 0) = TorrentMetadata.unsignedOf(ByteArray(20) { i.toByte() }, 1, t, "", 0).copy(seeders = seeders)
        s.add(e(1, "Élise et le chat"))
        s.add(e(2, "Le chat botté", seeders = 5))
        s.add(e(3, "Un chien"))
        s.add(e(4, "Chat noir", seeders = 1))
        assertEquals(3, s.size())
        assertNull(s.byInfohash(ByteArray(20) { 1 }))
        assertEquals(listOf("Le chat botté", "Chat noir"), s.search(listOf("CHAT")).map { it.title })
        assertEquals(listOf("Le chat botté"), s.search(listOf("chat", "botte")).map { it.title })
        assertTrue(s.updateHealth(ByteArray(20) { 3 }, 9, 1, 10))
        assertFalse(s.updateHealth(ByteArray(20) { 9 }, 9, 1, 10))
        assertEquals(3, s.alive().size)
        s.add(e(5, " "))
        assertEquals(3, s.size())
    }

    @Test fun ftsQueryAsTribler() {
        assertEquals("\"Ubuntu\" \"26\" \"04\"", ContentDiscovery.ftsQuery("Ubuntu 26.04"))
        assertNull(ContentDiscovery.ftsQuery(" -- "))
    }
}
