package fr.lillite.partage

import androidx.activity.compose.setContent
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import fr.lillite.partage.ed2k.UploadInfo
import fr.lillite.partage.ed2k.WaitingInfo
import fr.lillite.partage.ui.uploadRows
import fr.lillite.partage.ui.waitingRows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** PN-32 : deux clients eMule au même pseudo font deux lignes dans Envois, sans fermer l'appli. */
@RunWith(AndroidJUnit4::class)
class MemePseudoTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(compose)

    @Test
    fun deuxClientsAuMemePseudoFontDeuxLignes() {
        val envois = List(2) { UploadInfo("Même pseudo", "eMule 0.70b", "servi.txt", 1_000, 2_000, System.currentTimeMillis(), 1.0) }
        val attente = List(2) { WaitingInfo("Même pseudo", "eMule 0.70b", "attendu.txt", 60, 10, it + 1, false) }
        compose.runOnUiThread {
            compose.activity.setContent {
                MaterialTheme {
                    LazyColumn {
                        uploadRows(envois) { "" }
                        waitingRows(attente) { "" }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onAllNodesWithText("servi.txt").assertCountEquals(2)
        compose.onAllNodesWithText("attendu.txt", substring = true).assertCountEquals(2)
    }
}
