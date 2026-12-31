package fr.lillite.partage.core.automation

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** What a report says of the settings: the choices of the app, never what the user typed. */
class ReglagesPublicsTest {
    private val defaults = Json.parseToJsonElement(
        """{"port":4662,"on":true,"encryption":"PREFERRED","nick":"","folder":null,"sites":[],"telegramChat":0,"proxyPassword":"","net":{"user":"","mode":"NONE"}}""",
    )
    private val mine = Json.parseToJsonElement(
        """{"port":5000,"on":false,"encryption":"FORCED","nick":"MOI","folder":"/sdcard/Prive","sites":["prive.example"],"telegramChat":123456,"proxyPassword":"secret, x","net":{"user":"moi","mode":"SOCKS5"}}""",
    )

    @Test
    fun onlyTheChoicesOfTheAppAreShown() {
        val out = SettingsDiff.flatten(PublicSettings.publicDocument(defaults, mine)).mapValues { it.value.toString().trim('"') }
        assertEquals("5000", out["port"])
        assertEquals("false", out["on"])
        assertEquals("FORCED", out["encryption"])
        assertEquals("SOCKS5", out["net.mode"])
        listOf("nick", "folder", "sites", "telegramChat", "proxyPassword", "net.user").forEach { assertEquals(it, "modifié", out[it]) }
    }

    @Test
    fun whatIsLeftAsItWasStaysReadable() {
        val out = SettingsDiff.flatten(PublicSettings.publicDocument(defaults, defaults)).mapValues { it.value.toString().trim('"') }
        assertEquals("PREFERRED", out["encryption"])
        assertEquals("", out["nick"])
        assertFalse(out.containsValue("modifié"))
    }

    @Test
    fun secretsAreMaskedAtAnyDepth() {
        val doc = Json.parseToJsonElement("""{"list":[{"name":"a","password":"x, y"}],"token":"z","port":1}""")
        assertEquals("""{"list":[{"name":"a","password":"***"}],"token":"***","port":1}""", PublicSettings.withoutSecrets(doc).toString())
    }
}
