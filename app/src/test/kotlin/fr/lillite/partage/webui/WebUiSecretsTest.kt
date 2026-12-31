package fr.lillite.partage.webui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** LE-5, LE-8: passwords and API keys sealed, never in clear on disk; the old clear fields migrated once. */
class WebUiSecretsTest {
    private val dir = Files.createTempDirectory("webui").toFile()

    // a stand-in for the Keystore: what is written must not be the clear text
    private val seal: (ByteArray) -> ByteArray = { b -> b.map { (it.toInt() xor 0x5A).toByte() }.toByteArray() }
    private val open = seal

    private fun disk() = File(dir, "webui-secrets.bin").readBytes().decodeToString()

    @Test fun passwordsAndKeysAreSealedAndReadBack() {
        val s = WebUiSecrets(dir, seal, open)
        s.setPasswords("motdepasse", "invite123")
        val full = s.newKey(full = true, label = "Sonarr")
        val read = s.newKey(full = false, label = "tableau")
        assertEquals(64, full.length)
        assertFalse(disk().contains("motdepasse") || disk().contains(full))
        val again = WebUiSecrets(dir, seal, open)
        // only salted slow hashes are kept, never the passwords
        assertEquals("", again.state.value.password)
        assertTrue(again.state.value.passwordHash()!!.matches("motdepasse"))
        assertTrue(again.state.value.guestPasswordHash()!!.matches("invite123"))
        assertFalse(open(File(dir, "webui-secrets.bin").readBytes()).decodeToString().contains("motdepasse"))
        assertEquals(listOf(true, false), again.apiKeys().map { it.full })
        again.removeKey(read)
        assertEquals(listOf(full), WebUiSecrets(dir, seal, open).apiKeys().map { it.secret })
    }

    @Test fun rotateReplacesOnlyItsOwnKey() {
        val s = WebUiSecrets(dir, seal, open)
        val mine = s.newKey(full = true, label = "à la main")
        val a = s.rotateApiKey()
        val b = s.rotateApiKey()
        assertEquals(listOf(mine, b), s.apiKeys().map { it.secret })
        assertTrue(a != b)
        s.deleteApiKey()
        assertEquals(listOf(mine), s.apiKeys().map { it.secret })
    }

    @Test fun rulesOfTheServer() {
        val s = WebUiSecrets(dir, seal, open)
        assertTrue(runCatching { s.setPasswords("court", "") }.isFailure)
        assertTrue(runCatching { s.setPasswords("motdepasse", "motdepasse") }.isFailure)
        s.setPasswords("motdepasse", "invite123")
        // empty fields keep both passwords (the port can be saved without typing them again)
        s.setPasswords("", "")
        assertTrue(s.state.value.passwordHash()!!.matches("motdepasse") && s.state.value.guestPasswordHash()!!.matches("invite123"))
        // the rules still hold against the kept ones, known only by their hash
        assertTrue(runCatching { s.setPasswords("", "motdepasse") }.isFailure)
        assertTrue(runCatching { s.setPasswords("invite123", "") }.isFailure)
        s.setPasswords("", "autreinvite")
        assertTrue(s.state.value.guestPasswordHash()!!.matches("autreinvite"))
        s.setPasswords("", "", removeGuest = true)
        assertFalse(s.state.value.guestSet)
        assertTrue(s.state.value.passwordSet)
        assertTrue(runCatching { WebUiSecrets(File(dir, "vide"), seal, open).setPasswords("", "") }.isFailure)
    }

    @Test fun migratingTheSamePasswordAgainKeepsItsHash() {
        val s = WebUiSecrets(dir, seal, open)
        assertTrue(s.migrate("motdepasse", "invite123"))
        val first = s.state.value
        // the same values again (fields not emptied yet): same hashes, so the interface does not restart
        assertTrue(s.migrate("motdepasse", "invite123"))
        assertEquals(first.hash, s.state.value.hash)
        assertEquals(first.guestHash, s.state.value.guestHash)
    }

    @Test fun anEarlierFileThatCannotBeRewrittenKeepsItsPasswords() {
        File(dir, "webui-secrets.bin").writeBytes(seal("""{"password":"motdepasse","guest":"","keys":[]}""".encodeToByteArray()))
        val s = WebUiSecrets(dir, { error("Keystore plein") }, open)
        // nothing lost: the clear value stays usable until it can be hashed
        assertEquals("motdepasse", s.state.value.password)
        assertFalse(s.state.value.passwordSet)
    }

