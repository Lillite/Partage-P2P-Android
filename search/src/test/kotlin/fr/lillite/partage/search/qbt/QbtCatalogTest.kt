package fr.lillite.partage.search.qbt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** LD-39: the official list and the community's wiki page, as the app reads them. */
class QbtCatalogTest {
    @Test fun officialVersions() {
        val list = QbtCatalog.parseOfficial(listOf("eztv: 1.24", "jackett: 4.14", "", "pas une ligne", "../x: 1.0").joinToString("\n"))
        assertEquals(listOf("eztv.py", "jackett.py"), list.map { it.file })
        assertEquals("1.24", list[0].version)
        assertEquals(QbtCatalog.OFFICIAL_BASE + "eztv.py", list[0].download)
        assertTrue(list.all { it.origin == QbtOrigin.OFFICIAL })
    }

    private val wiki = """
        Intro.
        == Plugins for Public Sites ==
        {|class="sortable"
        |-
        ! Search Engine
        ! Author (Repository)
        ! Version
        ! Last Update
        ! Download Link
        ! Comments
        <!-- Entry template
        |-
        | [SiteURL [[SiteFaviconURL]] SiteName]
        -->
        |-
        | [https://site-un.example/ [[https://exemple.test/icone.png]] Site Un]
        | [https://depot.example/auteur Auteur Un]
        | 1.2
        | 19 Mar<br>2023
        | [https://depot.example/raw/site_un.py 📥&nbsp;Download]<br>[https://depot.example#readme 📖&nbsp;Readme]
        | ✔️ qbt 4.3.x / Python 3.8.5 <br>**READ REPOSITORY NOTES**
        |-
        | [https://site-deux.example/ 🌐 Site Deux]
        | [https://depot.example/deux Deux]
        | 0.9
        | 1 Jan<br>2020
        | [https://depot.example/raw/deux.py 📥&nbsp;Download]
        | ✔️ qbt 4.0.x<br> ❌ qbt 4.6+ Will break the plugin system.
        |-
        | [https://site-trois.example/ 🌐 Site Trois]
        | [https://depot.example/trois Trois]
        | 2.0
        | 2 Feb<br>2024
        | [https://depot.example/trois.zip 📥&nbsp;Download]
        | ❗ Working when protection
          is disabled
        |}
        == Plugins for Private Sites ==
        {|class="sortable"
        |-
        | [https://prive.example/ 🌐 Site Privé]
        | [https://depot.example/p P]
        | 1.0
        | 3 Mar<br>2025
        | [https://depot.example/raw/prive.py 📥&nbsp;Download]
        | ✔️ needs an account
        |}
    """.trimIndent()

    @Test fun unofficialTables() {
        val list = QbtCatalog.parseUnofficial(wiki)
        assertEquals(listOf("Site Un", "Site Deux", "Site Trois", "Site Privé"), list.map { it.name })
        val un = list[0]
        assertEquals("https://site-un.example/", un.site)
        assertEquals("Auteur Un", un.author)
        assertEquals("1.2", un.version)
        assertEquals("19 Mar 2023", un.updated)
        assertEquals("site_un.py", un.file)
        assertEquals("✔️ qbt 4.3.x / Python 3.8.5 READ REPOSITORY NOTES", un.comments)
        assertFalse(un.broken || un.warning || un.privateSite)
        assertTrue(list[1].broken)
        // not a « .py »: shown, with its link, but not installable from the app
        assertNull(list[2].file)
        assertTrue(list[2].warning)
        assertEquals("❗ Working when protection is disabled", list[2].comments)
        assertTrue(list[3].privateSite)
        assertTrue(list.all { it.origin == QbtOrigin.UNOFFICIAL })
    }

    @Test fun linksAndText() {
        assertEquals(listOf("https://a.example/x.py" to "Download"), QbtCatalog.links("[https://a.example/x.py 📥&nbsp;Download]"))
        assertEquals("Nom du site", QbtCatalog.plain("[https://a.example [[https://a.example/i.png]] Nom du site]"))
    }
}
