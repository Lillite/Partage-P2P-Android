package fr.lillite.partage.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration

/**
 * GE-1 (lot L): the width classes of Android's window size guidance. Compact below 600 dp (phone in
 * portrait, unchanged), medium up to 840 dp, expanded from 840 dp (tablet, unfolded phone, a phone
 * in landscape for some models). Read from the window, so split screen and free windows count.
 */
object WidthClass {
    const val MEDIUM_DP = 600
    const val EXPANDED_DP = 840

    /** GE-2: the list and its detail side by side. */
    fun listDetail(widthDp: Int): Boolean = widthDp >= EXPANDED_DP
}

/** GE-2: true when the current window is wide enough for the list and its detail side by side. */
@Composable
fun listDetailWide(): Boolean = WidthClass.listDetail(LocalConfiguration.current.screenWidthDp)
