package fr.lillite.partage.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo

/**
 * GE-1 (lot L): the width classes of Android's window size guidance. Compact below 600 dp (phone in
 * portrait, unchanged), medium up to 840 dp, expanded from 840 dp (tablet, unfolded phone, a phone
 * in landscape for some models). Measured on the window, as MainActivity does for the rail, so
 * split screen and free windows count. With the rail, the content is about 80 dp narrower: at
 * 840 dp the list keeps about 330 dp.
 */
object WidthClass {
    const val MEDIUM_DP = 600
    const val EXPANDED_DP = 840

    /** GE-2: the list and its detail side by side. */
    fun listDetail(widthDp: Int): Boolean = widthDp >= EXPANDED_DP
}

/** GE-2: true when the current window is wide enough for the list and its detail side by side. */
@Composable
fun listDetailWide(): Boolean = WidthClass.listDetail(with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp().value.toInt() })
