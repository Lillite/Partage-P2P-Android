package fr.lillite.partage.bittorrent

import fr.lillite.partage.bittorrent.web.HttpRequest
import fr.lillite.partage.core.i18n.Texts
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

/** LE-28..LE-34: the page's files, texts and settings form, without a running engine. */
class WebUiPageTest {
    private fun get(path: String, vararg headers: Pair<String, String>) =
        HttpRequest("GET", path, headers.toMap(), ByteArray(0), InetAddress.getLoopbackAddress(), secure = true)

    private fun json(body: ByteArray) = Json.parseToJsonElement(body.decodeToString())

    private fun resource(name: String) = WebUiPage::class.java.getResourceAsStream("/fr/lillite/partage/bittorrent/webui/$name")!!.use { it.readBytes() }.decodeToString()

    @Test fun onlyThePageFilesAreServedAndRevalidatedByTheirTag() {
        val js = WebUiPage.file(get("/ui/app.js"), "app.js")
        assertEquals(200, js.code)
        assertTrue(js.type!!.startsWith("text/javascript"))
        val tag = js.headers.first { it.first == "ETag" }.second
        assertEquals("no-cache", js.headers.first { it.first == "Cache-Control" }.second)
        assertEquals(304, WebUiPage.file(get("/ui/app.js", "if-none-match" to tag), "app.js").code)
        for (bad in listOf("index.html", "../WebUiPage.class", "i18n/../app.js", "secret.txt", "")) assertEquals(bad, 404, WebUiPage.file(get("/ui/$bad"), bad).code)
    }

    @Test fun thePagesRunWithoutInlineScriptOrStyle() {
        for (page in listOf("index.html", "login.html")) {
            val html = resource(page)
            assertFalse(page, Regex("<script(?![^>]*\\bsrc=)").containsMatchIn(html))
            assertFalse(page, html.contains("<style") || Regex("\\sstyle=").containsMatchIn(html) || Regex("\\son[a-z]+=").containsMatchIn(html))
        }
        val js = resource("app.js") + resource("login.js")
        // no HTML parsing of data: the names of torrents and feeds are text, never markup
        for (sink in listOf("innerHTML", "outerHTML", "insertAdjacentHTML", "document.write", "eval(", "new Function")) assertFalse(sink, js.contains(sink))
    }

    @Test fun theSignInPageAsksTheCodeOnlyWhenOneIsSet() {
        val with = WebUiPage.html("login.html", code = true, error = true).body.decodeToString()
        assertTrue(with.contains("data-code=\"1\"") && with.contains("data-error=\"1\"") && with.contains("name=\"code\""))
        val without = WebUiPage.html("login.html").body.decodeToString()
        assertTrue(without.contains("data-code=\"0\"") && without.contains("data-error=\"0\""))
    }

    @Test fun bothLanguagesHaveEveryTextThePageUses() {
        val fr = json(resource("i18n/fr.json").toByteArray()).jsonObject
        val en = json(resource("i18n/en.json").toByteArray()).jsonObject
        assertEquals(fr.keys, en.keys)
        val js = resource("app.js")
        val used = Regex("\\bt\\('([A-Za-z0-9_]+)'").findAll(js).map { it.groupValues[1] }.toSet() +
            listOf("index.html", "login.html").flatMap { p -> Regex("data-i18n(?:-[a-z]+)?=\"([A-Za-z0-9_]+)\"").findAll(resource(p)).map { it.groupValues[1] }.toList() }
        // « state_ » + a value: the prefixes are checked as families below
        val missing = used.filterNot { it.endsWith("_") } - fr.keys
        assertTrue("textes absents : $missing", missing.isEmpty())
        // the families the page builds from the API's values
        val states = listOf("error", "missingFiles", "uploading", "stoppedUP", "queuedUP", "stalledUP", "checkingUP", "forcedUP", "allocating", "downloading", "metaDL",
            "forcedMetaDL", "stoppedDL", "queuedDL", "stalledDL", "checkingDL", "forcedDL", "checkingResumeData", "moving", "unknown",
        )
        for (k in states.map { "state_$it" } + fr.keys.filter { it.startsWith("legacy_") }.map { "state_$it" } + (0..4).map { "tracker_$it" }) assertTrue(k, k in fr.keys)
        for (k in fr.keys) assertTrue(k, fr[k]!!.jsonPrimitive.content.isNotBlank() && en[k]!!.jsonPrimitive.content.isNotBlank())
    }

