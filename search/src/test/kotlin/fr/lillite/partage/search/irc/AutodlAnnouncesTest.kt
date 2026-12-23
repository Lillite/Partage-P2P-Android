package fr.lillite.partage.search.irc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * LF-21: announce lines read through neutral definitions written in autodl-irssi's public format
 * (no real tracker: an example site, an example bot, an example key).
 */
class AutodlAnnouncesTest {
    private val single = """
        <?xml version="1.0"?>
        <trackerinfo type="ex" shortName="EX" longName="Exemple" siteName="tracker.example">
          <settings>
            <description text="Clé du compte"/>
            <passkey/>
            <textbox name="uid" defaultValue="0"/>
          </settings>
          <servers>
            <server network="ExempleNet" serverNames="irc.example" channelNames="#annonces, #annonces-hd" announcerNames="Robot"/>
          </servers>
          <parseinfo>
            <linepatterns>
              <extract>
                <regex value="^New: \[(.+?)\] (.+) - (https?://[^/]+/)t/(\d+) - ([\d.]+ [KMGT]iB)(?: - (.+))?$"/>
                <vars><var name="category"/><var name="torrentName"/><var name="${'$'}baseUrl"/><var name="${'$'}id"/><var name="torrentSize"/><var name="${'$'}tags"/></vars>
              </extract>
            </linepatterns>
            <linematched>
              <var name="torrentUrl">
                <var name="${'$'}baseUrl"/><string value="dl/"/><var name="${'$'}id"/><string value="/"/><var name="passkey"/><string value="/"/><varenc name="torrentName"/><string value=".torrent"/>
              </var>
              <http name="Cookie"><string value="uid="/><var name="uid"/></http>
              <setregex srcvar="${'$'}tags" regex="freeleech" varName="freeleech" newValue="true"/>
              <if srcvar="category" regex="^TV">
                <var name="origin"><string value="télé"/></var>
              </if>
              <extracttags srcvar="${'$'}tags" split="\s*,\s*">
                <setvarif varName="resolution" regex="^\d+p$"/>
                <setvarif varName="source" value="WEB" newValue="WEB-DL"/>
              </extracttags>
              <varreplace name="name1" srcvar="torrentName" regex="\." replace=" "/>
            </linematched>
            <ignore>
              <regex value="^Welcome"/>
            </ignore>
          </parseinfo>
        </trackerinfo>
    """.trimIndent()

    @Test
    fun aDefinitionIsReadAsAutodlReadsIt() {
        val t = AutodlTracker.parse(single)
        assertEquals("Exemple", t.longName)
        assertEquals(listOf("irc.example", "exemplenet"), t.servers.map { it.name })
        assertEquals(listOf("#annonces", "#annonces-hd"), t.servers[0].channels)
        // autodl's three settings come first; the passkey tag is named « passkey »; a description has no value
        assertEquals(listOf("enabled", "upload-delay-secs", "force-ssl", "passkey", "uid"), t.settings.map { it.name })
        assertEquals("textbox", t.settings.first { it.name == "passkey" }.type)
    }

    @Test
    fun aLineGivesItsTorrentAddressBuiltWithTheKey() {
        val a = AutodlAnnounces(AutodlTracker.parse(single), mapOf("passkey" to "abc123", "uid" to "42"))
        val line = "\u000304New:\u0003 [TV/HD] Une.Serie.S01E02.1080p &amp; co - https://tracker.example/t/987 - 1.5 GiB - 1080p, WEB, freeleech"
        val got = a.onLine(line)!!
        assertEquals("Une.Serie.S01E02.1080p & co", got.torrentName)
        assertEquals("TV/HD", got.category)
        assertEquals("https://tracker.example/dl/987/abc123/Une.Serie.S01E02.1080p%20%26%20co.torrent", got.torrentUrl)
        assertEquals(mapOf("Cookie" to "uid=42"), got.headers)
        assertEquals((1.5 * 1024 * 1024 * 1024).toLong(), got.size)
        assertEquals("true", got.vars["freeleech"])
        assertEquals("télé", got.vars["origin"])
        assertEquals("1080p", got.vars["resolution"])
        assertEquals("WEB-DL", got.vars["source"])
        assertEquals("Une Serie S01E02 1080p & co", got.vars["name1"])
        assertNull(a.onLine("Welcome to #annonces"))
        assertTrue(a.isIgnored("Welcome to #annonces"))
        assertFalse(a.isIgnored("Une autre ligne"))
    }

