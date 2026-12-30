package fr.lillite.partage

import android.app.UiAutomation
import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.net.InetAddress

/**
 * DG-69: a real reading service (LecteurDEssai) reads the web pages shown in the app, as « Sélectionner
 * pour prononcer » does, and never gets the characters of a password; signing in still works.
 */
@RunWith(AndroidJUnit4::class)
class PageWebLisibleTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(compose)

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val vm get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val app get() = instrumentation.targetContext.applicationContext as PartageApp

    // unique to this run: an earlier pass left in logcat is never taken for this one
    private val marque = "n" + System.nanoTime()
    private val site = MockWebServer()
    private val adresse get() = "http://$HOTE:${site.port}/"
    private var services = ""

    /** Without this flag, the test's own connection to Android switches every reading service off. */
    private fun shell(commande: String): String {
        val ui = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        return ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(commande)).use { it.readBytes().decodeToString() }
    }

    @Before
    fun preparer() {
        site.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse.Builder()
                .setHeader("Content-Type", "text/html; charset=utf-8")
                .setHeader("Set-Cookie", "session=ouverte")
                .body(
                    "<html><body><h1>Titre $marque</h1><p>Paragraphe $marque</p><div>Bloc $marque</div>" +
                        "<form><label>Nom <input type=text value='pseudo-$marque'></label>" +
                        "<label>Mot de passe <input type=password value='secret-$marque'></label></form></body></html>",
                ).build()
        }
        // 127.0.0.1 and nothing else: Android's own loopback address is ::1
        site.start(InetAddress.getByName(HOTE), 0)
        services = shell("settings get secure enabled_accessibility_services").trim()
        shell("settings put secure enabled_accessibility_services ${instrumentation.context.packageName}/${LecteurDEssai::class.java.name}")
        shell("settings put secure accessibility_enabled 1")
    }

    @After
    fun ranger() {
        if (services.isEmpty() || services == "null") {
            shell("settings delete secure enabled_accessibility_services")
            shell("settings put secure accessibility_enabled 0")
        } else {
            shell("settings put secure enabled_accessibility_services $services")
        }
        site.close()
    }

    private fun lu(): List<String> = shell("logcat -d -v raw -s ${LecteurDEssai.TAG}:I").lines().filter { it.isNotBlank() }

    private fun verifierLecture() {
        val fin = System.currentTimeMillis() + 60_000
        var lignes: List<String>
        do {
            Thread.sleep(1_000)
            lignes = lu()
        } while (System.currentTimeMillis() < fin && lignes.none { "Bloc $marque" in it })
        val vues = lignes.takeLast(30).joinToString(" | ")
        for (texte in listOf("Titre $marque", "Paragraphe $marque", "Bloc $marque", "pseudo-$marque")) {
            assertTrue("« $texte » jamais lu ; lu : $vues", lignes.any { texte in it })
        }
        // the field itself is announced as a password, and its characters are never given
        assertTrue("champ de mot de passe non signalé ; lu : $vues", lignes.any { it.startsWith(LecteurDEssai.MOT_DE_PASSE) })
        assertFalse("mot de passe donné au service de lecture", lignes.any { "secret-$marque" in it })
    }

    @Test
    fun pageDeConnexionLueEtConnexionGardee() {
        compose.runOnUiThread { vm.openVerification(adresse) }
        verifierLecture()
        // signing in works as before: the site's cookie is kept
        compose.onAllNodes(hasText(app.getString(R.string.ui_sitesscreen_fini))).onFirst().performClick()
        try {
            compose.waitUntil(10_000) { vm.siteAccesses.value.any { it.host == HOTE } }
        } finally {
            compose.runOnUiThread { vm.forgetSiteAccess(HOTE) }
        }
    }

    @Test
    fun interfaceDUnAutreAppareilLue() {
        val avant = app.prefs.settings.value
        try {
            app.prefs.update { it.copy(remoteDevices = listOf(RemoteDevice("Autre $marque", adresse))) }
            compose.runOnUiThread { vm.openSettings("remote") }
            val ouvrir = hasText(app.getString(R.string.outils_ecran_ouvrir))
            compose.waitUntil(15_000) { compose.onAllNodes(ouvrir).fetchSemanticsNodes().isNotEmpty() }
            compose.onAllNodes(ouvrir).onFirst().performClick()
            verifierLecture()
        } finally {
            app.prefs.update { avant }
        }
    }

    private companion object {
        const val HOTE = "127.0.0.1"
    }
}
