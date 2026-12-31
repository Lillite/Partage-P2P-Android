package fr.lillite.partage

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.view.View
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.core.security.LockMode
import fr.lillite.partage.security.CoveredWindows
import fr.lillite.partage.security.LockState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File

/** Ce qu'une autre appli demande (CF-26, AF-25), et les fenêtres pendant le verrou (CF-78). */
@RunWith(AndroidJUnit4::class)
class DemandesDuDehorsTest {
    private val compose = createEmptyComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(AutorisationsAccordees()).around(AssistantDejaVu()).around(compose)

    private val ctx: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefs get() = (ctx.applicationContext as PartageApp).prefs

    /** La réponse à la question du verrou, donnée par le test (l'émulateur n'a pas de code). */
    @Volatile private var reponse: ((Boolean) -> Unit)? = null

    @Before
    fun question() { LockState.questionForTests = { reponse = it } }

    @After
    fun remettre() {
        LockState.questionForTests = null
        prefs.update { it.copy(appLock = LockMode.OFF.name, display = DisplaySettings(), theme = "system") }
    }

    private fun lien() = Intent(Intent.ACTION_VIEW, Uri.parse(LIEN)).setClass(ctx, MainActivity::class.java)

    private fun envoi(u: Uri) = Intent(Intent.ACTION_SEND).setClass(ctx, MainActivity::class.java).setType("*/*").putExtra(Intent.EXTRA_STREAM, u)

    private fun verrouillerAuRetour() = prefs.update { it.copy(appLock = LockMode.APP.name, appLockDelayS = 0) }

    private fun deverrouiller() = InstrumentationRegistry.getInstrumentation().runOnMainSync { reponse!!(true) }

    /** Les fenêtres de l'appli visibles à l'écran : 1 = l'écran principal seul. */
    private fun fenetres(): Int {
        var n = 0
        InstrumentationRegistry.getInstrumentation().runOnMainSync { n = CoveredWindows.roots().count { it.visibility == View.VISIBLE } }
        return n
    }

    private fun attendre(texte: String) = compose.waitUntil(ATTENTE_MS) { compose.onAllNodesWithText(texte).fetchSemanticsNodes().isNotEmpty() }

