package fr.lillite.partage

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityManager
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
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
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
        // before the app's screen: Compose reads the list of services when its window opens
        .around(ServiceDeLecture())
        .around(compose)

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val vm get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val app get() = instrumentation.targetContext.applicationContext as PartageApp

    // unique to this run: an earlier pass left in logcat is never taken for this one
    private val marque = "n" + System.nanoTime()
    private val site = MockWebServer()
    private val adresse get() = "http://$HOTE:${site.port}/"

    @Before
    fun ouvrirLeSite() {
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
    }

    @After
    fun fermerLeSite() = site.close()

    /** What a complete pass of the service said since the page of this test (its unique mark) is on screen. */
    private fun derniereLecture(): List<String> {
        val lignes = shell("logcat -d -v raw -s ${LecteurDEssai.TAG}:I").lines()
        val passes = mutableListOf<List<String>>()
        var passe = mutableListOf<String>()
        for (ligne in lignes) {
            if (ligne == LecteurDEssai.FIN) {
                passes += passe
                passe = mutableListOf()
            } else {
                passe += ligne
            }
        }
        toutLu = passes.flatten()
        return passes.lastOrNull().orEmpty()
    }

    private var toutLu = emptyList<String>()

    private fun attendreLecture(quoi: String, ok: (List<String>) -> Boolean): List<String> {
        var lecture = emptyList<String>()
        // waitUntil, never a plain sleep: under this test rule, the app's screens only move on while it waits
        runCatching {
            compose.waitUntil(60_000) {
                Thread.sleep(500)
                lecture = derniereLecture()
                ok(lecture)
            }
        }.onFailure { throw AssertionError("$quoi : pas lu en 60 s ; dernière lecture : ${lecture.joinToString(" | ")}", it) }
        return lecture
    }

    private fun verifierLecture() {
        val textes = listOf("Titre $marque", "Paragraphe $marque", "Bloc $marque", "pseudo-$marque")
        // in one same pass: every text of the page, and the password field, announced as such
        val lecture = attendreLecture("page entière") { lignes ->
            textes.all { t -> lignes.any { t in it } } && lignes.any { it.startsWith(LecteurDEssai.MOT_DE_PASSE) }
        }
        val champ = lecture.first { it.startsWith(LecteurDEssai.MOT_DE_PASSE) }.removePrefix(LecteurDEssai.MOT_DE_PASSE)
        assertTrue("champ de mot de passe rempli, mais donné vide ou en clair : « $champ »", champ.isNotBlank() && champ.none { it.isLetterOrDigit() })
        assertFalse("mot de passe donné au service de lecture", toutLu.any { "secret-$marque" in it })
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
            // the first screen may still be settling right after the start, and a tap given then can be lost
            // (seen once on Android 17): tapped again until the page is open. What is tested here is the reading.
            val fermer = hasText(app.getString(R.string.outils_ecran_fermer))
            compose.waitUntil(30_000) {
                val ouverte = compose.onAllNodes(fermer).fetchSemanticsNodes().isNotEmpty()
                if (!ouverte && compose.onAllNodes(ouvrir).fetchSemanticsNodes().isNotEmpty()) compose.onAllNodes(ouvrir).onFirst().performClick()
                ouverte
            }
            verifierLecture()
        } finally {
            app.prefs.update { avant }
        }
    }

    private companion object {
        const val HOTE = "127.0.0.1"
    }
}

/** Without this flag, the test's own connection to Android switches every reading service off. */
private fun shell(commande: String): String {
    val ui = InstrumentationRegistry.getInstrumentation().getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    return ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(commande)).use { it.readBytes().decodeToString() }
}

/** [LecteurDEssai] switched on for the whole test, and the phone's own choice put back after it. */
private class ServiceDeLecture : TestRule {
    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            val avant = shell("settings get secure enabled_accessibility_services").trim()
            val nom = InstrumentationRegistry.getInstrumentation().context.packageName + "/" + LecteurDEssai::class.java.name
            try {
                shell("settings put secure enabled_accessibility_services $nom")
                shell("settings put secure accessibility_enabled 1")
                attendreLeService()
                base.evaluate()
            } finally {
                if (avant.isEmpty() || avant == "null") {
                    shell("settings delete secure enabled_accessibility_services")
                    shell("settings put secure accessibility_enabled 0")
                } else {
                    shell("settings put secure enabled_accessibility_services $avant")
                }
            }
        }
    }

    private fun attendreLeService() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = app.getSystemService(AccessibilityManager::class.java)
        val fin = System.currentTimeMillis() + 30_000
        while (manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).none { it.id.endsWith("LecteurDEssai") }) {
            if (System.currentTimeMillis() > fin) throw AssertionError("service de lecture d'essai pas allumé en 30 s")
            Thread.sleep(500)
        }
    }
}
