package fr.lillite.partage.bittorrent.vuze.chat

import fr.lillite.partage.bittorrent.i2p.Bencode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * LF-18: the pieces of azmsgsync's format against values made by BiglyBT's own code (BloomFilterAddOnly,
 * CryptoECCUtils of BiglyBT 4.2, run once to produce the vectors below).
 */
class MsgSyncCodecsTest {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    @Test
    fun theBloomIsBiglyBtsBitForBit() {
        // BloomFilterFactory.createAddOnly(64), then these 7 values added: max 65, count 7, map 255f24aa682f090601
        val b = MsgSyncBloom(64)
        val values = (0 until 6).map { i -> byteArrayOf(i.toByte(), (i * 7).toByte(), (200 + i).toByte(), 1, 2, 3, 4, 5, (i * 31).toByte()) } +
            listOf("partage-p2p".toByteArray())
        values.forEach(b::add)
        val m = b.toMap()
        assertEquals(65L, m["_max"])
        assertEquals(7L, m["_count"])
        assertEquals("255f24aa682f090601", hex(m["map"] as ByteArray))
        assertEquals(".BloomFilterAddOnly", m["_impl"])
        values.forEach { assertTrue(it in b) }

        // through bencoding, as it travels
        val back = MsgSyncBloom.fromMap(Bencode.decode(Bencode.encode(m)) as Map<*, *>)!!
        values.forEach { assertTrue(it in back) }
        assertFalse("une valeur jamais ajoutée", "absente".toByteArray() in back)
    }

    @Test
    fun aStrangeBloomIsRefused() {
        val ok = MsgSyncBloom(64).toMap()
        fun with(k: String, v: Any) = Bencode.decode(Bencode.encode(ok + (k to v))) as Map<*, *>
        assertNull("autre réalisation", MsgSyncBloom.fromMap(with("_impl", ".BloomFilterAddRemove4Bit")))
        assertNull("taille paire", MsgSyncBloom.fromMap(with("_max", 64L)))
        assertNull("trop grand", MsgSyncBloom.fromMap(with("_max", (MsgSyncBloom.MAX_SIZE + 1).toLong())))
        assertNull("carte de la mauvaise longueur", MsgSyncBloom.fromMap(with("map", ByteArray(3))))
    }

    @Test
    fun aSignatureOfBiglyBtIsAcceptedAndOursCheckOut() {
        // CryptoECCUtils.createKeys() and SHA1withECDSA over « uid12345 » « msgid678 » « contenu », by BiglyBT
        val pub = hex("04ba763520177c9a1f4eefa8af20d9dd8cf97690acb383bc0bf61b24132940f7b99998034afa1cb0a29c71b3bdcaa42374")
        val pri = hex("00f4ae6674d329459028fd6f1d98bf46d7eac3565984a3e24c")
        val sig = hex("30350218595ee9db31dd711ffdac81140e2c2748d48e010e7b07d75c021900b739811f3fc1fbb711fdf5ccd794c505d0002844ea7e9071")
        val parts = arrayOf("uid12345".toByteArray(), "msgid678".toByteArray(), "contenu".toByteArray())
        assertTrue(MsgSyncCrypto.verify(pub, sig, *parts))
        assertFalse("autre contenu", MsgSyncCrypto.verify(pub, sig, parts[0], parts[1], "contenue".toByteArray()))
        val tampered = sig.copyOf().also { it[10] = (it[10].toInt() xor 1).toByte() }
        assertFalse("signature modifiée", MsgSyncCrypto.verify(pub, tampered, *parts))
        assertFalse("DER allongé (non strict)", MsgSyncCrypto.verify(pub, sig + byteArrayOf(0), *parts))
        assertFalse("clé hors de la courbe", MsgSyncCrypto.verify(pub.copyOf().also { it[30] = (it[30].toInt() xor 1).toByte() }, sig, *parts))

        // our signature with BiglyBT's private key: the same public key checks it
        val ours = MsgSyncCrypto.sign(MsgSyncCrypto.Keys(pub, pri), *parts)
        assertTrue(MsgSyncCrypto.verify(pub, ours, *parts))

        val k = MsgSyncCrypto.newKeys()
        assertEquals("point non compressé de prime192v2", 49, k.publicKey.size)
        assertTrue(MsgSyncCrypto.validKey(k.publicKey))
        assertTrue(MsgSyncCrypto.verify(k.publicKey, MsgSyncCrypto.sign(k, "x".toByteArray()), "x".toByteArray()))
    }