    /** Captures claire et sombre de la fenêtre du dessus, jointes aux rapports de la CI. */
    private fun capturer(nom: String) {
        for ((theme, suffixe) in listOf("light" to "clair", "dark" to "sombre")) {
            prefs.update { it.copy(theme = theme) }
            compose.waitForIdle()
            val image = compose.onAllNodes(isRoot()).onLast().captureToImage().asAndroidBitmap()
            assertTrue("capture vide : $nom", image.width > 0 && image.height > 0)
            TestStorage().openOutputFile("captures/$nom-$suffixe.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test
    fun uneFenetreOuverteEstCacheePendantLeVerrouPuisRevient() {
        ActivityScenario.launch<MainActivity>(lien()).use { ecran ->
            attendre(AJOUTER)
            assertEquals(2, fenetres())
            verrouillerAuRetour()
            ecran.moveToState(Lifecycle.State.CREATED)
            ecran.moveToState(Lifecycle.State.RESUMED)
            attendre(VERROUILLEE)
            compose.waitUntil(ATTENTE_MS) { fenetres() == 1 }
            deverrouiller()
            compose.waitUntil(ATTENTE_MS) { fenetres() == 2 }
            compose.onNodeWithText("essai-partage.bin").assertIsDisplayed()
            compose.onNodeWithText("Annuler").performClick()
        }
    }

    @Test
    fun uneSaisieResteQuandSaDemandeChangePendantLeVerrou() {
        ActivityScenario.launch<MainActivity>(lien().setData(Uri.parse(MAGNET))).use { ecran ->
            attendre(ETIQUETTES)
            compose.onNodeWithText(ETIQUETTES).performScrollTo().performTextInput("essai-saisie")
            verrouillerAuRetour()
            ecran.moveToState(Lifecycle.State.CREATED)
            ecran.moveToState(Lifecycle.State.RESUMED)
            attendre(VERROUILLEE)
            ecran.onActivity { ViewModelProvider(it)[MainViewModel::class.java].setAddAnonymous(1) }
            compose.waitForIdle()
            deverrouiller()
            compose.waitUntil(ATTENTE_MS) { fenetres() == 2 }
            compose.onNodeWithText("essai-saisie").assertExists()
            ecran.onActivity { ViewModelProvider(it)[MainViewModel::class.java].cancelAdd() }
        }
    }

    @Test
    fun unLienRecuPendantLeVerrouAttendLeDeverrouillage() {
        verrouillerAuRetour()
        ActivityScenario.launch<MainActivity>(lien()).use {
            attendre(VERROUILLEE)
            // le temps du démarrage, puis de plusieurs regards : aucune fenêtre ne s'ouvre
            val fin = System.currentTimeMillis() + CALME_MS
            while (System.currentTimeMillis() < fin) {
                compose.waitForIdle()
                assertEquals(1, fenetres())
                Thread.sleep(100)
            }
            compose.onNodeWithText(AJOUTER).assertDoesNotExist()
            deverrouiller()
            attendre(AJOUTER)
            compose.onNodeWithText("essai-partage.bin").assertIsDisplayed()
            compose.onNodeWithText("Annuler").performClick()
        }
    }

    @Test
    fun lesNomsDesFichiersAEnvoyerSontMontres() {
        val dossier = File(ctx.getExternalFilesDir(null), "Download").apply { mkdirs() }
        val f = File(dossier, "vacances-essai.txt").apply { writeText("bonjour") }
        val u = FileProvider.getUriForFile(ctx, ctx.packageName + AUTORITE, f)
        ActivityScenario.launch<MainActivity>(envoi(u)).use {
            attendre("vacances-essai.txt")
            compose.onNodeWithText("vacances-essai.txt").assertIsDisplayed()
            capturer("envoyer-a-un-ami")
        }
    }

    @Test
    fun unFichierInterneNEstPasPropose() {
        val f = File(ctx.filesDir, "interne-essai.txt").apply { writeText("secret") }
        for (chemin in listOf(f.path, "/data/data/${ctx.packageName}/files/interne-essai.txt")) {
            ActivityScenario.launch<MainActivity>(envoi(Uri.fromFile(File(chemin)))).use { ecran ->
                attendre("Un fichier interne de Partage P2P ne peut pas être envoyé")
                compose.onNodeWithText("Envoyer 1 fichier(s) à…").assertDoesNotExist()
                ecran.onActivity { assertTrue(ViewModelProvider(it)[MainViewModel::class.java].shareToFriend.value.isEmpty()) }
            }
        }
    }

    @Test
    fun lAffichageNeChangePasSansConfirmation() {
        prefs.update { it.copy(display = PERSO) }
        val demande = Intent(Intent.ACTION_VIEW).setClass(ctx, MainActivity::class.java).putExtra(Shortcuts.EXTRA_DEFAULT_DISPLAY, true)
        ActivityScenario.launch<MainActivity>(demande).use {
            attendre("Remettre l'affichage par défaut")
            capturer("affichage-defaut")
            assertEquals(PERSO, prefs.settings.value.display)
            compose.onNodeWithText("Annuler").performClick()
            compose.waitForIdle()
            assertEquals(PERSO, prefs.settings.value.display)
        }
        // l'ancien raccourci marche encore, une fois confirmé
        ActivityScenario.launch<MainActivity>(demande).use {
            attendre("Remettre")
            compose.onNodeWithText("Remettre").performClick()
            compose.waitUntil(ATTENTE_MS) { prefs.settings.value.display == DisplaySettings() }
        }
        // et celui de l'icône n'a rien à demander
        prefs.update { it.copy(display = PERSO) }
        ActivityScenario.launch(MainActivity::class.java).use { ecran ->
            var depart: Intent? = null
            ecran.onActivity { depart = it.intent }
            ctx.startActivity(
                Intent(ctx, BtShortcutActivity::class.java).setAction(BtShortcutActivity.ACTION_DISPLAY).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            compose.waitUntil(ATTENTE_MS) { prefs.settings.value.display == DisplaySettings() }
            // le test retrouve sa fenêtre par la demande qui l'a ouverte : la lui rendre
            ecran.onActivity { it.intent = depart }
        }
    }

    private companion object {
        const val LIEN = "ed2k://|file|essai-partage.bin|1048576|0123456789ABCDEF0123456789ABCDEF|/"
        const val MAGNET = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=essai"
        const val ETIQUETTES = "Étiquettes (séparées par des virgules)"
        const val AJOUTER = "Ajouter ce téléchargement ?"
        const val VERROUILLEE = "Partage P2P est verrouillée"
        const val AUTORITE = ".fichiers"
        const val ATTENTE_MS = 15_000L
        const val CALME_MS = 5_000L
        val PERSO = DisplaySettings(textScale = 120)
    }
}
