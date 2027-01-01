package fr.lillite.partage.core.security

import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** Lot P of the « fonctions manquantes » list: one test per line (CF-78, 80, 82, 84). */
class TotpTest {
    // RFC 6238 appendix B, SHA-1, secret "12345678901234567890", 8 digits.
    private val key = "12345678901234567890".toByteArray()

    @Test fun rfc6238Vectors() {
        listOf(59L to "94287082", 1_111_111_109L to "07081804", 1_111_111_111L to "14050471", 1_234_567_890L to "89005924", 2_000_000_000L to "69279037", 20_000_000_000L to "65353130")
            .forEach { (t, code) -> assertEquals(code, Totp.code(key, t / 30, digits = 8)) }
    }

    @Test fun base32RoundTripAndRfc4648() {
        assertEquals("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", Totp.base32(key))
        assertArrayEquals(key, Totp.decodeBase32("gezd gnbv gy3t qojq gezd gnbv gy3t qojq"))
        val s = Totp.newSecret()
        assertEquals(32, s.length)
    }

    @Test fun verifyAcceptsNeighbourStepsOnlyOnce() {
        val secret = Totp.base32(key)
        val t = 1_234_567_890_000L
        val now = Totp.codeAt(secret, t)
        val step = Totp.verify(secret, now, t)
        assertNotNull(step)
        assertNull("jamais deux fois", Totp.verify(secret, now, t, lastStep = step!!))
        assertNotNull("30 s de décalage", Totp.verify(secret, Totp.codeAt(secret, t - 30_000), t))
        assertNull("90 s de décalage", Totp.verify(secret, Totp.codeAt(secret, t - 90_000), t))
        assertNull(Totp.verify(secret, "12345", t))
        assertTrue(Totp.uri(secret, "téléphone").startsWith("otpauth://totp/Partage%20P2P:t%C3%A9l%C3%A9phone?secret=$secret"))
    }
}

class AppLockTest {
    @Test fun asksAfterTheDelayOnly() {
        assertFalse(AppLock.mustAsk(LockMode.OFF, 0, 0, 0, 1_000))
        assertTrue("jamais déverrouillée", AppLock.mustAsk(LockMode.APP, 0, 0, 30, 1_000))
        assertFalse("toujours au premier plan", AppLock.mustAsk(LockMode.APP, 1_000, 500, 0, 99_000))
        assertFalse("revenue avant le délai", AppLock.mustAsk(LockMode.APP, 1_000, 2_000, 30, 31_000))
        assertTrue("revenue après le délai", AppLock.mustAsk(LockMode.APP, 1_000, 2_000, 30, 32_000))
        assertTrue("délai nul", AppLock.mustAsk(LockMode.MESSAGES, 1_000, 2_000, 0, 2_000))
        assertTrue("horloge reculée", AppLock.mustAsk(LockMode.APP, 1_000, 2_000, 30, 1_500))
    }

    @Test fun messagesModeCoversMessagesOnly() {
        assertTrue(AppLock.covers(LockMode.APP, false))
        assertFalse(AppLock.covers(LockMode.MESSAGES, false))
        assertTrue(AppLock.covers(LockMode.MESSAGES, true))
        assertEquals(LockMode.OFF, LockMode.of("nimporte"))
    }
}

class PrivateStoreTest {
    /** A test sealer: XOR, enough to see that the file is not the plain text. */
    private class Xor(val k: Byte) : PrivateStore.Sealer {
        override fun seal(plain: ByteArray) = ByteArray(plain.size) { (plain[it].toInt() xor k.toInt()).toByte() }
        override fun open(sealed: ByteArray) = seal(sealed)
    }

