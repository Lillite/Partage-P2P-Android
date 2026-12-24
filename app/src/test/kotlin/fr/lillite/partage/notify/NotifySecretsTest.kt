package fr.lillite.partage.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** LE-47, LE-49: the Telegram token and the e-mail password sealed, never in clear on disk, never in a log line. */
class NotifySecretsTest {
    private val dir = Files.createTempDirectory("notify").toFile()

    // a stand-in for the Keystore: what is written must not be the clear text
    private val seal: (ByteArray) -> ByteArray = { b -> b.map { (it.toInt() xor 0x5A).toByte() }.toByteArray() }
    private val open = seal
    private val token = "123456789:AAH-abcdefghijklmnopqrstuvwxyz012345"

    private fun disk() = File(dir, NotifySecrets.FILE).readBytes().decodeToString()

    @Test fun bothSecretsAreSealedAndReadBack() {
        NotifySecrets(dir, seal, open).save(telegramToken = token, smtpPassword = "mot de passe d'appli")
        assertFalse(disk().contains("AAH-abc") || disk().contains("appli"))
        val again = NotifySecrets(dir, seal, open).state.value
        assertEquals(token, again.telegramToken)
        assertEquals("mot de passe d'appli", again.smtpPassword)
        assertFalse(File(dir, NotifySecrets.FILE + ".tmp").exists())
    }

    @Test fun aFieldLeftEmptyKeepsItsSavedValue() {
        val s = NotifySecrets(dir, seal, open)
        s.save(telegramToken = token, smtpPassword = "un")
        s.save(smtpPassword = "deux")
        assertEquals(token, s.state.value.telegramToken)
        s.save(telegramToken = token.replace('A', 'B'))
        assertEquals("deux", NotifySecrets(dir, seal, open).state.value.smtpPassword)
    }

    @Test fun neitherSecretAppearsInAStringOrALog() {
        val s = NotifySecrets(dir, seal, open)
        s.save(telegramToken = token, smtpPassword = "secret")
        assertFalse(s.state.value.toString().contains("AAH") || s.state.value.toString().contains("secret"))
    }

    @Test fun aSealThatReadsBackWrongWritesNothing() {
        val good = NotifySecrets(dir, seal, open)
        good.save(smtpPassword = "gardé")
        val broken = NotifySecrets(dir, seal) { ByteArray(0) }
        assertThrows(Exception::class.java) { broken.save(smtpPassword = "perdu") }
        assertEquals("gardé", NotifySecrets(dir, seal, open).state.value.smtpPassword)
        assertTrue(File(dir, NotifySecrets.FILE).isFile)
    }

    @Test fun aFileThatCannotBeOpenedIsNeverOverwrittenUntilErased() {
        NotifySecrets(dir, seal, open).save(telegramToken = token, smtpPassword = "un")
        // the Keystore key was replaced: the old file can no longer be opened
        val lost = NotifySecrets(dir, seal) { throw javax.crypto.AEADBadTagException("clé perdue") }
        assertTrue(lost.unreadable())
        assertThrows(Exception::class.java) { lost.save(smtpPassword = "deux") }
        lost.reset()
        assertFalse(lost.unreadable())
        assertEquals("", lost.state.value.telegramToken)
        assertFalse(File(dir, NotifySecrets.FILE).exists())
    }
}
