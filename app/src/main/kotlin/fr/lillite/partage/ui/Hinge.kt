package fr.lillite.partage.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import kotlinx.coroutines.flow.map

/**
 * GE-3: the hinge of a foldable phone, in the window's pixels, when it really parts the screen in two
 * side by side (book posture, or a hinge with a gap): [left] and [right] are its edges.
 */
data class Hinge(val left: Int, val right: Int)

/**
 * GE-3: where the list stops and the detail starts, in the pixels of a box, when [Hinge] crosses it:
 * nothing is laid under the hinge. null when the hinge is outside the box or leaves a side too narrow
 * (less than a fifth of the box), so the usual layout applies.
 */
data class HingeSplit(val listEnd: Int, val paneStart: Int) {
    companion object {
        fun of(boxLeft: Int, boxWidth: Int, hinge: Hinge): HingeSplit? {
            if (boxWidth <= 0) return null
            val start = hinge.left - boxLeft
            val end = hinge.right - boxLeft
            val narrow = boxWidth / 5
            return if (end < start || start < narrow || boxWidth - end < narrow) null else HingeSplit(start, end)
        }

        /** The vertical hinge that parts the window, among Android's [features]. */
        fun hingeOf(features: List<FoldingFeature>): Hinge? = features
            .firstOrNull { it.isSeparating && it.orientation == FoldingFeature.Orientation.VERTICAL }
            ?.let { Hinge(it.bounds.left, it.bounds.right) }
    }
}

/**
 * GE-3: the hinge of the window, followed live (folding, unfolding, book posture) through Jetpack
 * WindowManager; null on a phone without one, flat open or when no activity draws the screen.
 */
@Composable
fun rememberHinge(): State<Hinge?> {
    val activity = LocalActivity.current ?: return remember { mutableStateOf(null) }
    val flow = remember(activity) {
        WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity)
            .map { info -> HingeSplit.hingeOf(info.displayFeatures.filterIsInstance<FoldingFeature>()) }
    }
    // followed while the app is on screen only: no WindowManager listener in the background
    return flow.collectAsStateWithLifecycle(initialValue = null)
}
