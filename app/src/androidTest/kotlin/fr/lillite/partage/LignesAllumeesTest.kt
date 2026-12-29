package fr.lillite.partage

import androidx.activity.compose.setContent
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import fr.lillite.partage.ui.NEW_MS
import fr.lillite.partage.ui.litSince
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

/**
 * PF-C16 : une ligne de résultat arrivée pendant la recherche reste allumée quelques secondes puis
 * s'éteint, avec sa propre minuterie ; les autres lignes ne sont pas redessinées chaque seconde.
 */
@RunWith(AndroidJUnit4::class)
class LignesAllumeesTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(compose)

    @Test
    fun uneLigneNouvelleSAllumePuisSEteint() {
        val arrivee = System.currentTimeMillis()
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread {
            compose.activity.setContent {
                MaterialTheme {
                    Text(if (litSince(arrivee)) "nouvelle allumée" else "nouvelle éteinte")
                    Text(if (litSince(0L)) "ancienne allumée" else "ancienne éteinte")
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        compose.onNodeWithText("nouvelle allumée").assertExists()
        compose.onNodeWithText("ancienne éteinte").assertExists()
        compose.mainClock.advanceTimeBy(NEW_MS + 1_000)
        compose.waitForIdle()
        compose.onNodeWithText("nouvelle éteinte").assertExists()
        compose.onNodeWithText("ancienne éteinte").assertExists()
    }

    @Test
    fun lesLignesEteintesNeSontPasRedessineesChaqueSeconde() {
        val dessins = AtomicInteger()
        val arrivee = System.currentTimeMillis()
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread {
            compose.activity.setContent {
                MaterialTheme {
                    LazyColumn {
                        items((0 until 2_000).toList(), key = { it }) { i ->
                            // the first rows arrived just now; the others in the opening burst
                            val lit = litSince(if (i < ALLUMEES) arrivee else 0L)
                            SideEffect { dessins.incrementAndGet() }
                            Text("Résultat $i" + if (lit) " (nouveau)" else "")
                        }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        compose.onNodeWithText("Résultat 0 (nouveau)").assertExists()
        compose.onNodeWithText("Résultat $ALLUMEES").assertExists()
        val apresPremierDessin = dessins.get()
        // dix secondes sans rien de nouveau : seules les lignes allumées sont redessinées, une fois
        // chacune quand elles s'éteignent ; aucune autre ligne ne l'est
        repeat(10) {
            compose.mainClock.advanceTimeBy(1_000)
            compose.waitForIdle()
        }
        assertEquals(apresPremierDessin + ALLUMEES, dessins.get())
        compose.onNodeWithText("Résultat 0").assertExists()
    }

    private companion object {
        const val ALLUMEES = 3
    }
}
