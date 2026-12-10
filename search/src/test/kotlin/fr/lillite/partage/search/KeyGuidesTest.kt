package fr.lillite.partage.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyGuidesTest {
    private fun site(info: String) = object : SiteInfo {
        override val id = "x"
        override val name = "Exemple"
        override val description = ""
        override val type = "private"
        override val language = "fr-FR"
        override val links = listOf("https://exemple.org/")
        override val userSettings = listOf(
            mapOf("name" to "info", "type" to "info", "default" to info),
            mapOf("name" to "apikey", "type" to "text", "label" to "API Key"),
        )
        override val requiredFields = listOf("apikey")
        override val needsSession = false
        override fun defaultConfig() = emptyMap<String, Any?>()
    }

    @Test fun linksComeFromTheSiteItselfOnly() {
        val s = site("Find your key on <a href=\"/usercp.php?action=api\">your profile</a> or at https://exemple.org/user/settings. Not at https://ailleurs.com/vol.php")
        val links = KeyGuides.links(s).map { it.second }
        assertEquals(listOf("https://exemple.org/usercp.php?action=api", "https://exemple.org/user/settings", "https://exemple.org/"), links)
    }

    @Test fun stepsSayWhereToLook() {
        val g = KeyGuides.forField(site(""), "apikey", "API Key")
        assertTrue(g.steps.any { "API" in it })
        assertEquals(listOf("https://exemple.org/"), g.links.map { it.second })
    }
}