    @Test fun theSettingsFormHoldsTheWholeCatalogueInEachLanguage() {
        val s = BtSettings(proxyPassword = "secret-du-proxy")
        val fr = json(WebUiPage.settings(s, "fr").body).jsonArray
        val en = json(WebUiPage.settings(s, "en").body).jsonArray
        val items = fr.flatMap { it.jsonObject["items"]!!.jsonArray }.map { it.jsonObject }
        assertEquals(BtSettingsCatalog.items.map { it.key }.sorted(), items.map { it["key"]!!.jsonPrimitive.content }.sorted())
        assertEquals(SettingItem.Section.entries.size, fr.size)
        val enLabels = en.flatMap { it.jsonObject["items"]!!.jsonArray }.associate { it.jsonObject["key"]!!.jsonPrimitive.content to it.jsonObject["label"]!!.jsonPrimitive.content }
        val frLabels = items.associate { it["key"]!!.jsonPrimitive.content to it["label"]!!.jsonPrimitive.content }
        assertEquals("Port d'écoute", frLabels["listenPort"])
        assertNotEquals(frLabels["listenPort"], enLabels["listenPort"])
        // a secret never leaves the phone
        val secrets = items.filter { it["type"]!!.jsonPrimitive.content == "text" && it["secret"]!!.jsonPrimitive.boolean }
        assertTrue(secrets.isNotEmpty())
        assertTrue(secrets.all { it["value"]!!.jsonPrimitive.content.isEmpty() })
        assertFalse(WebUiPage.settings(s, "fr").body.decodeToString().contains("secret-du-proxy"))
        val port = items.first { it["key"]!!.jsonPrimitive.content == "listenPort" }
        assertEquals(0, port["min"]!!.jsonPrimitive.int)
        assertEquals(65535, port["max"]!!.jsonPrimitive.int)
        // an unknown language falls back to French
        assertEquals(frLabels["listenPort"], json(WebUiPage.settings(s, "xx").body).jsonArray.flatMap { it.jsonObject["items"]!!.jsonArray }
            .first { it.jsonObject["key"]!!.jsonPrimitive.content == "listenPort" }.jsonObject["label"]!!.jsonPrimitive.content)
    }

    @Test fun aChangeFromThePageIsCheckedAgainstTheCatalogue() {
        val s = BtSettings()
        assertEquals(51413, WebUiPage.change(s, "listenPort", "51413").listenPort)
        assertTrue(runCatching { WebUiPage.change(s, "listenPort", "70000") }.isFailure)
        assertTrue(runCatching { WebUiPage.change(s, "listenPort", "abc") }.isFailure)
        assertTrue(runCatching { WebUiPage.change(s, "inconnu", "1") }.isFailure)
        assertEquals(!s.upnp, WebUiPage.change(s, "upnp", (!s.upnp).toString()).upnp)
        val secret = BtSettingsCatalog.items.filterIsInstance<SettingItem.Text>().first { it.secret }
        val set = WebUiPage.change(s, secret.key, "nouveau-secret")
        assertEquals("nouveau-secret", secret.get(set))
        // left empty in the form: the secret on the phone is kept
        assertEquals("nouveau-secret", secret.get(WebUiPage.change(set, secret.key, "")))
        // a rate is shown in KiB/s and stored in B/s: the bounds are the stored ones, never an overflow
        val rate = BtSettingsCatalog.items.filterIsInstance<SettingItem.Number>().first { it.scale > 1 }
        val top = rate.max / rate.scale
        assertEquals(top * rate.scale, rate.get(WebUiPage.change(s, rate.key, top.toString())))
        assertTrue(runCatching { WebUiPage.change(s, rate.key, (top + 1).toString()) }.isFailure)
        assertTrue(runCatching { WebUiPage.change(s, rate.key, "3000000") }.isFailure)
        val shown = json(WebUiPage.settings(s, "fr").body).jsonArray.flatMap { it.jsonObject["items"]!!.jsonArray }.first { it.jsonObject["key"]!!.jsonPrimitive.content == rate.key }.jsonObject
        assertEquals(top, shown["max"]!!.jsonPrimitive.int)
        // a yes or no is « true »/« 1 » or « false »/« 0 », nothing else
        assertTrue(runCatching { WebUiPage.change(s, "upnp", "oui") }.isFailure)
        assertFalse(webFlag("0"))
        assertTrue(webFlag("1"))
        val choice = BtSettingsCatalog.items.filterIsInstance<SettingItem.Choice>().first()
        assertTrue(runCatching { WebUiPage.change(s, choice.key, choice.options.size.toString()) }.isFailure)
    }

    @Test fun durationsOfALink() {
        val now = 1_000_000L
        assertEquals(3_600_000L, WebUiPage.duration("1h", now))
        assertEquals(24 * 3_600_000L, WebUiPage.duration("24h", now))
        assertEquals(7 * 24 * 3_600_000L, WebUiPage.duration("7d", now))
        assertEquals(5_000L, WebUiPage.duration("1005000", now))
        assertTrue(runCatching { WebUiPage.duration("demain", now) }.isFailure)
    }

    @Test fun theSessionSaysWhatThePageMayShow() {
        val o = json(WebUiPage.session(null, qbt = true, emule = false, shares = true).body).jsonObject
        assertFalse(o["write"]!!.jsonPrimitive.boolean)
        assertTrue(o["qbt"]!!.jsonPrimitive.boolean)
        assertFalse(o["emule"]!!.jsonPrimitive.boolean)
        assertTrue(o["language"]!!.jsonPrimitive.content in Texts.LANGUAGES)
    }
}
