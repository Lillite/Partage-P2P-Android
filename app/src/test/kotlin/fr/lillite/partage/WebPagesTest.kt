package fr.lillite.partage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** AF-31 to AF-35: the pure rules of the web pages' look. */
class WebPagesTest {
    private val d = WebPageSettings()

    @Test fun af31DarkFollowsTheAppOrTheChoice() {
        assertFalse(WebPages.look(d, "exemple.org", appDark = false).dark)
        assertTrue(WebPages.look(d, "exemple.org", appDark = true).dark)
        assertTrue(WebPages.look(d.copy(dark = "always"), null, appDark = false).dark)
        assertFalse(WebPages.look(d.copy(dark = "never"), null, appDark = true).dark)
    }

    @Test fun af33ValuesOutOfRangeComeBack() {
        val s = WebPages.normalized(WebPageSettings(dark = "?", textPercent = 999))
        assertEquals("app" to 200, s.dark to s.textPercent)
        assertEquals(50, WebPages.normalized(WebPageSettings(textPercent = 3)).textPercent)
        // read back from a saved or imported file
        assertEquals(200, migrate(UserSettings(webPages = WebPageSettings(textPercent = 999))).webPages.textPercent)
    }

    @Test fun af34AnExceptionCoversTheSiteAndItsParts() {
        assertEquals("exemple.org", WebPages.siteOf("https://WWW.Exemple.org/login?a=[b]#c"))
        // addresses a browser opens, though java.net.URI refuses them
        assertEquals("a_b.exemple.org", WebPages.siteOf("https://a_b.exemple.org/x|y%"))
        assertEquals("exemple.org", WebPages.siteOf("http://nom:mot@exemple.org.:8080"))
        assertEquals("[fe80::1]", WebPages.siteOf("http://[fe80::1]:9090/"))
        assertNull(WebPages.siteOf("about:blank"))
        assertNull(WebPages.siteOf(null))
        val s = d.copy(dark = "always", lightSites = WebPages.with(emptySet(), "exemple.org", true), ownZoomSites = setOf("exemple.net"))
        assertFalse(WebPages.look(s, "exemple.org", false).dark)
        assertFalse(WebPages.look(s, "login.exemple.org", false).dark)
        assertTrue(WebPages.look(s, "mauvaisexemple.org", false).dark)
        assertTrue(WebPages.look(s, "exemple.org", false).forceZoom)
        assertFalse(WebPages.look(s, "exemple.net", false).forceZoom)
        // taken back from a part of the site: what covers it goes
        assertEquals(emptySet<String>(), WebPages.with(s.lightSites, "login.exemple.org", false))
        assertEquals(s.lightSites, WebPages.with(s.lightSites, "login.exemple.org", true))
    }

    @Test fun af34TheDiagnosticNeverNamesTheSites() {
        val shown = WebPages.withoutSites(d.copy(lightSites = setOf("exemple.org", "exemple.net")))
        assertEquals(setOf("2 site(s)") to emptySet<String>(), shown.lightSites to shown.ownZoomSites)
    }

    @Test fun af35ChecksAreRecognised() {
        listOf(
            "https://challenges.cloudflare.com/turnstile/v0/api.js", "https://exemple.org/cdn-cgi/challenge-platform/h/b/orchestrate/chl_page/v1?ray=1",
            "https://js.hcaptcha.com/1/api.js", "https://www.google.com/recaptcha/api.js", "https://www.gstatic.com/recaptcha/releases/x/y.js",
            "https://exemple.org/.well-known/ddos-guard/js-challenge/index.js", "https://exemple.org/.within.website/x/cmd/anubis/static/js/main.mjs",
            "https://exemple.org/captcha.php?id=1",
        ).forEach { assertTrue(it, WebPages.isRobotCheck(it)) }
        listOf(
            "https://exemple.org/login", "https://exemple.org/?q=captcha", "https://exemple.org/cdn-cgi/challenge-platform/scripts/jsd/main.js",
            "https://exemple.org/cdn-cgi/challenge-platform/h/b/jsd/r/0.1:2:x/abc",
            "data:image/png;base64,captcha", "https://nothcaptcha.com/a",
        ).forEach { assertFalse(it, WebPages.isRobotCheck(it)) }
    }
}
