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
        val out = SealedFields.open(sealed, { error("clé perdue") }) { lost += it }
        assertFalse(out.contains(SealedFields.PREFIX))
        assertTrue(out.contains("\"webUiPassword\":\"\""))
        assertEquals(setOf("apiKey", "proxyPassword", "webUiPassword"), lost.toSet())
    }

    /** A Keystore hiccup at boot never erases a secret: the next write keeps the sealed value. */
    @Test fun unopenedSecretIsNotOverwritten() {
        val sealed = SealedFields.seal(plain, seal)
        val inMemory = SealedFields.open(sealed, { error("Keystore pas prêt") })
        val rewritten = SealedFields.keepSealed(SealedFields.seal(inMemory, seal), sealed)
        assertEquals(kotlinx.serialization.json.Json.parseToJsonElement(plain), kotlinx.serialization.json.Json.parseToJsonElement(SealedFields.open(rewritten, open)))
    }

    @Test fun noKeystoreKeepsPlain() {
        assertEquals(kotlinx.serialization.json.Json.parseToJsonElement(plain),
            kotlinx.serialization.json.Json.parseToJsonElement(SealedFields.seal(plain) { error("pas de Keystore") }))
    }
}
