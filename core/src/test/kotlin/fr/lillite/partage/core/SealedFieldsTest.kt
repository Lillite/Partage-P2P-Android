package fr.lillite.partage.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** DG-13 : les secrets du document de réglages sont scellés sur disque, migration sans perte. */
class SealedFieldsTest {
    // A stand-in for the Keystore: reversible, and visibly different from the plain bytes.
    private val seal: (ByteArray) -> ByteArray = { b -> b.map { (it.toInt() xor 0x5A).toByte() }.toByteArray().reversedArray() }
    private val open: (ByteArray) -> ByteArray = { b -> b.reversedArray().map { (it.toInt() xor 0x5A).toByte() }.toByteArray() }

    private val plain = """{"indexers":[{"name":"Mon indexeur","url":"https://jackett.example/api","apiKey":"cle-api-1234","enabled":true}],""" +
        """"emule":{"proxy":"192.0.2.4:1080","proxyUser":"moi","proxyPassword":"mdp-proxy"},"webUiPassword":"mdp-web","webUiGuestPassword":"",""" +
        """"bt":{"proxyPassword":"mdp-bt","listenPort":0}}"""

    @Test fun secretsAreSealedOnDiskAndOpenBackIdentical() {
        val sealed = SealedFields.seal(plain, seal)
        for (s in listOf("cle-api-1234", "mdp-proxy", "mdp-web", "mdp-bt")) assertFalse(s, sealed.contains(s))
        assertTrue(sealed.contains(SealedFields.PREFIX))
        // Everything else is untouched.
        assertTrue(sealed.contains("\"proxyUser\":\"moi\"") && sealed.contains("\"name\":\"Mon indexeur\"") && sealed.contains("\"listenPort\":0"))
        assertTrue(sealed.contains("\"webUiGuestPassword\":\"\""))
        assertEquals(kotlinx.serialization.json.Json.parseToJsonElement(plain), kotlinx.serialization.json.Json.parseToJsonElement(SealedFields.open(sealed, open)))
        assertFalse(SealedFields.hasPlain(sealed))
    }

    @Test fun oldPlainSettingsAreReadAsIsThenSealed() {
        assertTrue(SealedFields.hasPlain(plain))
        assertEquals(kotlinx.serialization.json.Json.parseToJsonElement(plain), kotlinx.serialization.json.Json.parseToJsonElement(SealedFields.open(plain, open)))
        // Sealing twice does not seal a sealed value again.
        val once = SealedFields.seal(plain, seal)
        assertEquals(once, SealedFields.seal(once, seal))
    }

    @Test fun aSecretThatNoLongerOpensBecomesEmpty() {
        val sealed = SealedFields.seal(plain, seal)
        val lost = mutableListOf<String>()
        val out = SealedFields.open(sealed, { error("clé perdue") }) { field, _ -> lost += field }
        assertFalse(out.contains(SealedFields.PREFIX))
        assertTrue(out.contains("\"webUiPassword\":\"\""))
        assertEquals(setOf("apiKey", "proxyPassword", "webUiPassword"), lost.toSet())
    }

    /** A Keystore hiccup at boot never erases a secret: the next write keeps the sealed value. */
    @Test fun unopenedSecretIsNotOverwritten() {
        val sealed = SealedFields.seal(plain, seal)
        val paths = mutableSetOf<String>()
        val inMemory = SealedFields.open(sealed, { error("Keystore pas prêt") }) { _, path -> paths += path }
        val rewritten = SealedFields.keepSealed(SealedFields.seal(inMemory, seal), sealed, paths)
        assertEquals(kotlinx.serialization.json.Json.parseToJsonElement(plain), kotlinx.serialization.json.Json.parseToJsonElement(SealedFields.open(rewritten, open)))
    }

    @Test fun noKeystoreKeepsPlain() {
        assertEquals(kotlinx.serialization.json.Json.parseToJsonElement(plain),
            kotlinx.serialization.json.Json.parseToJsonElement(SealedFields.seal(plain, { error("pas de Keystore") })))
    }

    private fun parse(s: String) = kotlinx.serialization.json.Json.parseToJsonElement(s)

    private val two = """{"indexers":[{"name":"A","url":"https://a.example/api","apiKey":"cle-A"},""" +
        """{"name":"B","url":"https://b.example/api","apiKey":"cle-B"}]}"""

    /** Relecture : une clé gardée scellée ne passe jamais à un autre indexeur (suppression, réordonnancement, ajout). */
    @Test fun aKeptSecretNeverMovesToAnotherIndexer() {
        val sealed = SealedFields.seal(two, seal)
        val paths = mutableSetOf<String>()
        SealedFields.open(sealed, { error("Keystore pas prêt") }) { _, path -> paths += path }
        // The user deletes A and adds a keyless C in front, while the keys did not open.
        val edited = """{"indexers":[{"name":"C","url":"https://c.example/api","apiKey":""},{"name":"B","url":"https://b.example/api","apiKey":""}]}"""
        val out = SealedFields.open(SealedFields.keepSealed(SealedFields.seal(edited, seal), sealed, paths), open)
        assertEquals(parse("""{"indexers":[{"name":"C","url":"https://c.example/api","apiKey":""},{"name":"B","url":"https://b.example/api","apiKey":"cle-B"}]}"""), parse(out))
        assertFalse(out.contains("cle-A"))
    }

    /** Seuls les chemins réellement illisibles sont restaurés : un secret vidé ailleurs reste vide. */
    @Test fun onlyLostPathsAreRestored() {
        val sealed = SealedFields.seal(two, seal)
        val cleared = """{"indexers":[{"name":"A","url":"https://a.example/api","apiKey":""},{"name":"B","url":"https://b.example/api","apiKey":""}]}"""
        val lostA = setOf("/indexers[url=https://a.example/api]/apiKey")
        val out = SealedFields.open(SealedFields.keepSealed(cleared, sealed, lostA), open)
        assertTrue(out.contains("cle-A"))
        assertFalse(out.contains("cle-B"))
        assertEquals(cleared, SealedFields.keepSealed(cleared, sealed, emptySet()))
    }

    /** Relecture : un secret inchangé n'est pas rescellé à chaque écriture, un échec de scellement est signalé. */
    @Test fun unchangedSecretReusesItsSealedFormAndFailuresAreReported() {
        var calls = 0
        val counting: (ByteArray) -> ByteArray = { calls++; seal(it) }
        val known = HashMap<String, String>()
        SealedFields.seal(two, counting, done = { p, s -> known[p] = s })
        assertEquals(2, calls)
        val again = SealedFields.seal(two, counting, known = { known[it] })
        assertEquals(2, calls)
        assertEquals(parse(two), parse(SealedFields.open(again, open)))
        val failed = mutableListOf<String>()
        SealedFields.seal(two, { error("Keystore") }, failed = { failed += it })
        assertEquals(listOf("apiKey", "apiKey"), failed)
    }

    @Test fun nonAsciiSecretsSurviveTheRoundTrip() {
        val accents = """{"webUiPassword":"mot-de-passe-été-ü-日本"}"""
        assertEquals(parse(accents), parse(SealedFields.open(SealedFields.seal(accents, seal), open)))
    }
}
