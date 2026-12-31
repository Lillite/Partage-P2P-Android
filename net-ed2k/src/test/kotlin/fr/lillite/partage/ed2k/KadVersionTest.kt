package fr.lillite.partage.ed2k

import fr.lillite.partage.core.files.deleteTree
import org.dkf.jed2k.crypt.UdpObfuscation
import org.dkf.jed2k.kad.DhtTracker
import org.dkf.jed2k.kad.IndexedImpl
import org.dkf.jed2k.protocol.Endpoint
import org.dkf.jed2k.protocol.Hash
import org.dkf.jed2k.protocol.kad.Kad2FirewalledUdp
import org.dkf.jed2k.protocol.kad.Kad2HelloRes
import org.dkf.jed2k.protocol.kad.Kad2HelloResAck
import org.dkf.jed2k.protocol.kad.Kad2PublishKeysReq
import org.dkf.jed2k.protocol.kad.Kad2SearchRes
import org.dkf.jed2k.protocol.kad.KadEndpoint
import org.dkf.jed2k.protocol.kad.KadEntry
import org.dkf.jed2k.protocol.kad.KadId
import org.dkf.jed2k.protocol.kad.KadSearchEntry
import org.dkf.jed2k.protocol.kad.PacketCombiner
import org.dkf.jed2k.protocol.tag.Tag
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * RS-44: Kad 0x0a as eMule 0.72a. Packets against eMule's layout (golden bytes), the verify keys
 * (eMule's derivation, both obfuscation forms) and the hello handshake with a fake eMule node.
 */
class KadVersionTest {
    private val trackers = mutableListOf<DhtTracker>()
    private val fakes = mutableListOf<FakeKadNode>()

    @After fun tearDown() {
        trackers.forEach { it.abort() }
        fakes.forEach { it.close() }
    }

    private fun bindable(a: String) = runCatching { DatagramSocket(InetSocketAddress(a, 0)).close() }.isSuccess

    private fun tracker(version: Byte = PacketCombiner.KADEMLIA_VERSION, secret: Int = 0x0BADCAFE, at: String = US): DhtTracker {
        assumeTrue("adresses $US, $FAKE et $at absentes : test ignoré", bindable(US) && bindable(FAKE) && bindable(at))
        val port = DatagramSocket(InetSocketAddress(at, 0)).use { it.localPort }
        val t = DhtTracker(port, KadId(Hash.random(false)), null)
        t.bindAddress = InetAddress.getByName(at)
        t.guard.isAllowLan = true
        t.kadVersion = version
        t.udpKeySecret = secret
        t.start()
        trackers += t
        ports[t] = port
        hosts[t] = at
        Thread.sleep(300)
        return t
    }

    private fun fake() = FakeKadNode(FAKE).also { fakes += it }

    private fun wire(id: KadId) = ByteBuffer.allocate(16).also { id.put(it) }.array()

    private val ports = HashMap<DhtTracker, Int>()
    private val hosts = HashMap<DhtTracker, String>()

    private fun usAt(t: DhtTracker) = InetSocketAddress(hosts.getValue(t), ports.getValue(t))

    private fun endpointIp(a: String) = Endpoint.fromInet(InetSocketAddress(a, 1)).ip

    private fun packed(p: org.dkf.jed2k.protocol.Serializable): ByteArray {
        val b = ByteBuffer.allocate(1024).order(ByteOrder.LITTLE_ENDIAN)
        PacketCombiner().pack(p, b)
        b.flip()
        return ByteArray(b.remaining()).also { b.get(it) }
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    // ---- verify keys and obfuscation ----

    /**
     * Vectors computed by hand (Python hmac/hashlib) for our own derivation: HMAC-SHA-256 keyed
     * with the secret over the IP, first word modulo 0xFFFFFFFE, plus 1. Only we compute this key
     * (the other client echoes it back as an opaque value), so it need not be eMule's MD5.
     */
    @Test fun verifyKeyIsOurHmacDerivation() {
        assertEquals(0x5561E407, UdpObfuscation.verifyKey(0x12345678, endpointIp("10.77.0.2")))
        assertEquals(0xB0B3325A.toInt(), UdpObfuscation.verifyKey(0xDEADBEEF.toInt(), endpointIp("1.2.3.4")))
        assertEquals(0xCF0AB9AF.toInt(), UdpObfuscation.verifyKey(1, 0))
        // never 0 (0 means "no key" on the wire), different per address and per secret
        val keys = (0 until 256).map { UdpObfuscation.verifyKey(7, it) }
        assertTrue(keys.none { it == 0 })
        assertEquals(256, keys.toSet().size)
        assertTrue(UdpObfuscation.verifyKey(7, 1) != UdpObfuscation.verifyKey(8, 1))
    }

    /**
     * eMule's case 2 (key = MD5(receiver verify key LE, random)): golden packet built by hand (Python,
     * MD5 + RC4): marker 0x42, random 34 12, one padding byte, keys R and S, KADEMLIA2_PING.
     */
    @Test fun receiverKeyFormDecryptsWithBothVerifyKeys() {
        val enc = intArrayOf(0x42, 0x34, 0x12, 0x8C, 0x8B, 0xDE, 0xDB, 0xC2, 0x18, 0xDF, 0x38, 0x66, 0x07, 0x32, 0x9F, 0xF7, 0xB5, 0x8D, 0x15)
            .map { it.toByte() }.toByteArray()
        val p = UdpObfuscation.decryptKadVerifyKeyKeys(enc, enc.size, 0x0A0B0C0D)!!
        assertArrayEquals(byteArrayOf(0xE4.toByte(), 0x60), p.packet)
        assertEquals(0x0A0B0C0D, p.receiverKey)
        assertEquals(0x11223344, p.senderKey)
        assertTrue(p.byReceiverKey)
        assertNull("autre clé", UdpObfuscation.decryptKadVerifyKeyKeys(enc, enc.size, 0x0A0B0C0E))
        assertNull("pas la forme ID", UdpObfuscation.decryptKadKeys(enc, enc.size, ByteArray(16)))
    }

    /** Our encryption, both forms, read back by the test's own copy of eMule's decryption. */
    @Test fun encryptionInBothFormsMatchesEmuleLayout() {
        val plain = byteArrayOf(0xE4.toByte(), 0x22) + ByteArray(17) { it.toByte() }
        val id = ByteArray(16) { (0x30 + it).toByte() }
        val byId = UdpObfuscation.encryptKad(plain, id, 0x01020304, 0x05060708, java.util.Random(7))!!
        assertEquals("marqueur forme ID (bits 00)", 0, byId[0].toInt() and 3)
        val a = EmuleKadCrypt.decrypt(byId, id)!!
        assertArrayEquals(plain, a.packet)
        assertEquals(0x01020304, a.receiverKey)
        assertEquals(0x05060708, a.senderKey)
        val byKey = UdpObfuscation.encryptKad(plain, null, 0x01020304, 0x05060708, java.util.Random(8))!!
        assertEquals("marqueur clé du destinataire (bits 10)", 2, byKey[0].toInt() and 3)
        val b = EmuleKadCrypt.decrypt(byKey, null, 0x01020304)!!
        assertArrayEquals(plain, b.packet)
        assertEquals(0x05060708, b.senderKey)
        // a zero ID means no ID (eMule's isnulmd4): the receiver key then
        assertEquals(2, UdpObfuscation.encryptKad(plain, ByteArray(16), 9, 1, java.util.Random(9))!![0].toInt() and 3)
        assertNull("ni ID ni clé : en clair", UdpObfuscation.encryptKad(plain, null, 0, 1, java.util.Random(9)))
        // eMule's packet in our decryption, both forms
        val emule = EmuleKadCrypt.encrypt(plain, id, 0x11, 0x22)
        assertArrayEquals(plain, UdpObfuscation.decryptKadKeys(emule, emule.size, id)!!.packet)
        val emule2 = EmuleKadCrypt.encrypt(plain, null, 0x33, 0x44)
        val k = UdpObfuscation.decryptKadVerifyKeyKeys(emule2, emule2.size, 0x33)!!
        assertEquals(0x44, k.senderKey)
    }

    // ---- packets, golden bytes from eMule's layout ----

    @Test fun newPacketsHaveEmuleLayout() {
        val id = KadId(Hash.fromString("00112233445566778899AABBCCDDEEFF"))
        val idHex = hex(wire(id))
        // KADEMLIA2_HELLO_RES_ACK: <our KadID 16><uint8 0 tags> (Process_KADEMLIA2_HELLO_RES)
        assertEquals("e422" + idHex + "00", hex(packed(Kad2HelloResAck(id))))
        // KADEMLIA2_FIREWALLUDP: <uint8 errorAlreadyKnown><uint16 port>
        assertEquals("e462" + "00" + "3412", hex(packed(Kad2FirewalledUdp(false, 0x1234))))
        assertEquals("e462" + "01" + "3412", hex(packed(Kad2FirewalledUdp(true, 0x1234))))
        // a hello with TAG_KADMISCOPTIONS (CKadTagUInt8: type 9, name length 1, name 0xF2, value)
        val h = Kad2HelloRes().apply {
            kid = id
            portTcp.assign(4662)
            version.assign(PacketCombiner.KADEMLIA_VERSION)
            info.add(Tag.tag(Tag.TAG_KADMISCOPTIONS, null, 0x06.toByte()).kadForm())
        }
        assertEquals("e419" + idHex + "3612" + "0a" + "01" + "090100f206", hex(packed(h)))
        assertEquals(0x0a, PacketCombiner.KADEMLIA_VERSION.toInt())
        // TAG_KADAICHHASHRESULT (CKadTagBsob): type 0x0A, name 0x37, size, <count><popularity><hash>
        val aich = ByteArray(20) { (0xA0 + it).toByte() }
        val t = Tag.bsob(Tag.TAG_KADAICHHASHRESULT, byteArrayOf(1, 1) + aich).kadForm()
        val b = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN)
        t.put(b)
        assertEquals("0a010037" + "16" + "0101" + hex(aich), hex(b.array().copyOf(b.position())))
    }

    // ---- hello handshake with a fake eMule node ----

    /**
     * Our HELLO_REQ to a Kad 9 node goes keyed with its ID and carries our sender key; its HELLO_RES
     * asks for an ACK (TAG_KADMISCOPTIONS bit 2): we answer KADEMLIA2_HELLO_RES_ACK keyed with the
     * sender key of that HELLO_RES (eMule drops it otherwise and never verifies us).
     */
    @Test fun helloResAskingAckGetsHelloResAck() {
        val t = tracker()
        val f = fake()
        val fakeId = KadId().apply { get(ByteBuffer.wrap(f.idWire).order(ByteOrder.LITTLE_ENDIAN)) }
        t.addKadEntries(listOf(KadEntry(fakeId, KadEndpoint(endpointIp(FAKE), f.port, 4662), 9)))
        val req = f.expect(0x11)
        assertNotNull("HELLO_REQ chiffré avec son ID", req)
        assertEquals("forme ID", 0, req!!.marker and 3)
        assertEquals("version 0x0a", 0x0a, req.packet[2 + 16 + 2].toInt())
        assertEquals("pas encore de clé de sa part", 0, req.receiverKey)
        val ours = t.ourVerifyKey(endpointIp(FAKE))
        assertEquals("notre clé pour son IP", ours, req.senderKey)
        assertEquals(UdpObfuscation.verifyKey(0x0BADCAFE, endpointIp(FAKE)), ours)
        val senderKey = f.keyFor(InetAddress.getByName(US))
        // its HELLO_RES as eMule's SendMyDetails: keyed with our ID, our key as receiver key, ACK asked
        val res = FakeKadNode.hello(0x19, f.idWire, 4662, 9, misc = 0x04)
        f.send(EmuleKadCrypt.encrypt(res, wire(t.self), ours, senderKey), usAt(t))
        val ack = f.expect(0x22)
        assertNotNull("HELLO_RES_ACK attendu", ack)
        assertEquals("forme clé du destinataire", 2, ack!!.marker and 3)
        assertEquals(senderKey, ack.receiverKey)
        assertEquals(ours, ack.senderKey)
        assertEquals("e422" + hex(wire(t.self)) + "00", hex(ack.packet))
    }

    /**
     * A Kad 9 node's HELLO_REQ without our key: our HELLO_RES asks for an ACK; the contact enters our
     * table only once its ACK comes back keyed with the verify key we gave it.
     */
    @Test fun contactVerifiedAfterHelloResAck() {
        val t = tracker()
        val f = fake()
        val senderKey = f.keyFor(InetAddress.getByName(US))
        f.send(EmuleKadCrypt.encrypt(FakeKadNode.hello(0x11, f.idWire, 4662, 9), wire(t.self), 0, senderKey), usAt(t))
        val res = f.expect(0x19)
        assertNotNull("HELLO_RES attendu", res)
        assertEquals("chiffré avec son ID", 0, res!!.marker and 3)
        assertEquals(senderKey, res.receiverKey)
        val ours = t.ourVerifyKey(endpointIp(FAKE))
        assertEquals(ours, res.senderKey)
        val misc = FakeKadNode.miscOptions(res.packet)
        assertNotNull("TAG_KADMISCOPTIONS envoyé à un Kad 8+", misc)
        assertEquals("ACK demandé", 0x04, misc!! and 0x04)
        assertEquals("jamais « UDP firewalled »", 0, misc and 0x01)
        assertEquals(0, t.routingTableSize.left)
        // an ACK that does not carry our key proves nothing
        val ack = byteArrayOf(0xE4.toByte(), 0x22) + f.idWire + byteArrayOf(0)
        f.send(ack, usAt(t))
        Thread.sleep(1_500)
        assertEquals("ACK en clair refusé", 0, t.routingTableSize.left)
        f.send(EmuleKadCrypt.encrypt(ack, null, ours, senderKey), usAt(t))
        val until = System.currentTimeMillis() + 5_000
        while (t.routingTableSize.left == 0 && System.currentTimeMillis() < until) Thread.sleep(100)
        assertEquals("contact vérifié par l'ACK", 1, t.routingTableSize.left)
    }

    /** RS-44 fallback: Kad 0x05 sends its old packets: plain, version 5, no tag, no ACK asked. */
    @Test fun legacyFlagGivesTheOldPackets() {
        val t = tracker(PacketCombiner.KADEMLIA_VERSION_LEGACY)
        assertTrue(t.isLegacyKad)
        val f = fake()
        val fakeId = KadId().apply { get(ByteBuffer.wrap(f.idWire).order(ByteOrder.LITTLE_ENDIAN)) }
        t.addKadEntries(listOf(KadEntry(fakeId, KadEndpoint(endpointIp(FAKE), f.port, 4662), 9)))
        val req = f.expect(0x11)!!
        assertEquals("en clair", 0xE4, req.marker)
        assertEquals(5, req.packet[2 + 16 + 2].toInt())
        assertEquals("aucun tag", 0, req.packet[2 + 16 + 2 + 1].toInt())
        val senderKey = f.keyFor(InetAddress.getByName(US))
        f.send(EmuleKadCrypt.encrypt(FakeKadNode.hello(0x11, f.idWire, 4662, 9), wire(t.self), 0, senderKey), usAt(t))
        val res = f.expect(0x19)!!
        assertEquals("réponse en clair", 0xE4, res.marker)
        assertEquals(5, res.packet[2 + 16 + 2].toInt())
        assertNull("pas d'ACK demandé", FakeKadNode.miscOptions(res.packet))
        // an AICH hash is no longer sent to any node
        val e = KadSearchEntry(fakeId).apply { info.add(Tag.bsob(Tag.TAG_KADAICHHASHPUB, ByteArray(20))) }
        val r = Kad2PublishKeysReq().apply { sources.add(e) }
        assertNull(Tag.getTagById(Tag.TAG_KADAICHHASHPUB, r.withoutAich().sources.first().info))
    }

    // ---- AICH on keyword storage (Kad 9) ----

    private fun keywordPublish(keyword: ByteArray, file: ByteArray, aich: ByteArray): ByteArray {
        val name = "rs44 fichier.avi".toByteArray()
        val b = ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN)
        b.put(0xE4.toByte()).put(0x43).put(keyword).putShort(1).put(file).put(5)
        b.put(0x02).putShort(1).put(0x01).putShort(name.size.toShort()).put(name) // TAG_FILENAME
        b.put(0x03).putShort(1).put(0x02).putInt(123_456) // TAG_FILESIZE
        b.put(0x0A).putShort(1).put(0x36).put(20).put(aich) // TAG_KADAICHHASHPUB
        b.put(0x03).putShort(1).put(0x33).putInt(0x01020304) // TAG_PUBLISHINFO: result only
        b.put(0x0A).putShort(1).put(0x37).put(2).put(1).put(9) // TAG_KADAICHHASHRESULT: result only
        return b.array().copyOf(b.position())
    }

    /**
     * eMule's storer: TAG_PUBLISHINFO and TAG_KADAICHHASHRESULT of a publish are filtered, the
     * publisher's TAG_KADAICHHASHPUB is kept apart; a search answer carries TAG_KADAICHHASHRESULT
     * <count><popularity><hash> and never the 0x36 tag.
     */
    @Test fun keywordPublishAichIsAnsweredAsResultTag() {
        val t = tracker()
        val f = fake()
        val keyword = ByteArray(16) { (0x11 * (it % 15)).toByte() }
        val file = ByteArray(16) { (0xF0 - it).toByte() }
        val aich = ByteArray(20) { (0xA0 + it).toByte() }
        f.send(keywordPublish(keyword, file, aich), usAt(t))
        assertNotNull("KADEMLIA2_PUBLISH_RES", f.expect(0x4B))
        val search = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN).put(0xE4.toByte()).put(0x33).put(keyword).putShort(0).array()
        f.send(search, usAt(t))
        val res = f.expect(0x3B)
        assertNotNull("KADEMLIA2_SEARCH_RES", res)
        val hexRes = hex(res!!.packet)
        assertTrue("0x37 <1><1><hash>: $hexRes", hexRes.contains("0a010037" + "16" + "0101" + hex(aich)))
        assertFalse("0x36 jamais rendu", hexRes.contains("0a010036"))
        assertFalse("0x33 du publieur filtré", hexRes.contains("0301003304030201"))
        assertFalse("0x37 du publieur filtré", hexRes.contains("0a01003702"))
        // eMule's TAG_PUBLISHINFO, before the AICH tag: 1 name, 1 publisher, trust 10/1 → 1000
        assertTrue("0x33 <1><1><1000>: $hexRes", hexRes.contains("03010033" + "e8030101" + "0a010037"))
        val parsed = Kad2SearchRes().apply { get(ByteBuffer.wrap(res.packet, 2, res.packet.size - 2).order(ByteOrder.LITTLE_ENDIAN)) }
        assertEquals(1, parsed.results.size)
        assertEquals("rs44 fichier.avi", parsed.results.first().fileName)
    }

    /** eMule's CKeyEntry: one hash per publisher, popularity = publishers, at most 11 hashes in a result. */
    @Test fun aichResultHoldsAtMostElevenHashesWithTheirPopularity() {
        val idx = IndexedImpl()
        val keyword = KadId(Hash.random(false))
        val file = KadId(Hash.random(false))
        fun entry() = KadSearchEntry(file).apply { info.add(Tag.varInt(Tag.TAG_FILESIZE, 10)) }
        val h = (0 until 13).map { n -> ByteArray(20) { n.toByte() } }
        val now = org.dkf.jed2k.Time.currentTime()
        idx.addKeyword(keyword, entry(), now, 1L, h[0])
        idx.addKeyword(keyword, entry(), now, 2L, h[0])
        for (n in 1 until 13) idx.addKeyword(keyword, entry(), now, 10L + n, h[n])
        val p = idx.getFileByHash(keyword).single()
        val hashes = p.aichHashes()
        assertEquals(11, hashes.size)
        assertArrayEquals(h[0], hashes[0].key)
        assertEquals(2, hashes[0].value)
        val tag = Tag.getTagById(Tag.TAG_KADAICHHASHRESULT, idx.resultEntry(p).info)!!
        assertEquals(1 + 11 * 21, tag.bsobValue().size)
        assertEquals(11, tag.bsobValue()[0].toInt())
        // a republish without AICH takes the publisher's hash away
        idx.addKeyword(keyword, entry(), now, 1L, null)
        assertEquals(1, idx.getFileByHash(keyword).single().aichHashes()[0].value)
        // no hash at all: the stored entry itself, no tag
        val other = KadId(Hash.random(false))
        idx.addKeyword(other, KadSearchEntry(file), now, 3L, null)
        assertNull(Tag.getTagById(Tag.TAG_KADAICHHASHRESULT, idx.resultEntry(idx.getFileByHash(other).single()).info))
    }

    /** Our keyword publishes carry our verified AICH root (TAG_KADAICHHASHPUB, last), for Kad 9+ nodes only. */
    @Test fun keywordPublishCarriesAichOnlyForKad9Nodes() {
        val root = ByteArray(Aich.HASH) { (it + 1).toByte() }
        val f = KnownFile("/x/a.avi", "rs44 a.avi", 1000, 1, ByteArray(16) { 3 }, emptyList(), root)
        val dir = java.nio.file.Files.createTempDirectory("rs44-pub").toFile()
        val withAich = KadPublisher(dir, { null }, { emptyList() }, { null }, aich = { root }).keywordEntry(f)
        val tag = withAich.info.toList().last()
        assertEquals(Tag.TAG_KADAICHHASHPUB, tag.id)
        assertArrayEquals(root, tag.bsobValue())
        val none = KadPublisher(dir, { null }, { emptyList() }, { null }).keywordEntry(f)
        assertNull("racine non vérifiée : pas de tag", Tag.getTagById(Tag.TAG_KADAICHHASHPUB, none.info))
        val req = Kad2PublishKeysReq().apply { sources.add(withAich) }
        assertTrue(req.forVersion(9) === req)
        assertTrue(req.forVersion(10) === req)
        val old = req.forVersion(8)
        assertNull(Tag.getTagById(Tag.TAG_KADAICHHASHPUB, old.sources.first().info))
        assertNotNull("la requête partagée reste entière", Tag.getTagById(Tag.TAG_KADAICHHASHPUB, req.sources.first().info))
        dir.deleteTree()
    }

    // ---- review fixes ----

    /**
     * A keyword publish of [count] files, no AICH, each answered in 202 bytes (with the source IP and
     * TAG_PUBLISHINFO the storer adds): 40 of them made a 8116-byte answer, 8132 obfuscated.
     */
    private fun bigPublish(keyword: ByteArray, from: Int, count: Int): ByteArray {
        val b = ByteBuffer.allocate(8192).order(ByteOrder.LITTLE_ENDIAN)
        b.put(0xE4.toByte()).put(0x43).put(keyword).putShort(count.toShort())
        for (n in from until from + count) {
            val file = ByteArray(16) { (n * 7 + it).toByte() }
            val name = ("rs44 gros fichier numero %03d ".format(n) + "x".repeat(122) + ".avi").toByteArray()
            b.put(file).put(2)
            b.put(0x02).putShort(1).put(0x01).putShort(name.size.toShort()).put(name) // TAG_FILENAME
            b.put(0x03).putShort(1).put(0x02).putInt(1_000 + n) // TAG_FILESIZE
        }
        return b.array().copyOf(b.position())
    }

    /**
     * A search answer filled up to our output limit, obfuscated (16 bytes more), still fits our
     * own receive buffer: another node of ours gets every result (40 results, 8132 bytes obfuscated,
     * used to be cut at our 8128-byte buffer and lost).
     */
    @Test fun fullSizeSearchAnswerObfuscatedReachesOurOwnNode() {
        val t = tracker()
        val f = fake()
        val word = "rs44gros"
        val keyword = wire(DhtTracker.keywordId(word))
        f.send(bigPublish(keyword, 0, 40), usAt(t))
        assertNotNull(f.expect(0x4B))
        f.send(bigPublish(keyword, 40, 30), usAt(t))
        assertNotNull(f.expect(0x4B))
        // the answer to an obfuscated search is obfuscated, and full-size
        val senderKey = f.keyFor(InetAddress.getByName(US))
        val search = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN).put(0xE4.toByte()).put(0x33).put(keyword).putShort(0).array()
        f.send(EmuleKadCrypt.encrypt(search, wire(t.self), 0, senderKey), usAt(t))
        val (raw, _) = f.receive(10_000)!!
        assertEquals("forme clé du destinataire", 2, raw[0].toInt() and 3)
        assertTrue("réponse pleine : ${raw.size}", raw.size > 7_500)
        assertTrue("tient dans notre tampon : ${raw.size}", raw.size <= t.inputBufferLimit)
        // our own other node searches it: every result comes back whole
        val other = tracker(at = OTHER)
        other.addKadEntries(listOf(KadEntry(t.self, KadEndpoint(endpointIp(US), ports.getValue(t), 4662), PacketCombiner.KADEMLIA_VERSION)))
        val until = System.currentTimeMillis() + 10_000
        while (other.routingTableSize.left == 0 && System.currentTimeMillis() < until) Thread.sleep(100)
        assertEquals(1, other.routingTableSize.left)
        val found = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val done = java.util.concurrent.CountDownLatch(1)
        other.searchKeywords(word, object : org.dkf.jed2k.kad.Listener {
            override fun process(data: MutableList<KadSearchEntry>) {
                data.forEach { found += it.fileName }
                done.countDown()
            }
        })
        done.await(30, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals("70 résultats reçus entiers", 70, found.size)
        assertTrue("reçus obfusqués", other.obfuscationCounts[0] + other.obfuscationCounts[1] > 0)
        assertEquals("place des 16 octets d'obfuscation", 8128 - UdpObfuscation.KAD_OVERHEAD, t.outputBufferLimit)
        assertEquals("tampon de réception d'eMule", 8192, t.inputBufferLimit)
    }

    /** A packet from a victim's IP that changes its sender key without our verify key does not replace it (eMule's CRoutingZone::Add). */
    @Test fun spoofedPacketDoesNotReplaceSenderKey() {
        val t = tracker()
        val f = fake()
        val ping = byteArrayOf(0xE4.toByte(), 0x60)
        val first = 0x11111111
        f.send(EmuleKadCrypt.encrypt(ping, wire(t.self), 0, first), usAt(t))
        assertNotNull(f.receive(5_000))
        // the "spoofed" one: same IP, another key, no verify key of ours
        f.send(EmuleKadCrypt.encrypt(ping, wire(t.self), 0, 0x22222222), usAt(t))
        assertNotNull(f.receive(5_000))
        fun helloKey(): Int {
            t.hello(InetSocketAddress(FAKE, f.port))
            val (raw, _) = f.receive(5_000)!!
            assertEquals("forme clé du destinataire", 2, raw[0].toInt() and 3)
            for (k in listOf(first, 0x22222222, 0x33333333)) if (EmuleKadCrypt.decrypt(raw, null, k)?.packet?.get(1) == 0x11.toByte()) return k
            throw AssertionError("clé inconnue")
        }
        assertEquals("la clé déjà gardée reste", first, helloKey())
        // a packet that proves the IP (our verify key) may change it
        f.send(EmuleKadCrypt.encrypt(ping, wire(t.self), t.ourVerifyKey(endpointIp(FAKE)), 0x33333333), usAt(t))
        assertNotNull(f.receive(5_000))
        assertEquals(0x33333333, helloKey())
    }

    /** eMule's CKadUDPKey::GetKeyValue: a key received under another external IP of ours (0 included) is not used. */
    @Test fun senderKeyFromAnotherExternalIpIsNotUsed() {
        val t = tracker()
        val f = fake()
        f.send(EmuleKadCrypt.encrypt(byteArrayOf(0xE4.toByte(), 0x60), wire(t.self), 0, 0x44444444), usAt(t))
        assertNotNull(f.receive(5_000))
        t.hello(InetSocketAddress(FAKE, f.port))
        assertEquals("même IP externe (inconnue) : la clé sert", 2, f.receive(5_000)!!.first[0].toInt() and 3)
        // our external IP becomes known: the key, stored under 0, no longer counts
        val node = DhtTracker::class.java.getDeclaredField("node").apply { isAccessible = true }.get(t) as org.dkf.jed2k.kad.NodeImpl
        org.dkf.jed2k.kad.FirewallCheck::class.java.getDeclaredField("externalIp").apply { isAccessible = true }.setInt(node.firewall, endpointIp("1.2.3.4"))
        t.hello(InetSocketAddress(FAKE, f.port))
        assertEquals("en clair", 0xE4, f.receive(5_000)!!.first[0].toInt() and 0xFF)
    }

    /** A Kad 9 HELLO_REQ carrying the verify key we gave it proves its IP: added at once, no ACK asked. */
    @Test fun helloReqWithOurKeyIsAddedWithoutAck() {
        val t = tracker()
        val f = fake()
        val senderKey = f.keyFor(InetAddress.getByName(US))
        val ours = t.ourVerifyKey(endpointIp(FAKE))
        f.send(EmuleKadCrypt.encrypt(FakeKadNode.hello(0x11, f.idWire, 4662, 9), wire(t.self), ours, senderKey), usAt(t))
        val res = f.expect(0x19)
        assertNotNull("HELLO_RES attendu", res)
        val misc = FakeKadNode.miscOptions(res!!.packet)
        assertEquals("pas d'ACK demandé", 0, (misc ?: 0) and 0x04)
        assertEquals("contact ajouté sans ACK", 1, t.routingTableSize.left)
        assertEquals("aucun ACK attendu", 0, t.helloAckCounts[0])
    }

    private fun ip(a: String) = endpointIp(a).toLong() and 0xFFFFFFFFL

    /** eMule's CKeyEntry: at most 100 publishers per entry, the oldest leaves first and takes its hash count along. */
    @Test fun publishersPerEntryAreCappedAndCountsFollow() {
        val idx = IndexedImpl()
        val keyword = KadId(Hash.random(false))
        val file = KadId(Hash.random(false))
        val now = org.dkf.jed2k.Time.currentTime()
        val a = ByteArray(20) { 1 }
        val b = ByteArray(20) { 2 }
        for (n in 0 until 150) idx.addKeyword(keyword, KadSearchEntry(file), now, 0x0100000AL + (n.toLong() shl 24), if (n < 60) a else b)
        val p = idx.getFileByHash(keyword).single()
        assertEquals(IndexedImpl.Published.MAX_PUBLISHERS, p.publisherCount())
        assertEquals(100, idx.publishTracking.total())
        // publishers 0..49 left: 10 with a, 90 with b
        val h = p.aichHashes()
        assertEquals(2, h.size)
        assertArrayEquals(a, h[0].key)
        assertEquals(10, h[0].value)
        assertEquals(90, h[1].value)
        // a publisher changes its hash, another drops it
        idx.addKeyword(keyword, KadSearchEntry(file), now, 0x0100000AL + (55L shl 24), b)
        idx.addKeyword(keyword, KadSearchEntry(file), now, 0x0100000AL + (149L shl 24), null)
        assertEquals(9, p.aichHashes()[0].value)
        assertEquals(90, p.aichHashes()[1].value)
        // distinct hashes are capped: a 13th one is not kept while all 12 are reported
        val q = KadId(Hash.random(false))
        for (n in 0 until 13) idx.addKeyword(q, KadSearchEntry(file), now, 0x0200000AL + (n.toLong() shl 24), ByteArray(20) { n.toByte() })
        val pq = idx.getFileByHash(q).single()
        assertEquals(13, pq.publisherCount())
        assertEquals(IndexedImpl.Published.MAX_AICH_RESULTS, pq.aichHashes().size)
        // one that no publisher reports any more makes room
        idx.addKeyword(q, KadSearchEntry(file), now, 0x0200000AL, null)
        idx.addKeyword(q, KadSearchEntry(file), now, 0x0200000AL + (20L shl 24), ByteArray(20) { 99 })
        assertEquals("la place libérée resservie", 99.toByte(), pq.aichHashes()[0].key[0])
        assertEquals(IndexedImpl.Published.MAX_AICH_RESULTS, pq.aichHashes().size)
        // publishers silent for 24 h go, with their counts
        val later = now + IndexedImpl.KADEMLIAREPUBLISHTIMEK + 1
        idx.addKeyword(keyword, KadSearchEntry(file), later, 0x0300000AL, a)
        assertEquals(1, p.publisherCount())
        assertEquals(1, p.aichHashes().single().value)
    }

    /** The whole index tracks at most MAX_TRACKED_PUBLISHERS publisher records; an entry that leaves frees its own. */
    @Test fun trackedPublishersHaveAGlobalCap() {
        val idx = IndexedImpl()
        val now = org.dkf.jed2k.Time.currentTime()
        val cap = IndexedImpl.PublishTracking.MAX_TRACKED_PUBLISHERS
        var n = 0L
        while (idx.publishTracking.total() < cap) {
            val kw = KadId(Hash.random(false))
            val file = KadId(Hash.random(false))
            repeat(100) { idx.addKeyword(kw, KadSearchEntry(file), now, ++n, null) }
        }
        val kw = KadId(Hash.random(false))
        val file = KadId(Hash.random(false))
        idx.addKeyword(kw, KadSearchEntry(file), now, ++n, null)
        assertEquals("plafond global", cap, idx.publishTracking.total())
        val p = idx.getFileByHash(kw).single()
        assertEquals("entrée gardée, publieur non suivi", 0, p.publisherCount())
        assertNull("sans publieur suivi : pas de TAG_PUBLISHINFO", Tag.getTagById(Tag.TAG_PUBLISHINFO, idx.resultEntry(p).info))
        // an old entry evicted from its keyword frees its records
        val old = KadId(Hash.random(false))
        val ix2 = IndexedImpl()
        repeat(5) { ix2.addKeyword(old, KadSearchEntry(file), now, 100L + it, null) }
        assertEquals(5, ix2.publishTracking.total())
        // the index is full: the oldest entry of that keyword goes
        var fillers = 0
        while (ix2.getFileByHash(old).any { it.entry.kid == file } && fillers < 2 * IndexedImpl.KAD_MAX_KEYWORD_FILES) {
            ix2.addKeyword(old, KadSearchEntry(KadId(Hash.random(false))), now)
            fillers++
        }
        assertFalse(ix2.getFileByHash(old).any { it.entry.kid == file })
        assertEquals("ses publieurs libérés", 0, ix2.publishTracking.total())
    }

    /** Results cost no rescan: 100 publishers with 12 hashes, 100 000 answers, well under a few seconds. */
    @Test fun aichResultCostIsNotQuadratic() {
        val idx = IndexedImpl()
        val keyword = KadId(Hash.random(false))
        val file = KadId(Hash.random(false))
        val now = org.dkf.jed2k.Time.currentTime()
        for (n in 0 until 100) idx.addKeyword(keyword, KadSearchEntry(file), now, n.toLong() shl 8, ByteArray(20) { (n % 12).toByte() })
        val p = idx.getFileByHash(keyword).single()
        val start = System.nanoTime()
        var size = 0
        repeat(100_000) { size += idx.resultEntry(p).info.size }
        val ms = (System.nanoTime() - start) / 1_000_000
        assertTrue("100 000 réponses en $ms ms", ms < 5_000)
        assertEquals(100_000 * 2, size)
        // inserts too: 200 000 republishes of 100 publishers
        val s2 = System.nanoTime()
        repeat(200_000) { k -> idx.addKeyword(keyword, KadSearchEntry(file), now, (k % 100).toLong() shl 8, ByteArray(20) { ((k / 100) % 12).toByte() }) }
        val ms2 = (System.nanoTime() - s2) / 1_000_000
        assertTrue("200 000 publications en $ms2 ms", ms2 < 5_000)
        assertEquals(100, p.aichHashes().sumOf { it.value })
    }

    /**
     * TAG_PUBLISHINFO as eMule's WriteTagListWithPublishInfo: uint32 <names 8><publishers 8><trust*100 16>,
     * after the stored tags and before TAG_KADAICHHASHRESULT; trust = sum of 10 / records of each publisher's /24.
     */
    @Test fun publishInfoTagLayout() {
        val idx = IndexedImpl()
        val keyword = KadId(Hash.random(false))
        val file = KadId(Hash.random(false))
        val now = org.dkf.jed2k.Time.currentTime()
        fun entry() = KadSearchEntry(file).apply { info.add(Tag.varInt(Tag.TAG_FILESIZE, 10)) }
        idx.addKeyword(keyword, entry(), now, ip("1.2.3.4"), ByteArray(20) { 5 })
        idx.addKeyword(keyword, entry(), now, ip("1.2.3.5"), null)
        idx.addKeyword(keyword, entry(), now, ip("5.6.7.8"), null)
        val r = idx.resultEntry(idx.getFileByHash(keyword).single())
        assertEquals(listOf(Tag.TAG_FILESIZE, Tag.TAG_PUBLISHINFO, Tag.TAG_KADAICHHASHRESULT), r.info.map { it.id })
        val b = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        r.info.toList()[1].put(b)
        // 10/2 + 10/2 + 10/1 = 20 -> 2000 = 0x07D0; 3 publishers; 1 name
        assertEquals("03010033" + "d0070301", hex(b.array().copyOf(b.position())))
        // the 1.2.3.0/24 block publishes another entry: its share of trust halves
        idx.addKeyword(KadId(Hash.random(false)), entry(), now, ip("1.2.3.9"), null)
        val trust = 10 / 3f + 10 / 3f + 10f
        assertEquals(0x0103_0000L or (100 * trust).toLong(), idx.getFileByHash(keyword).single().publishInfo(idx.publishTracking))
    }

    private companion object {
        const val US = "10.77.0.1"
        const val FAKE = "10.77.0.2"
        const val OTHER = "10.77.0.4"
    }
}
