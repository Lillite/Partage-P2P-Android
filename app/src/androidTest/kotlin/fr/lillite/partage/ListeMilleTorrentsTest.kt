package fr.lillite.partage

import androidx.activity.compose.setContent
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.ext.junit.runners.AndroidJUnit4
import fr.lillite.partage.bittorrent.BtTorrent
import fr.lillite.partage.core.TransferState
import fr.lillite.partage.ui.BtListRow
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * LA-23 : une liste de 1 000 torrents se parcourt d'un bout à l'autre dans chaque densité, sans
 * erreur et vite (les lignes sont dessinées par l'appareil réel, hors moteur).
 */
@RunWith(AndroidJUnit4::class)
class ListeMilleTorrentsTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(compose)

    private val etats = TransferState.entries

    private fun torrent(i: Int) = BtTorrent(
        "%040x".format(i), "Torrent n° $i avec un nom assez long pour passer sur deux lignes", etats[i % etats.size],
        (i % 101) / 100f, 4_000_000_000L, 40_000_000L * (i % 101), 4_000_000_000L, (i * 1000L) % 3_000_000, (i * 300L) % 500_000,
        i % 50, i % 7, 300, 120, 1_000_000L * i, 2_000_000L * i, 3600L + i, i, "/stockage/Download",
        false, true, i % 13 == 0, listOf("t$i.example", "tracker.i2p").take(1 + i % 2), if (i % 3 == 0) "Films" else "", setOf("lot$i"),
        0, 0, 0, 0, if (i % 97 == 0) "Erreur de test" else null,
    )

    @Test
    fun milleTorrentsDansChaqueDensite() {
        val liste = (0 until 1000).map(::torrent)
        listOf("COMFORTABLE", "COMPACT", "DETAILED").forEach { densite ->
            val reglages = BtTabSettings(density = densite, showQueue = densite != "COMFORTABLE")
            compose.runOnUiThread {
                compose.activity.setContent {
                    MaterialTheme {
                        LazyColumn(Modifier.testTag("liste")) {
                            items(liste, key = { it.id }) { t ->
                                BtListRow(t, reglages, i2pOn = true, onToggle = {}, pieces = { FloatArray(64) { k -> (k % 3) / 2f } }) { Text(t.name) }
                            }
                        }
                    }
                }
            }
            compose.waitForIdle()
            val debut = System.nanoTime()
            for (index in listOf(250, 500, 750, 999, 0)) {
                compose.onNodeWithTag("liste").performScrollToIndex(index)
                compose.waitForIdle()
            }
            val ms = (System.nanoTime() - debut) / 1_000_000
            compose.onNodeWithText("Torrent n° 0 avec un nom assez long pour passer sur deux lignes", substring = true).assertExists()
            // large marge pour un émulateur sans accélération graphique ; un blocage se compte en dizaines de secondes
            assertTrue("$densite : $ms ms", ms < 20_000)
        }
    }
}
