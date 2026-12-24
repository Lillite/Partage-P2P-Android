package fr.lillite.partage.ui

/**
 * GE-1 (lot L): the width classes of Android's window size guidance. Compact below 600 dp (phone in
 * portrait, unchanged), medium up to 840 dp, expanded from 840 dp (tablet, unfolded phone, a phone
 * in landscape for some models). Measured on the screen that shows the list (ListDetailLayout),
 * so split screen, free windows and the navigation rail count (the rail is already taken off). At
 * 840 dp of content, half for the list at first, the list keeps 420 dp.
 */
object WidthClass {
    const val MEDIUM_DP = 600
    const val EXPANDED_DP = 840

    /** GE-2: the list and its detail side by side. */
    fun listDetail(widthDp: Int): Boolean = widthDp >= EXPANDED_DP
}
