package fr.lillite.partage.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * GE-1, GE-2 (lot L) with LF-9 (lot 5a BitTorrent): the width classes, the shared list and detail
 * layout with its draggable handle, and the four screens that use it on a wide screen.
 */
class WidthClassTest {
    private fun ui(name: String) = File("src/main/kotlin/fr/lillite/partage/ui/$name").readText()

    @Test fun phoneInPortraitIsUnchangedAndATabletShowsBoth() {
        assertFalse(WidthClass.listDetail(411)) // phone in portrait
        assertFalse(WidthClass.listDetail(WidthClass.EXPANDED_DP - 1))
        assertTrue(WidthClass.listDetail(WidthClass.EXPANDED_DP)) // expanded class
        assertTrue(WidthClass.listDetail(1280)) // 10-inch tablet in landscape
        assertEquals(WIDE_DP, WidthClass.EXPANDED_DP)
    }

    @Test fun theHandleMovesTheBorderWithinItsLimits() {
        assertEquals(0.6f, ListDetailState.splitAfter(0.5f, 100f, 1000), 1e-4f) // dragged right: the list grows
        assertEquals(0.4f, ListDetailState.splitAfter(0.5f, -100f, 1000), 1e-4f)
        assertEquals(SPLIT_MAX, ListDetailState.splitAfter(0.5f, 900f, 1000), 0f)
        assertEquals(SPLIT_MIN, ListDetailState.splitAfter(0.5f, -900f, 1000), 0f)
        assertEquals(0.5f, ListDetailState.splitAfter(0.5f, 100f, 0), 0f) // not measured yet: unchanged
    }

    @Test fun theLayoutClosesWithBackAndSpeaksToTalkBack() {
        val layout = ui("ListDetailLayout.kt")
        // measured on the screen itself, the back gesture closes the side detail first
        assertTrue("onSizeChanged { state.measure(it.width) }" in layout && "BackHandler(onBack = onClosePane)" in layout)
        // the tags of the LF-9 emulator test, and the handle's two actions without a drag (AC-3)
        listOf("\"detail-cote\"", "\"separation\"", "R.string.lf_separation", "R.string.ac_elargir_liste", "R.string.ac_elargir_detail", "rememberSaveable { mutableFloatStateOf(0.5f) }").forEach { assertTrue(it, it in layout) }
    }

    @Test fun theTorrentsTabPutsTheDetailBesideTheList() {
        val screen = ui("TorrentsScreen.kt")
        // one open torrent, kept by id across a rotation or a fold: beside the list when wide, full screen otherwise
        assertTrue("var openId by rememberSaveable { mutableStateOf<String?>(null) }" in screen && "rememberListDetail()" in screen)
        assertTrue("ListDetailLayout(" in screen && "listTag = \"liste-torrents\"" in screen && "TorrentDetailPane(vm, t.id" in screen)
        assertTrue("open?.takeIf { !wide }" in screen && "key(t.id)" in screen)
        val detail = ui("TorrentDetailScreen.kt")
        assertTrue("fun TorrentDetailPane(" in detail && "DialogProperties(usePlatformDefaultWidth = false)" in detail)
    }

    @Test fun theEmuleDownloadsPutTheDetailBesideTheList() {
        val screen = ui("EmuleDownloads.kt")
        assertTrue("rememberListDetail()" in screen && "ListDetailLayout(" in screen && "Ed2kDetailScreen(vm, id, inline = true)" in screen && "detail?.takeIf { !wide }" in screen)
        assertTrue("fun Ed2kDetailScreen(vm: MainViewModel, id: String, inline: Boolean = false, onClose: () -> Unit)" in screen)
        assertTrue("var detail by rememberSaveable" in screen)
        // a download removed from the selection bar beside its detail closes that detail
        assertTrue("all.none { it.id == detail }) detail = null" in screen)
    }

    @Test fun theMessagesShowTheConversationsAndTheOpenOneSideBySide() {
        val screen = ui("Messaging.kt")
        assertTrue("onSizeChanged { layout.measure(it.width) }" in screen && "if (layout.wide)" in screen && "paneOpen = true" in screen && "key(key) { ChatView(vm, key) }" in screen && "R.string.ge_messagerie_choisir" in screen)
        // the phone keeps its pages, the list remembered where it was left
        assertTrue("KeptPages(key, forget = { it.isNotEmpty() })" in screen)
    }

    @Test fun allTransfersPutTheDetailBesideTheList() {
        val screen = ui("FilesScreens.kt").substringAfter("fun AllTransfersScreen(").substringBefore("\nfun StartLaterDialog(")
        assertTrue("rememberListDetail()" in screen && "ListDetailLayout(" in screen && "open?.takeIf { !wide }" in screen && "Ed2kDetailScreen(vm, t.id, inline = true)" in screen && "TorrentDetailPane(" in screen)
        // kept by network and id across a rotation or a fold, closed when the transfer is gone
        assertTrue("var openKey by rememberSaveable { mutableStateOf<String?>(null) }" in screen && "open == null) openKey = null" in screen)
    }
}
