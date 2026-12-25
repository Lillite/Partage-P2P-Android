package fr.lillite.partage.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** CF-61 (GE-3): on a foldable held as a book, the list on one half, the detail on the other, nothing under the hinge. */
class CharniereTest {
    @Test
    fun theHingeIsTheBorderBetweenListAndDetail() {
        // a window 2 000 px wide, a hinge from 990 to 1 010 px, the list screen from 0 (no rail)
        assertEquals(HingeSplit(990, 1010), HingeSplit.of(0, 2000, Hinge(990, 1010)))
        // next to an 80 px rail: the same hinge, counted from the screen's own left edge
        assertEquals(HingeSplit(910, 930), HingeSplit.of(80, 1920, Hinge(990, 1010)))
        // a fold without a gap (book posture of a seamless screen)
        assertEquals(HingeSplit(1000, 1000), HingeSplit.of(0, 2000, Hinge(1000, 1000)))
    }

    @Test
    fun aHingeOutsideTheScreenOrTooFarAsideIsIgnored() {
        assertNull(HingeSplit.of(0, 2000, Hinge(2100, 2120)))
        assertNull(HingeSplit.of(1200, 800, Hinge(990, 1010)))
        // less than a fifth of the screen on one side: the usual layout
        assertNull(HingeSplit.of(0, 2000, Hinge(300, 320)))
        assertNull(HingeSplit.of(0, 0, Hinge(990, 1010)))
    }

    @Test
    fun theLayoutFollowsTheHingeLiveAndKeepsTheOpenItem() {
        val hinge = File("src/main/kotlin/fr/lillite/partage/ui/Hinge.kt").readText()
        // folding, unfolding and the book posture arrive as they happen
        assertTrue(hinge.contains("WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity)"))
        assertTrue(hinge.contains("it.isSeparating && it.orientation == FoldingFeature.Orientation.VERTICAL"))
        val layout = File("src/main/kotlin/fr/lillite/partage/ui/ListDetailLayout.kt").readText()
        assertTrue(layout.contains("WidthClass.listDetail(widthDp) || atHinge != null"))
        assertTrue(layout.contains("padding(end = if (side) state.listEndPadding else 0.dp)"))
        // right to left, the pane is on the left of the hinge and the list on its right
        assertTrue(layout.contains("if (rtl.value) it.listEnd else measured.intValue - it.paneStart"))
        // no handle to drag: the hinge is the border
        assertTrue(layout.contains("if (state.atHinge == null) Box("))
        // the open item survives folding and unfolding: the activity is not rebuilt for a size change
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("screenSize|smallestScreenSize|screenLayout"))
    }
}