    @Test
    fun roomKeysAndTheirSecret() {
        val name = "BiglyBT: General: Help".toByteArray()
        val listen = MsgSyncCrypto.listenKey(name)
        assertEquals(20, listen.size)
        val base = MsgSyncCrypto.sha1("com.vuze.plugins.azmsgsync.MsgSyncHandler".toByteArray())
        val sha = MsgSyncCrypto.sha1(name)
        assertArrayEquals(ByteArray(20) { (sha[it].toInt() xor base[it].toInt()).toByte() }, listen)
        val peek = MsgSyncCrypto.peekKey(name)
        assertEquals((listen[1].toInt() xor 1).toByte(), peek[1])

        val secret = MsgSyncCrypto.generalSecret(name)
        assertEquals(16, secret.size)
        val sealed = MsgSyncCrypto.encrypt(secret, "bonjour".toByteArray())
        assertEquals("IV + un bloc", 32, sealed.size)
        assertEquals("bonjour", MsgSyncCrypto.decrypt(secret, sealed)!!.toString(Charsets.UTF_8))
        assertNull("autre salon", MsgSyncCrypto.decrypt(MsgSyncCrypto.generalSecret("autre".toByteArray()), sealed)?.takeIf { it.contentEquals("bonjour".toByteArray()) })
        assertNull("longueur impossible", MsgSyncCrypto.decrypt(secret, sealed.copyOf(31)))
    }

    @Test
    fun aChatPayloadTellsNothingMoreThanItsText() {
        val p = ChatPayload("salut é", "moi", previous = ByteArray(8) { 1 }, sequence = 3)
        val m = Bencode.decode(p.encode()) as Map<*, *>
        assertEquals(setOf("msg", "nick", "pre", "seq"), m.keys)
        val back = ChatPayload.decode(p.encode())!!
        assertEquals("salut é", back.message)
        assertEquals("moi", back.nick)
        assertEquals(3L, back.sequence)
        // BiglyBT's own payload with its time zone: read, the zone ignored
        val theirs = Bencode.encode(mapOf("msg" to "hi".toByteArray(), "nick" to "x".repeat(80).toByteArray(), "zo" to 3600L))
        assertEquals(ChatPayload.MAX_NICK, ChatPayload.decode(theirs)!!.nick.length)
        assertNull("pas un message de chat", ChatPayload.decode(Bencode.encode(mapOf("x" to 1L))))
    }

    @Test
    fun contactsAndAddressesAsBiglyBtWritesThem() {
        val c = MsgSyncWire.contactOf(Bencode.decode(Bencode.encode(mapOf("v" to 55L, "p" to 6881L, "a" to byteArrayOf(1, 2, 3, 4)))))!!
        assertEquals("1.2.3.4:6881", MsgSyncWire.address(c))
        assertEquals(55, c.version)
        val v6 = MsgSyncWire.contactOf(mapOf("v" to 55L, "p" to 80L, "a" to byteArrayOf(0x20, 0x01, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1)))!!
        assertEquals("forme de Java (getHostAddress), jamais abrégée", "2001:0:0:0:0:0:0:1:80", MsgSyncWire.address(v6))
        assertNull("port nul", MsgSyncWire.contactOf(mapOf("v" to 55L, "p" to 0L, "a" to byteArrayOf(1, 2, 3, 4))))
        assertNull("nom d'hôte (I2P) refusé sur la DHT Vuze", MsgSyncWire.contactOf(mapOf("v" to 55L, "p" to 1L, "h" to "x.i2p".toByteArray())))
        assertNull("gzip qui gonfle trop", MsgSyncWire.gunzip(MsgSyncWire.gzip(ByteArray(100_000)), 1_000))
    }
}