    @Test fun anEarlierFileIsHashedOnFirstRead() {
        // as written by the version that sealed the passwords themselves
        File(dir, "webui-secrets.bin").writeBytes(seal("""{"password":"motdepasse","guest":"invite123","keys":[]}""".encodeToByteArray()))
        val s = WebUiSecrets(dir, seal, open)
        assertTrue(s.state.value.passwordHash()!!.matches("motdepasse"))
        assertTrue(s.state.value.guestPasswordHash()!!.matches("invite123"))
        val disk = open(File(dir, "webui-secrets.bin").readBytes()).decodeToString()
        assertFalse("mot de passe resté en clair : $disk", disk.contains("motdepasse") || disk.contains("invite123"))
    }

    @Test fun migrationEmptiesTheClearFieldsOnlyWhenReadBack() {
        val s = WebUiSecrets(dir, seal, open)
        assertTrue(s.migrate("motdepasse", "invite123"))
        assertTrue(WebUiSecrets(dir, seal, open).state.value.passwordHash()!!.matches("motdepasse"))
        // a clear value written after the migration (an older screen) is the newer one: it wins
        assertTrue(s.migrate("nouveaumotdepasse", ""))
        assertTrue(WebUiSecrets(dir, seal, open).state.value.passwordHash()!!.matches("nouveaumotdepasse"))
        // a Keystore that cannot open what it sealed: the clear fields are kept
        val broken = WebUiSecrets(File(dir, "b"), seal) { error("Keystore effacé") }
        assertFalse(broken.migrate("motdepasse", ""))
        // and the sealed file it could not open is never put in place
        assertFalse(File(dir, "b/webui-secrets.bin").exists())
        // an unreadable file (Keystore reset) never opens the interface with an empty password
        WebUiSecrets(File(dir, "b"), seal, open).setPasswords("motdepasse", "")
        val later = WebUiSecrets(File(dir, "b"), seal) { error("Keystore effacé") }
        assertTrue(later.unreadable)
        assertEquals("", later.state.value.password)
        assertFalse(later.state.value.passwordSet)
    }

    /** PN-7 : le coffre ne s'ouvre pas pour l'instant : rien n'est écrit, et tout revient dès qu'il s'ouvre. */
    @Test fun aFileThatDoesNotOpenIsNeverWrittenOver() {
        val file = File(dir, "webui-secrets.bin")
        val key = WebUiSecrets(dir, seal, open).run {
            setPasswords("motdepasse", "invite123")
            newKey(full = true, label = "Sonarr")
        }
        val before = file.readBytes()
        var busy = true
        val s = WebUiSecrets(dir, seal) { if (busy) error("Keystore occupé") else open(it) }
        val refusals = listOf<() -> Any>({ s.newKey(true, "x") }, { s.rotateApiKey() }, { s.deleteApiKey() }, { s.removeKey(key) }, { s.setPasswords("", "autreinvite") })
        refusals.forEach { assertTrue(runCatching(it).exceptionOrNull() is IllegalStateException) }
        assertFalse(s.migrate("motdepasse2", ""))
        assertTrue(s.unreadable)
        assertTrue("fichier intact", before.contentEquals(file.readBytes()))
        busy = false
        s.newKey(full = false, label = "tableau")
        assertFalse(s.unreadable)
        assertEquals(listOf("Sonarr", "tableau"), WebUiSecrets(dir, seal, open).state.value.keys.map { it.label })
        assertTrue(WebUiSecrets(dir, seal, open).state.value.passwordHash()!!.matches("motdepasse"))
    }

    /** PN-7 : clé du coffre perdue pour de bon : un nouveau mot de passe repart, l'ancien fichier est gardé à côté. */
    @Test fun aNewPasswordStartsOverWhenTheKeyIsLost() {
        WebUiSecrets(dir, seal, open).setPasswords("motdepasse", "")
        val old = File(dir, "webui-secrets.bin").readBytes()
        val other: (ByteArray) -> ByteArray = { b -> b.map { (it.toInt() xor 0x33).toByte() }.toByteArray() }
        val s = WebUiSecrets(dir, other, other)
        assertTrue(s.unreadable)
        s.setPasswords("nouveaumotdepasse", "")
        assertFalse(s.unreadable)
        assertTrue(WebUiSecrets(dir, other, other).state.value.passwordHash()!!.matches("nouveaumotdepasse"))
        assertTrue(dir.listFiles().orEmpty().single { ".illisible-" in it.name }.readBytes().contentEquals(old))
    }
}
