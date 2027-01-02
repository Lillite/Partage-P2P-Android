package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag

/**
 * RS-209 : un texte suivi de ses boutons. Le texte prend toute la largeur (à côté d'un éventuel
 * interrupteur ou d'une icône, dans [beside]) et les boutons passent dessous, à la ligne quand la
 * place manque. Avant, texte et boutons partageaient une seule ligne : avec une grande police ou un
 * écran étroit, les boutons écrasaient le texte, coupé en plein mot.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TextAndButtons(
    modifier: Modifier = Modifier,
    beside: @Composable RowScope.() -> Unit = {},
    buttons: @Composable FlowRowScope.() -> Unit,
    text: @Composable RowScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().testTag("ligne-texte"), verticalAlignment = Alignment.CenterVertically) {
            text()
            beside()
        }
        FlowRow(
            Modifier.fillMaxWidth().testTag("ligne-boutons"),
            horizontalArrangement = Arrangement.End,
            verticalArrangement = Arrangement.Center,
            content = buttons,
        )
    }
}
