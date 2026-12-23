package fr.lillite.partage.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** GE-1, GE-2 (lot L): the width classes, and the Torrents tab's list and detail side by side on a wide screen. */
class WidthClassTest {
    @Test fun phoneInPortraitIsUnchangedAndATabletShowsBoth() {
        assertFalse(WidthClass.listDetail(411)) // phone in portrait
        assertFalse(WidthClass.listDetail(WidthClass.EXPANDED_DP - 1))
        assertTrue(WidthClass.listDetail(WidthClass.EXPANDED_DP)) // expanded class
        assertTrue(WidthClass.listDetail(1280)) // 10-inch tablet in landscape
    }

    @Test fun theTorrentsTabPutsTheDetailBesideTheList() {
        val screen = File("src/main/kotlin/fr/lillite/partage/ui/TorrentsScreen.kt").readText()
        assertTrue("listDetailWide()" in screen && "inline = true" in screen && "actionsFor?.takeIf { !wide }" in screen && "rememberSaveable { mutableStateOf<String?>(null) }" in screen && "key(t.id)" in screen)
        val detail = File("src/main/kotlin/fr/lillite/partage/ui/TorrentDetailScreen.kt").readText()
        // the full-screen window stays for phones, the back gesture closes the side detail
        assertTrue("inline: Boolean = false" in detail && "BackHandler(onBack = onClose)" in detail && "DialogProperties(usePlatformDefaultWidth = false)" in detail)
    }
}