    private val multi = """
        <trackerinfo type="ex2" shortName="EX2" longName="Exemple deux" siteName="">
          <settings><authkey/></settings>
          <servers><server serverNames="irc.example" channelNames="#an" announcerNames="Bot"/></servers>
          <parseinfo>
            <multilinepatterns>
              <extract><regex value="^Name: (.+)$"/><vars><var name="torrentName"/></vars></extract>
              <extract optional="true"><regex value="^Note: (.+)$"/><vars><var name="${'$'}note"/></vars></extract>
              <extract><regex value="^Link: (https?://\S+)$"/><vars><var name="${'$'}link"/></vars></extract>
            </multilinepatterns>
            <linematched>
              <var name="torrentUrl"><var name="${'$'}link"/><string value="?k="/><var name="authkey"/></var>
            </linematched>
            <ignore/>
          </parseinfo>
        </trackerinfo>
    """.trimIndent()

    @Test
    fun anAnnounceOverSeveralLinesWithAnOptionalOne() {
        var now = 0L
        val a = AutodlAnnounces(AutodlTracker.parse(multi), mapOf("authkey" to "K"), clock = { now })
        assertNull(a.onLine("Name: Premier"))
        val first = a.onLine("Link: http://site.example/1")
        assertEquals("Premier", first?.torrentName)
        assertEquals("https://site.example/1?k=K", first?.torrentUrl)
        assertEquals("l'adresse telle que la définition la construit, la version https à côté", "http://site.example/1?k=K", first?.vars?.get("torrentUrl"))
        assertNull(a.onLine("Name: Second"))
        assertNull(a.onLine("Note: ligne facultative"))
        assertEquals("Second", a.onLine("Link: https://site.example/2")?.torrentName)
        // a start forgotten after 15 s: its link alone gives nothing
        assertNull(a.onLine("Name: Trop vieux"))
        now += 16_000
        assertNull(a.onLine("Link: https://site.example/3"))
    }

    @Test
    fun brokenDefinitionsAreRefusedWithTheirReason() {
        val bad = listOf(
            "<trackerinfo/>" to "parseinfo",
            single.replace("<regex value=\"^New", "<regex value=\"(^New") to "expression",
            single.replace("announcerNames=\"Robot\"", "announcerNames=\"\"") to "annonceur",
            single.replace("<ignore>", "<bizarre/><ignore>").replace("<linematched>", "<linematched><bizarre/>") to "balise",
        )
        bad.forEach { (xml, why) ->
            val e = runCatching { AutodlTracker.parse(xml) }.exceptionOrNull()
            assertTrue("$why : $e", e is AutodlTracker.Invalid && why in e.message.orEmpty())
        }
        val doctype = "<!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]>" + single.replace("Exemple\"", "&e;\"")
        assertFalse("aucune entité externe lue", runCatching { AutodlTracker.parse(doctype).longName }.getOrDefault("").contains("root"))
    }

    @Test
    fun filtersAsAutodlReadsThem() {
        val a = AutodlAnnounces.Announce(mapOf("torrentName" to "Une.Serie.S01E02.1080p", "category" to "TV/HD", "torrentSize" to "1.5 GiB"), emptyMap())
        assertTrue(AnnounceFilter().accepts(a))
        assertTrue(AnnounceFilter(match = AnnounceFilter.list("*.1080p, autre.*")).accepts(a))
        assertFalse(AnnounceFilter(match = listOf("*.720p")).accepts(a))
        assertFalse(AnnounceFilter(except = listOf("une.serie.*")).accepts(a))
        assertTrue(AnnounceFilter(categories = listOf("TV*")).accepts(a))
        assertFalse(AnnounceFilter(categories = listOf("Films")).accepts(a))
        assertTrue(AnnounceFilter(minSize = 1L shl 30, maxSize = 2L shl 30).accepts(a))
        assertFalse(AnnounceFilter(maxSize = 1L shl 30).accepts(a))
        assertTrue(AnnounceFilter.wild("Une.Seri?.*", "une.serie.s01"))
        assertEquals(700L * 1024 * 1024, AutodlAnnounces.parseSize("700 MB"))
        assertNull(AutodlAnnounces.parseSize("beaucoup"))
    }
}
