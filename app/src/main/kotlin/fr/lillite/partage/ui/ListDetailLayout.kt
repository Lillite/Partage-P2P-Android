package fr.lillite.partage.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import fr.lillite.partage.R
import fr.lillite.partage.i18n.appText

/** LF-9 / GE-2: from this width (Material « expanded » class) list and detail are side by side. */
internal const val WIDE_DP = WidthClass.EXPANDED_DP

/** The share of the width the list keeps, at least and at most, when the handle is dragged. */
internal const val SPLIT_MIN = 0.3f
internal const val SPLIT_MAX = 0.7f

/**
 * LF-9 / GE-2: the width a list screen really gets (a navigation rail takes its own) and the share
 * of it the list keeps. Measured on the screen itself, the window's width until then. The share is
 * kept on rotation; [wide] says whether the detail goes beside the list or covers it.
 */
@Stable
class ListDetailState internal constructor(
    private val density: Float,
    private val screenDp: Int,
    private val measured: MutableIntState,
    private val share: MutableFloatState,
    private val left: MutableIntState,
    private val hinge: State<Hinge?>,
    private val rtl: MutableState<Boolean>,
) {
    val widthDp: Int get() = if (measured.intValue > 0) (measured.intValue / density).toInt() else screenDp

    /** GE-3: the list ends before a foldable's hinge and the detail starts after it; null without one. */
    val atHinge: HingeSplit? get() = hinge.value?.let { HingeSplit.of(left.intValue, measured.intValue, it) }

    /** Side by side on a wide screen, and on each half of a foldable held as a book (GE-3). */
    val wide: Boolean get() = WidthClass.listDetail(widthDp) || atHinge != null

    /** The share of the width the list keeps (0.5 at first). */
    val split: Float get() = share.floatValue

    /**
     * The hinge is in the window's pixels, left to right; the pane sits at the end of the line:
     * on the right, or on the left in a right-to-left layout, where both sides swap.
     */
    val paneWidth: Dp get() = atHinge?.let { ((if (rtl.value) it.listEnd else measured.intValue - it.paneStart) / density).dp } ?: (widthDp * (1 - split)).dp

    /** The room the list leaves at its end: the pane, or the pane and the hinge on a foldable. */
    val listEndPadding: Dp get() = atHinge?.let { ((if (rtl.value) it.paneStart else measured.intValue - it.listEnd) / density).dp } ?: paneWidth

    internal fun measure(px: Int) { measured.intValue = px }

    internal fun place(leftPx: Int, rightToLeft: Boolean) {
        left.intValue = leftPx
        rtl.value = rightToLeft
    }

    /** The handle moved by [px] pixels (to the right: the list grows). */
    fun drag(px: Float) { share.floatValue = splitAfter(share.floatValue, px / density, widthDp) }

    /** AC-3: the same move without a drag, a tenth of the width at a time (TalkBack, Switch Access); true: done. */
    fun nudge(towardsDetail: Boolean): Boolean {
        share.floatValue = (share.floatValue + if (towardsDetail) -STEP else STEP).coerceIn(SPLIT_MIN, SPLIT_MAX)
        return true
    }

    companion object {
        private const val STEP = 0.1f

        /** The share after a move of [dp] on a screen [widthDp] wide, within [SPLIT_MIN] and [SPLIT_MAX]. */
        fun splitAfter(split: Float, dp: Float, widthDp: Int): Float =
            if (widthDp <= 0) split else (split + dp / widthDp).coerceIn(SPLIT_MIN, SPLIT_MAX)
    }
}

@Composable
fun rememberListDetail(): ListDetailState {
    val density = LocalDensity.current.density
    // the window's width until the screen is measured (a split screen or a free window counts)
    val screen = (LocalWindowInfo.current.containerSize.width / density).toInt()
    // kept across a change of window size: onSizeChanged gives the new width at the next layout
    val measured = remember { mutableIntStateOf(0) }
    val share = rememberSaveable { mutableFloatStateOf(0.5f) }
    val left = remember { mutableIntStateOf(0) }
    val rtl = remember { mutableStateOf(false) }
    val hinge = rememberHinge()
    return remember(density, screen, hinge) { ListDetailState(density, screen, measured, share, left, hinge, rtl) }
}

/**
 * LF-9 / GE-2: a list and the detail of its open item. On a wide screen ([ListDetailState.wide]) the
 * detail ([pane], when [paneOpen]) sits on the right, a handle between both moves the border, and
 * the back gesture closes the detail first ([onClosePane]); elsewhere only the list is drawn, and
 * the screen shows its detail as before, over the list. [list] (the trailing lambda) fills the
 * place left to it, so a button aligned at its bottom end stays beside the list.
 */
@Composable
fun ListDetailLayout(
    state: ListDetailState,
    paneOpen: Boolean,
    onClosePane: () -> Unit,
    modifier: Modifier = Modifier,
    listTag: String? = null,
    pane: @Composable () -> Unit,
    list: @Composable BoxScope.() -> Unit,
) {
    val side = paneOpen && state.wide
    // in the app's language (lot L3), as every text of the screens
    val sepLabel = appText(R.string.lf_separation)
    val widerList = appText(R.string.ac_elargir_liste)
    val widerDetail = appText(R.string.ac_elargir_detail)
    val drag = rememberDraggableState { state.drag(it) }
    val rightToLeft = LocalLayoutDirection.current == LayoutDirection.Rtl
    Box(
        modifier.fillMaxSize().onSizeChanged { state.measure(it.width) }
            // in the window's pixels, as the hinge; a full-screen dialog (the messaging) has the same origin
            .onGloballyPositioned { state.place(it.positionInWindow().x.toInt(), rightToLeft) },
    ) {
        val listBox = Modifier.fillMaxSize().padding(end = if (side) state.listEndPadding else 0.dp)
        Box(if (listTag != null) listBox.testTag(listTag) else listBox, content = list)
        if (side) {
            BackHandler(onBack = onClosePane)
            Surface(
                Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(state.paneWidth).testTag("detail-cote"),
                tonalElevation = 1.dp,
            ) { pane() }
            // the handle between list and detail, dragged sideways, drawn over both edges; on a
            // foldable held as a book the hinge is the border, nothing to drag (GE-3)
            if (state.atHinge == null) Box(
                Modifier.align(Alignment.CenterEnd).padding(end = state.paneWidth - 8.dp).width(16.dp).fillMaxHeight()
                    .draggable(drag, Orientation.Horizontal)
                    .testTag("separation")
                    .semantics {
                        contentDescription = sepLabel
                        customActions = listOf(
                            CustomAccessibilityAction(widerList) { state.nudge(towardsDetail = false) },
                            CustomAccessibilityAction(widerDetail) { state.nudge(towardsDetail = true) },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) { Box(Modifier.width(4.dp).height(48.dp).background(MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(2.dp))) }
        }
    }
}
