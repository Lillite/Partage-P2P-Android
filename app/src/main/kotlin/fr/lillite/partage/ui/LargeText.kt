package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import fr.lillite.partage.bittorrent.RateSchedule

/** From here on, words no longer fit side by side on a phone. */
private const val LARGE = 1.3f

/** Whether the text is so large that what usually stands on one line goes below. */
@Composable
internal fun largeText(): Boolean = LocalDensity.current.fontScale > LARGE

/** Tabs sharing the width; with a large text each one takes what its name needs, and the row scrolls. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WordTabRow(selected: Int, tabs: @Composable () -> Unit) {
    if (largeText()) PrimaryScrollableTabRow(selected, edgePadding = 8.dp, tabs = tabs) else PrimaryTabRow(selected, tabs = tabs)
}

/** Buttons or chips side by side, on the next line when they no longer fit: never cut in the middle of a word. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ButtonsLine(modifier: Modifier = Modifier, gap: Int = 8, content: @Composable FlowRowScope.() -> Unit) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(gap.dp), content = content)
}

/** The days a schedule runs (1 = Monday). */
@Composable
internal fun DayChips(days: Set<Int>, onChange: (Set<Int>) -> Unit) {
    ButtonsLine(Modifier.testTag("jours"), gap = 4) {
        for (d in 1..7) {
            FilterChip(d in days, { onChange(if (d in days) days - d else days + d) }, { Text(RateSchedule.dayLabel(d)) })
        }
    }
}
