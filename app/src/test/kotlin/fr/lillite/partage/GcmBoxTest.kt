package fr.lillite.partage

import fr.lillite.partage.core.security.PrivateStore
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator

/** Ce que l'appli scelle se relit, même vide. */
class GcmBoxTest {
    @get:Rule val tmp = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @After fun noSealer() { PrivateStore.sealer = null }

    @Test fun whatIsSealedOpensEvenEmpty() {
        for (plain in listOf(ByteArray(0), byteArrayOf(1), ByteArray(5_000) { it.toByte() })) {
            assertArrayEquals(plain, GcmBox.open(GcmBox.seal(key, plain)) { key })
        }
    }

    @Test fun aCutOrChangedFileIsStillRefused() {
        val sealed = GcmBox.seal(key, ByteArray(0))
        assertThrows(IllegalArgumentException::class.java) { GcmBox.open(sealed.copyOf(sealed.size - 1)) { key } }
        sealed[20] = (sealed[20] + 1).toByte()
        assertThrows(AEADBadTagException::class.java) { GcmBox.open(sealed) { key } }
    }

    /** Une liste vidée par l'utilisateur, ou des statistiques encore vides, mettaient un fichier « illisible » de côté à chaque lancement. */
    @Test fun anEmptyPrivateFileIsNotTakenForDamagedAtEachStart() {
        PrivateStore.sealer = object : PrivateStore.Sealer {
            override fun seal(plain: ByteArray) = GcmBox.seal(key, plain)
            override fun open(sealed: ByteArray) = GcmBox.open(sealed) { key }
        }
        val f = File(tmp.root, "statistiques-trafic.tsv")
        repeat(3) {
            PrivateStore.writeText(f, "")
            assertTrue(PrivateStore.isSealed(f))
            assertEquals("", PrivateStore.readText(f))
        }
        assertEquals(listOf(f.name), tmp.root.list()!!.toList())
    }
}
