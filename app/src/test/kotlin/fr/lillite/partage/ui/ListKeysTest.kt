package fr.lillite.partage.ui

import androidx.compose.ui.input.key.Key
import fr.lillite.partage.ui.ListKeys.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** GE-6 (lot L): the keyboard shortcuts of the transfer lists. */
class ListKeysTest {
    @Test fun shortcutsWithAndWithoutASelection() {
        assertEquals(Action.SEARCH, ListKeys.action(Key.F, ctrl = true, selecting = false))
        assertEquals(Action.SELECT_ALL, ListKeys.action(Key.A, ctrl = true, selecting = false))
        assertEquals(Action.PAUSE_OR_RESUME, ListKeys.action(Key.Spacebar, ctrl = false, selecting = true))
        assertEquals(Action.DELETE, ListKeys.action(Key.Delete, ctrl = false, selecting = true))
        // laptops and Chromebooks often have Backspace only
        assertEquals(Action.DELETE, ListKeys.action(Key.Backspace, ctrl = false, selecting = true))
        assertEquals(Action.END_SELECTION, ListKeys.action(Key.Escape, ctrl = false, selecting = true))
        // nothing selected: Space, Delete and Escape do nothing (never a removal by surprise)
        for (k in listOf(Key.Spacebar, Key.Delete, Key.Backspace, Key.Escape)) assertNull(ListKeys.action(k, ctrl = false, selecting = false))
        // Ctrl with another key, or a plain letter: left to the app
        assertNull(ListKeys.action(Key.Spacebar, ctrl = true, selecting = true))
        assertNull(ListKeys.action(Key.F, ctrl = false, selecting = true))
    }

    @Test fun theTransferListsReadThem() {
        for (name in listOf("TorrentsScreen", "EmuleDownloads")) {
            val screen = File("src/main/kotlin/fr/lillite/partage/ui/$name.kt").readText()
            // onKeyEvent, not onPreviewKeyEvent: a search field being typed in keeps its Space and Delete
            assertTrue(name, "Modifier.onKeyEvent" in screen && "ListKeys.action(e.key, e.isCtrlPressed, selecting)" in screen && "onPreviewKeyEvent" !in screen)
        }
        assertTrue("focusTarget()" in File("src/main/kotlin/fr/lillite/partage/ui/ListKeys.kt").readText())
        assertTrue("focusRequester(searchFocus)" in File("src/main/kotlin/fr/lillite/partage/ui/TorrentsScreen.kt").readText())
    }
}
