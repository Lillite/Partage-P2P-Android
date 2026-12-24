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
        assertEquals("le texte d'aide de la définition", listOf("Clé du compte"), t.descriptions)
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
        assertEquals("l'adresse telle que la définition la construit, sans force-ssl", "http://site.example/1?k=K", first?.torrentUrl)
        assertEquals("la version https à côté", "https://site.example/1?k=K", first?.vars?.get("torrentSslUrl"))
        val forced = AutodlAnnounces(AutodlTracker.parse(multi), mapOf("authkey" to "K", "force-ssl" to "true"))
        forced.onLine("Name: Premier")
        assertEquals("avec force-ssl, la version https", "https://site.example/1?k=K", forced.onLine("Link: http://site.example/1")?.torrentUrl)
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
        val noSize = AutodlAnnounces.Announce(mapOf("torrentName" to "Sans.Taille"), emptyMap())
        assertFalse("sans taille, un minimum fixé refuse", AnnounceFilter(minSize = 1).accepts(noSize))
        assertTrue(AnnounceFilter.wild("Une.Seri?.*", "une.serie.s01"))
        assertEquals(700L * 1024 * 1024, AutodlAnnounces.parseSize("700 MB"))
        assertNull(AutodlAnnounces.parseSize("beaucoup"))
        // « , » separates thousands, as autodl reads it
        assertEquals((1234.0 * 1024 * 1024).toLong(), AutodlAnnounces.parseSize("1,234 MB"))
        assertEquals((1234.5 * 1024 * 1024).toLong(), AutodlAnnounces.parseSize("1,234.5 MiB"))
    }

    @Test
    fun aReplacementIsLiteralAndASlowExpressionOnlyLosesItsLine() {
        val def = """
            <?xml version="1.0"?>
            <trackerinfo type="ex3" shortName="EX3" longName="Exemple trois" siteName="">
              <settings/>
              <servers><server network="N" serverNames="irc.example" channelNames="#a" announcerNames="R"/></servers>
              <parseinfo>
                <linepatterns>
                  <extract><regex value="^New: (.+)$"/><vars><var name="torrentName"/></vars></extract>
                  <extract><regex value="^Slow: ((a+)+)+b$"/><vars><var name="torrentName"/></vars></extract>
                </linepatterns>
                <linematched>
                  <varreplace name="name1" srcvar="torrentName" regex="\." replace="${'$'}1\"/>
                  <var name="torrentUrl"><string value="https://site.example/x"/></var>
                </linematched>
              </parseinfo>
            </trackerinfo>
        """.trimIndent()
        val a = AutodlAnnounces(AutodlTracker.parse(def), emptyMap())
        assertEquals("le remplacement est pris tel quel, comme en Perl", "Un${'$'}1\\Deux", a.onLine("New: Un.Deux")?.vars?.get("name1"))
        val started = System.nanoTime()
        val slow = runCatching { a.onLine("Slow: " + "a".repeat(40) + "c") }
        assertTrue("une expression qui ne finit pas est arrêtée", slow.exceptionOrNull() is AutodlAnnounces.TooSlow)
        assertTrue("en moins de 2 s", System.nanoTime() - started < 2_000_000_000L)
        assertEquals("la ligne suivante est lue normalement", "Trois", a.onLine("New: Trois")?.torrentName)
    }

    @Test
    fun namesWithASpaceOrALineBreakAreNotKept() {
        val def = single.replace("""channelNames="#annonces, #annonces-hd"""", """channelNames="#annonces, #x&#13;&#10;QUIT, #a b"""")
        assertEquals(listOf("#annonces"), AutodlTracker.parse(def).servers[0].channels)
    }
}
