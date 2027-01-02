package fr.lillite.partage

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.test.ext.junit.runners.AndroidJUnit4
import fr.lillite.partage.bittorrent.RateSchedule
import fr.lillite.partage.ui.DayChips
import fr.lillite.partage.ui.OrgTextList
import fr.lillite.partage.ui.WordTabRow
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A very large text cuts no word of a chip or a tab; a text being typed stays when the screen turns. */
@RunWith(AndroidJUnit4::class)
class TexteGeantTest {
    @get:Rule val compose = createComposeRule()

    @Test fun lesMotsRestentSurUneLigne() {
        val tabs = listOf("Fonctions", "Projets", "Licences")
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                Column(Modifier.width(320.dp)) {
                    DayChips(setOf(1)) {}
                    WordTabRow(0) { tabs.forEachIndexed { i, t -> Tab(i == 0, {}, text = { Text(t) }) } }
                    Text("x")
                }
            }
        }
        val line = compose.onNodeWithText("x").getUnclippedBoundsInRoot().height
        ((1..7).map(RateSchedule::dayLabel) + tabs).forEach { word ->
            val height = compose.onNodeWithText(word, useUnmergedTree = true).getUnclippedBoundsInRoot().height
            assertTrue("$word : $height pour une ligne de $line", height < line * 1.6f)
        }
    }

    @Test fun leTexteTapeResteQuandLEcranTourne() {
        val turn = StateRestorationTester(compose)
        turn.setContent { OrgTextList("Motif", emptyList(), emptyList(), { true }) {} }
        compose.onNode(hasSetTextAction()).performTextInput("film")
        turn.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("film").assertExists()
    }
}
