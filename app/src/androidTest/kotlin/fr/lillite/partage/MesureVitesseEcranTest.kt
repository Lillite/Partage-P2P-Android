package fr.lillite.partage

import android.graphics.Bitmap
import android.os.Environment
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.bittorrent.SpeedBrake
import fr.lillite.partage.core.files.StorageBench
import fr.lillite.partage.ui.SpeedMeasureScreen
import fr.lillite.partage.ui.StorageBrakeNote
import fr.lillite.partage.ui.StorageResult
import fr.lillite.partage.ui.TrialResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File

/** OPT-19, OPT-20 : la page « Mesurer la vitesse », une vraie mesure du stockage, et ses captures en clair et en sombre. */
@RunWith(AndroidJUnit4::class)
class MesureVitesseEcranTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(compose)

    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun capturer(nom: String) {
        val image = compose.onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap()
        assertTrue("capture vide : $nom", image.width > 0 && image.height > 0)
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun laPageMesureLeStockageEtNeLaisseRien() {
        val dossier = File(app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "mesure").apply { mkdirs() }
        val vm = ViewModelProvider(compose.activity)[MainViewModel::class.java]
        val m = ViewModelProvider(compose.activity)[SpeedMeasureModel::class.java]
        m.choose(dossier.absolutePath)
        compose.runOnUiThread { compose.activity.setContent { MaterialTheme { Surface { SpeedMeasureScreen(vm, m) } } } }
        compose.waitForIdle()
        compose.onNode(hasText(app.getString(R.string.mesure_lancer_essai))).assertExists()
        compose.onNode(hasText(app.getString(R.string.mesure_lancer_stockage))).performClick()
        compose.waitUntil(180_000) { m.step.value == null && (m.storage.value != null || m.message.value != null) }
        // un émulateur presque plein le dit : c'est aussi une réponse juste
        val r = m.storage.value
        if (r == null) assertEquals(app.getString(R.string.mesure_pas_de_place), m.message.value) else {
            assertTrue("$r", r.writeRate > 0 && r.slowestRate <= r.writeRate + 1 && r.checkRate > 0)
            compose.onNodeWithTag("mesure-stockage").assertExists()
            assertEquals("retrouvée pour un torrent de ce dossier", r, StorageMeasures.of(app, File(dossier, "torrent").path))
        }
        assertEquals("rien ne reste dans le dossier", 0, dossier.list()!!.size)
        dossier.delete()
    }

    @Test fun lesResultatsDisentCeQuiLimite() {
        val stockage = StorageBench.Result(88L shl 20, 14L shl 20, 610L shl 20, true, StorageBench.WANTED, 1_780_000_000_000)
        val essai = SpeedMeasureModel.Trial(58L shl 20, 31L shl 20, 22L shl 20, 14, 87, SpeedBrake(SpeedBrake.Cause.STORAGE).text)
        var demandes = 0
        listOf(false to "clair", true to "sombre").forEach { (sombre, nom) ->
            compose.runOnUiThread {
                compose.activity.setContent {
                    key(sombre) {
                        MaterialTheme(colorScheme = if (sombre) darkColorScheme() else lightColorScheme()) {
                            Surface {
                                Column(Modifier.padding(16.dp)) {
                                    StorageResult(stockage, essai.line)
                                    TrialResult(essai)
                                    StorageBrakeNote(SpeedBrake(SpeedBrake.Cause.STORAGE), "/dossier/inconnu") { demandes++ }
                                    StorageBrakeNote(SpeedBrake(SpeedBrake.Cause.LINE), "/dossier/inconnu") { error("rien à mesurer") }
                                }
                            }
                        }
                    }
                }
            }
            compose.waitForIdle()
            compose.onNode(hasText(app.getString(R.string.mesure_verdict_part, 53, essai.brake))).assertExists()
            capturer("mesurer-la-vitesse-$nom")
            // un seul bouton : seule une fiche freinée par le stockage le propose
            compose.onNode(hasText(app.getString(R.string.mesure_lancer_stockage))).performClick()
        }
        assertEquals(2, demandes)
    }
}
