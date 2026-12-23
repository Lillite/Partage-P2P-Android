package fr.lillite.partage.qbt

import fr.lillite.partage.bittorrent.web.HttpError
import fr.lillite.partage.search.RssAutomation
import fr.lillite.partage.search.RssFeed
import fr.lillite.partage.search.RssItem
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** LE-23: rss/ of the qBittorrent API on the app's own feeds and rules. */
class QbtRssBridgeTest {
    private val dir = Files.createTempDirectory("qbtrss").toFile()
    private val rss = RssAutomation(java.io.File(dir, "rss.json"))
    private val refreshed = mutableListOf<RssFeed>()
    private val bridge = QbtRssBridge(rss, dir, refreshNow = { refreshed.addAll(it) })

    private fun item(t: String) = RssItem(t, "guid-$t", "magnet:?xt=urn:btih:" + "b".repeat(40), null, null, 1, 1, 0, "https://site.example/$t", "Mon, 01 Dec 2026 10:00:00 GMT")

    private fun JsonObject.obj(k: String) = this[k]!!.jsonObject

    private fun errorCode(block: () -> Unit): Int {
        try {
            block()
        } catch (e: HttpError) {
            return e.code
        }
        return -1
    }

    @Test fun feedsFoldersAndArticles() {
        bridge.addFolder("Séries")
        bridge.addFeed("https://site.example/rss", "Séries\\Site")
        bridge.addFeed("https://autre.example/feed", "")
        val f = rss.feeds.first { it.name == "Séries\\Site" }
        rss.items[f.url] = listOf(item("Show.S01E01.1080p"), item("Show.S01E02.1080p"))
        val tree = bridge.items(withData = true)
        val site = tree.obj("Séries").obj("Site")
        assertEquals("https://site.example/rss", site["url"]!!.jsonPrimitive.content)
        assertTrue(site["uid"]!!.jsonPrimitive.content.startsWith("{"))
        assertEquals(2, site["articles"]!!.jsonArray.size)
        // a feed added without a name is named after its site, as qBittorrent shows it
        assertTrue(tree.toString(), tree.containsKey("autre.example"))
        // without data: uid and url only
        assertFalse(bridge.items(false).obj("Séries").obj("Site").containsKey("articles"))
        assertEquals(409, errorCode { bridge.addFeed("https://site.example/rss", "Double") })

        bridge.markAsRead("Séries\\Site", "guid-Show.S01E01.1080p")
        val arts = bridge.items(true).obj("Séries").obj("Site")["articles"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf(true, false), arts.map { it["isRead"]!!.jsonPrimitive.content.toBoolean() })

        bridge.refresh("Séries")
        assertEquals(listOf("Séries\\Site"), refreshed.map { it.name })

        bridge.moveItem("Séries", "TV")
        assertTrue(bridge.items(false).obj("TV").containsKey("Site"))
        assertEquals("TV\\Site", rss.feeds.first { it.url == f.url }.name)
        bridge.removeItem("TV")
        assertTrue(rss.feeds.none { it.url == f.url })
        assertFalse(bridge.items(false).containsKey("TV"))
    }

    @Test fun aPrivateFeedNeverShowsItsKey() {
        val key = "a1b2c3d4e5f6a7b8c9d0e1f2a3b4c5d6"
        bridge.addFeed("https://prive.example/rss.php?passkey=$key", "Privé")
        val shown = bridge.items(false).obj("Privé")["url"]!!.jsonPrimitive.content
        assertFalse(shown, shown.contains(key))
        // a rule can still name it by what was shown
        bridge.setRule("r", buildJsonObject { put("affectedFeeds", buildJsonArray { add(JsonPrimitive(shown)) }) })
        assertEquals(setOf(rss.feeds.single().url), rss.rules.single().feeds)
        assertFalse(bridge.rules().toString().contains(key))
    }

    @Test fun rulesRoundTripRenameMatchAndRemove() {
        bridge.addFeed("https://site.example/rss", "Site")
        val f = rss.feeds.single()
        rss.items[f.url] = listOf(item("Show.S01E01.1080p"), item("Show.S01E02.720p"), item("Autre.chose"))
        bridge.setRule(
            "Show",
            buildJsonObject {
                put("enabled", true)
                put("mustContain", "Show 1080p")
                put("mustNotContain", "720p")
                put("episodeFilter", "1x01-;")
                put("affectedFeeds", buildJsonArray { add(JsonPrimitive("https://site.example/rss")) })
                put("assignedCategory", "séries")
                put("addPaused", true)
            },
        )
        val r = bridge.rules().obj("Show")
        assertEquals("Show 1080p", r["mustContain"]!!.jsonPrimitive.content)
        assertEquals("séries", r["assignedCategory"]!!.jsonPrimitive.content)
        assertEquals("true", r["addPaused"]!!.jsonPrimitive.content)
        assertEquals("https://site.example/rss", r["affectedFeeds"]!!.jsonArray.single().jsonPrimitive.content)
        assertEquals(listOf("Show.S01E01.1080p"), bridge.matching("Show")["Site"]!!.jsonArray.map { it.jsonPrimitive.content })

        bridge.cloneRule("Show", "Copie")
        assertEquals(setOf("Show", "Copie"), rss.rules.map { it.name }.toSet())
        bridge.renameRule("Copie", "Renommée")
        assertEquals(409, errorCode { bridge.renameRule("Show", "Renommée") })
        bridge.removeRule("Renommée")
        assertEquals(listOf("Show"), rss.rules.map { it.name })
        val badRegex = buildJsonObject {
            put("useRegex", true)
            put("mustContain", "(")
        }
        assertEquals(400, errorCode { bridge.setRule("Faux", badRegex) })
    }
}