    @Test fun sealedOnDiskPlainFilesStillReadAndNeverLost() {
        val dir = Files.createTempDirectory("pp").toFile()
        val f = java.io.File(dir, "conversations.tsv")
        try {
            PrivateStore.sealer = null
            PrivateStore.writeText(f, "bonjour\tami\n")
            assertFalse(PrivateStore.isSealed(f))
            PrivateStore.sealer = Xor(0x5A)
            assertEquals("ancien fichier en clair lu", "bonjour\tami\n", PrivateStore.readText(f))
            PrivateStore.writeText(f, "bonjour\tami\n")
            assertTrue(PrivateStore.isSealed(f))
            assertFalse("illisible copié ailleurs", String(f.readBytes()).contains("bonjour"))
            assertEquals(listOf("bonjour\tami"), PrivateStore.readLines(f))
            // Setting turned off: sealed files still read, new writes plain.
            PrivateStore.sealWrites = false
            assertEquals("bonjour\tami\n", PrivateStore.readText(f))
            PrivateStore.writeText(f, "bonjour\tami\n")
            assertFalse(PrivateStore.isSealed(f))
            PrivateStore.sealWrites = true
            PrivateStore.writeText(f, "bonjour\tami\n")
            // Key gone: nothing read, and the file is kept, never overwritten.
            PrivateStore.sealer = object : PrivateStore.Sealer {
                override fun seal(plain: ByteArray) = plain
                override fun open(sealed: ByteArray): ByteArray = error("clé perdue")
            }
            assertNull(PrivateStore.readText(f))
            fun asides() = dir.listFiles()!!.count { it.name.startsWith("conversations.tsv.illisible-") }
            assertEquals("gardé à sa place tant que rien n'est écrit", 0, asides())
            assertTrue(PrivateStore.isSealed(f))
            // A second failure keeps both copies: none is ever written over.
            PrivateStore.sealer = object : PrivateStore.Sealer {
                override fun seal(plain: ByteArray) = plain
                override fun open(sealed: ByteArray): ByteArray = plain(sealed)
                fun plain(b: ByteArray) = b
            }
            PrivateStore.writeText(f, "autre\n")
            assertEquals(1, asides())
            PrivateStore.sealer = object : PrivateStore.Sealer {
                override fun seal(plain: ByteArray) = plain
                override fun open(sealed: ByteArray): ByteArray = error("clé perdue")
            }
            assertNull(PrivateStore.readText(f))
            PrivateStore.writeText(f, "encore\n")
            assertEquals(2, asides())
            assertTrue("aucun fichier temporaire laissé", dir.listFiles()!!.none { it.name.endsWith(".tmp") })
        } finally {
            PrivateStore.sealer = null
            PrivateStore.sealWrites = true
            dir.deleteTree()
        }
    }
}

class CoffreIndisponibleTest {
    private class Moody(@Volatile var failures: Int) : PrivateStore.Sealer {
        override fun seal(plain: ByteArray) = plain.reversedArray()
        override fun open(sealed: ByteArray): ByteArray {
            if (failures > 0) {
                failures--
                error("Keystore occupé")
            }
            return sealed.reversedArray()
        }
    }

    /** Keystore not ready at boot: the conversations are there again, at once or at the next start. */
    @Test fun aPassingKeystoreErrorLosesNothing() {
        val dir = Files.createTempDirectory("pp").toFile()
        val f = java.io.File(dir, "amis.tsv")
        try {
            val sealer = Moody(0)
            PrivateStore.sealer = sealer
            PrivateStore.writeText(f, "ami\n")
            sealer.failures = 1
            assertEquals("un seul échec : lu quand même", "ami\n", PrivateStore.readText(f))
            sealer.failures = 1_000
            assertNull(PrivateStore.readText(f))
            sealer.failures = 0
            assertEquals("au lancement suivant", "ami\n", PrivateStore.readText(f))
        } finally {
            PrivateStore.sealer = null
            dir.deleteTree()
        }
    }
}

class LeakCheckTest {
    private val seen = listOf(LeakCheck.Seen("DHT", "185.1.1.1"), LeakCheck.Seen("Serveur eMule", "185.1.1.1"))

    @Test fun vpnHolds() {
        val v = LeakCheck.judge(true, "90.2.2.2", seen, listOf("10.2.0.1"), listOf("192.168.1.1"), null)
        assertEquals(LeakCheck.Level.OK, v.level)
    }

    @Test fun addressLeak() {
        val v = LeakCheck.judge(true, "90.2.2.2", seen + LeakCheck.Seen("Tracker", "90.2.2.2"), listOf("10.2.0.1"), emptyList(), null)
        assertEquals(LeakCheck.Level.LEAK, v.level)
        assertTrue(v.lines.any { it.startsWith("FUITE") && "Tracker" in it })
    }

    @Test fun dnsLeakAndUnknowns() {
        assertEquals(LeakCheck.Level.LEAK, LeakCheck.judge(true, "90.2.2.2", seen, emptyList(), listOf("192.168.1.1"), null).level)
        assertEquals(LeakCheck.Level.OK, LeakCheck.judge(true, "90.2.2.2", seen, emptyList(), listOf("192.168.1.1"), "dns.adguard.com").level)
        assertEquals(LeakCheck.Level.UNKNOWN, LeakCheck.judge(false, "90.2.2.2", seen, emptyList(), listOf("192.168.1.1"), null).level)
        assertEquals(LeakCheck.Level.UNKNOWN, LeakCheck.judge(true, "90.2.2.2", emptyList(), listOf("10.2.0.1"), emptyList(), null).level)
    }
}

class LoginLogTest {
    @Test fun keepsTheLastAndReadsItsFile() {
        val log = LoginLog(max = 3)
        (1..5).forEach { log.add(LoginEvent(it.toLong(), "192.168.1.$it", LoginEvent.Outcome.BAD_PASSWORD)) }
        assertEquals(listOf(5L, 4L, 3L), log.all().map { it.at })
        val back = LoginLog(max = 3).apply { load(log.lines() + "illisible") }
        assertEquals(log.all(), back.all())
    }
}
