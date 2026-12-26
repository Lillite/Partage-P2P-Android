package fr.lillite.partage.ed2k

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class IdentityStoreTest {
    /** Stand-in for the Keystore: XOR with a key, and a marker to detect foreign data. */
    private class XorSealer(private val k: Byte) : SecretSealer {
        override fun seal(plain: ByteArray) = byteArrayOf(0x53) + plain.map { (it.toInt() xor k.toInt()).toByte() }
        override fun open(sealed: ByteArray): ByteArray {
            require(sealed.isNotEmpty() && sealed[0] == 0x53.toByte())
            return sealed.drop(1).map { (it.toInt() xor k.toInt()).toByte() }.toByteArray()
        }
    }

    @Test fun plainKeyIsSealedThenErased() {
        val dir = Files.createTempDirectory("id").toFile()
        val key = RsaKey.generate()
        val plain = RsaKey.toCryptKeyDat(key)
        File(dir, "cryptkey.dat").writeBytes(plain)
        val store = IdentityStore(dir, XorSealer(0x5A))
        assertEquals(key.n, store.loadOrCreate().n)
        assertFalse("copie en clair effacée", File(dir, "cryptkey.dat").exists())
        val sealed = File(dir, "cryptkey.sealed").readBytes()
        assertFalse("pas de clé en clair dans le fichier scellé", String(sealed, Charsets.ISO_8859_1).contains(String(plain, Charsets.ISO_8859_1).take(20)))
        assertArrayEquals(plain, IdentityStore(dir, XorSealer(0x5A)).read())
    }

    @Test fun lostKeystoreKeyGivesNewIdentity() {
        val dir = Files.createTempDirectory("id").toFile()
        val first = IdentityStore(dir, XorSealer(1)).loadOrCreate()
        val other = object : SecretSealer {
            override fun seal(plain: ByteArray) = plain
            override fun open(sealed: ByteArray): ByteArray = error("clé perdue")
        }
        val second = IdentityStore(dir, other).loadOrCreate()
        assertNotEquals(first.n, second.n)
        assertTrue(dir.list()!!.any { it.startsWith("cryptkey.sealed.illisible") })
    }

    @Test fun aPassingKeystoreErrorKeepsTheIdentity() {
        val dir = Files.createTempDirectory("id").toFile()
        val first = IdentityStore(dir, XorSealer(1)).loadOrCreate()
        var failures = 1
        val capricious = object : SecretSealer {
            override fun seal(plain: ByteArray) = XorSealer(1).seal(plain)
            override fun open(sealed: ByteArray): ByteArray = if (failures-- > 0) error("Keystore occupé") else XorSealer(1).open(sealed)
        }
        // l'erreur passe avant la fin du lancement
        assertEquals(first.n, IdentityStore(dir, capricious).loadOrCreate().n)
        // elle dure tout le lancement, et ne scelle pas non plus : la clé revient au lancement suivant
        val down = object : SecretSealer {
            override fun seal(plain: ByteArray): ByteArray = error("Keystore occupé")
            override fun open(sealed: ByteArray): ByteArray = error("Keystore occupé")
        }
        IdentityStore(dir, down).loadOrCreate()
        failures = 1 // et sa première lecture échoue encore
        assertEquals(first.n, IdentityStore(dir, capricious).loadOrCreate().n)
        assertEquals(first.n, IdentityStore(dir, XorSealer(1)).loadOrCreate().n)
    }

    @Test fun withoutSealerStaysCompatibleWithEmule() {
        val dir = Files.createTempDirectory("id").toFile()
        val k = IdentityStore(dir, null).loadOrCreate()
        assertEquals(k.n, RsaKey.fromCryptKeyDat(File(dir, "cryptkey.dat").readBytes()).n)
    }
}
