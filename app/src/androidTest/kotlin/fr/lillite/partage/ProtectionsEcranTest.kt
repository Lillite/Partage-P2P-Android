package fr.lillite.partage

import android.graphics.Bitmap
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.core.ResumeReport
import fr.lillite.partage.core.StartMode
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.core.files.PersonalFiles
import fr.lillite.partage.core.net.NoInternet
import fr.lillite.partage.files.ShareGuard
import fr.lillite.partage.files.ShareQuestions
import fr.lillite.partage.health.EmergencySave
import fr.lillite.partage.ui.CreatePrivacyWarning
import fr.lillite.partage.ui.NoInternetCard
import fr.lillite.partage.ui.RescueScreen
import fr.lillite.partage.ui.ResumeCard
import fr.lillite.partage.ui.SharePrivacyBanner
import fr.lillite.partage.ui.SharePrivacyDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** CM-3, PN-21 to PN-23, PN-29 on a real Android: the windows, their buttons, and their captures. */
@RunWith(AndroidJUnit4::class)
class ProtectionsEcranTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(AutorisationsAccordees()).around(AssistantDejaVu()).around(compose)

    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PartageApp
    private var rendu = 0

    private fun montrer(sombre: Boolean, contenu: @Composable () -> Unit) {
        val k = ++rendu
        compose.runOnUiThread {
            compose.activity.setContent {
                key(k) { MaterialTheme(colorScheme = if (sombre) darkColorScheme() else lightColorScheme()) { Surface { contenu() } } }
            }
        }
        compose.waitForIdle()
    }

    private fun capturer(nom: String, quoi: SemanticsMatcher = isRoot()) {
        val image = compose.onAllNodes(quoi).onFirst().captureToImage().asAndroidBitmap()
        assertTrue("capture vide : $nom", image.width > 0 && image.height > 0)
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val trouves = PersonalFiles.find(sequenceOf("RIB.pdf" to "", "coffre.kdbx" to "", "IMG_20260101.jpg" to "DCIM"))

    @Test fun laQuestionAvantDePartagerDesDocumentsPersonnels() {
        val reponses = mutableListOf<String>()
        listOf(false to "clair", true to "sombre").forEach { (sombre, nom) ->
            montrer(sombre) { SharePrivacyDialog(ShareQuestions.Ask(ShareQuestions.Why.NEW_FOLDER, setOf("a"), trouves), { reponses += "$it" }, { reponses += "annuler" }) }
            capturer("partage-documents-personnels-$nom", isDialog())
        }
        compose.onNode(hasText("coffre.kdbx", substring = true)).assertExists()
        compose.onNodeWithTag("partage-sans").performClick()
        compose.onNodeWithTag("partage-tout").performClick()
        assertEquals(listOf("false", "true"), reponses)
    }

    @Test fun lesBandeauxDuPartageEtDeLaCreation() {
        val vus = mutableListOf<Set<String>>()
        val places = mapOf("a" to ShareGuard.Place(ShareGuard.Choice.UNDECIDED, trouves))
        listOf(false to "clair", true to "sombre").forEach { (sombre, nom) ->
            montrer(sombre) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SharePrivacyBanner(places) { vus += it.keys }
                    SharePrivacyBanner(places.mapValues { it.value.copy(choice = ShareGuard.Choice.HELD) }) { }
                    CreatePrivacyWarning(listOf("/d/film.mkv", "/d/RIB.pdf")) { vus += it }
                }
            }
            capturer("bandeaux-documents-personnels-$nom")
        }
        compose.onNode(hasText(app.getString(R.string.prot_choisir))).performClick()
        compose.onNode(hasText(app.getString(R.string.prot_creer_sans))).performClick()
        assertEquals(listOf(setOf("a"), setOf("/d/RIB.pdf")), vus)
    }

    @Test fun sansInternetEtApresUnePanne() {
        var lu = false
        val r = ResumeReport.of(ResumeReport.Cause.CRASH, 0, List(5) { TransferState.DOWNLOADING }, started = true, online = true, careful = 2, held = 0)
        listOf(false to "clair", true to "sombre").forEach { (sombre, nom) ->
            montrer(sombre) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    NoInternetCard(NoInternet.LOGIN)
                    ResumeCard(r) { lu = true }
                }
            }
            capturer("sans-internet-et-apres-panne-$nom")
        }
        compose.onNode(hasText(app.getString(R.string.prot_page_connexion))).assertExists()
        compose.onNode(hasText(app.getString(R.string.panne_restauration_vu))).performClick()
        assertTrue(lu)
    }

    @Test fun laPageDeSecours() {
        var versions = 0
        val choix = mutableListOf<StartMode>()
        listOf(false to "clair", true to "sombre").forEach { (sombre, nom) ->
            montrer(sombre) { RescueScreen(null, false, { "java.lang.IllegalStateException: essai" }, {}, { _, _ -> }, { choix += it }, { versions++ }) }
            capturer("page-de-secours-$nom")
        }
        compose.onNodeWithTag("secours-versions").performScrollTo().performClick()
        assertEquals(1, versions)
        compose.onNodeWithTag("secours-rapport").performScrollTo().performClick()
        compose.onNode(hasText("IllegalStateException", substring = true)).assertExists()
        // a backup needs its password twice
        compose.onNodeWithTag("secours-sauvegarde").performScrollTo().performClick()
        val suite = compose.onNode(hasText(app.getString(R.string.prot_secours_choisir_endroit)))
        assertTrue(SemanticsProperties.Disabled in suite.fetchSemanticsNode().config)
        compose.onNode(hasText(app.getString(R.string.prot_annuler))).performClick()
        compose.onNodeWithTag("secours-hors-ligne").performScrollTo().performClick()
        compose.onNode(hasTestTag("secours-pause")).performScrollTo().performClick()
        assertEquals(listOf(StartMode.OFFLINE, StartMode.CAREFUL), choix)
    }

    /** BU-78: what is said of a card or a key that cannot be used as it is. */
    @Test fun lesCartesEtLesCles() {
        val cle = fr.lillite.partage.ui.StoragePlace("Clé USB", java.io.File("/mnt/media_rw/6B1C-88F0"), removable = true)
        listOf(false to "clair", true to "sombre").forEach { (sombre, nom) ->
            montrer(sombre) { Column(Modifier.padding(12.dp)) { fr.lillite.partage.ui.CardNotes(listOf(cle), listOf(cle), restartHelps = true, sdk = 29) } }
            capturer("cartes-et-cles-$nom")
        }
        compose.onNode(hasText(app.getString(R.string.carte_ancien_android))).assertExists()
        compose.onNode(hasText("Clé USB", substring = true)).assertExists()
        compose.onNode(hasText(app.getString(R.string.carte_redemarrer_bouton))).assertExists()
        montrer(false) { fr.lillite.partage.ui.CardNotes(listOf(cle), listOf(cle), restartHelps = false) }
        compose.onNode(hasText(app.getString(R.string.carte_redemarrer_bouton))).assertDoesNotExist()
        compose.onNode(hasText(app.getString(R.string.carte_fermee, "Clé USB"))).assertExists()
        assertEquals(app.getString(R.string.carte_ou_cle, "77AA-0001") + " › Films", fr.lillite.partage.ui.displayPath("/storage/77AA-0001/Films"))
    }

    /** PN-24: the three answers, each with its button. */
    @Test fun laSauvegardeProposee() {
        val reponses = mutableListOf<String>()
        listOf(false to "clair", true to "sombre").forEach { (sombre, nom) ->
            montrer(sombre) { Column(Modifier.padding(12.dp)) { fr.lillite.partage.ui.BackupProposalCard({ reponses += "oui" }) { reponses += "$it" } } }
            capturer("sauvegarde-proposee-$nom")
        }
        listOf(R.string.sauvegarde_proposee_oui, R.string.sauvegarde_proposee_tard, R.string.sauvegarde_proposee_jamais).forEach { compose.onNode(hasText(app.getString(it))).performClick() }
        assertEquals(listOf("oui", "false", "true"), reponses)
    }

    /** PN-24 to PN-27: the pages with what they now say. */
    @Test fun lesPagesSauvegardeEtPassage() {
        val f = java.io.File(app.cacheDir, "relue-essai.ppsav")
        fr.lillite.partage.automation.Backups.exportTo(app, null, app.prefs, android.net.Uri.fromFile(f), "motdepasse".toCharArray())
        f.delete()
        val vue = androidx.lifecycle.ViewModelProvider(compose.activity)[MainViewModel::class.java]
        listOf(false to "clair", true to "sombre").forEach { (sombre, nom) ->
            montrer(sombre) { fr.lillite.partage.ui.FullBackupScreen(vue) }
            val relue = app.getString(R.string.sauvegarde_relue, "", "", "").substringBefore(" :")
            compose.onNode(hasText(relue, substring = true)).performScrollTo().assertExists()
            capturer("sauvegarde-relue-$nom")
            montrer(sombre) { fr.lillite.partage.ui.HandoverScreen(vue) }
            compose.onNode(hasText(app.getString(R.string.reprise_explication))).assertExists()
            capturer("passage-reprise-$nom")
        }
    }

    /** PN-28: read only while the phone charges with its screen off, and once a week. */
    @Test fun lesBasesSontControleesAuRepos() {
        val garde = app.getSharedPreferences("controle-bases", android.content.Context.MODE_PRIVATE)
        garde.edit().clear().commit()
        assertEquals(false, fr.lillite.partage.health.BaseWatch.runIfDue(app) { false })
        assertTrue(fr.lillite.partage.health.BaseWatch.runIfDue(app) { true })
        assertEquals("pas deux fois la même semaine", false, fr.lillite.partage.health.BaseWatch.runIfDue(app) { true })
        assertEquals(emptyList<String>(), fr.lillite.partage.health.BaseWatch.damaged(app))
    }

    /** PN-21: a backup made without the engines says what it lacks. */
    @Test fun laSauvegardeDitCeQuiManque() {
        val f = java.io.File(app.cacheDir, "secours-essai.partage")
        val manque = fr.lillite.partage.automation.Backups.exportTo(app, null, app.prefs, android.net.Uri.fromFile(f), "motdepasse".toCharArray())
        assertTrue(f.length() > 0)
        assertTrue(app.getString(R.string.prot_part_identite) in manque)
        f.delete()
    }

    @Test fun toutEstEnregistreSansRienArreter() {
        // the networks start on their own shortly after the launch: wait until their state holds
        // still for 3 s, else the start that ends during the save looks like a change of the save
        var stable = System.currentTimeMillis()
        var vu = app.engines.started
        val fin = System.currentTimeMillis() + 90_000
        while (System.currentTimeMillis() < fin && System.currentTimeMillis() - stable < 3_000) {
            Thread.sleep(200)
            val maintenant = app.engines.started
            if (maintenant != vu || app.engines.startingThread != null) {
                vu = maintenant
                stable = System.currentTimeMillis()
            }
        }
        val marchait = app.engines.started
        assertTrue(EmergencySave(app).now("essai"))
        assertEquals(marchait, app.engines.started)
    }
}
