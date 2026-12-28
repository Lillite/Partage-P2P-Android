package fr.lillite.partage.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Lot L4 (AC-2, AC-3, AC-4, AC-6): what TalkBack reads, checked in the sources (the emulator tests
 * stay in French and do not run TalkBack).
 */
class TalkBackTest {
    private fun source(name: String) = File("src/main/kotlin/fr/lillite/partage/ui/$name.kt").readText()

    private fun function(src: String, name: String): String {
        val start = Regex("""(private|internal) fun $name\(""").find(src)?.range?.first ?: -1
        assertTrue(name, start >= 0)
        val next = src.indexOf("\n@Composable", start + 1).takeIf { it > 0 } ?: src.length
        return src.substring(start, next)
    }

    /** AC-6: the section titles are marked as titles, so that TalkBack can jump from one to the next. */
    @Test fun sectionTitlesAreHeadings() {
        val titles = listOf(
            "AppearanceScreen" to "Heading", "EmuleSettingsScreen" to "Heading", "FileBrowser" to "Section", "EmuleKadTab" to "Section",
            "BtStatsTab" to "Title", "Messaging" to "Title", "ProtectionScreen" to "Title", "IndexScreen" to "Heading", "EmuleClientsTab" to "SectionTitle",
        )
        for ((file, name) in titles) assertTrue("$file.$name", "heading()" in function(source(file), name))
    }

    /** AC-4: a setting's row is one switch (or check box) for TalkBack: its texts and its state are read together, one tap toggles it. */
    @Test fun switchRowsAreReadAsOneSwitch() {
        val rows = listOf(
            "AppearanceScreen" to "Toggle", "EmuleDirectory" to "Toggle", "FilesScreens" to "Line", "ProtectionScreen" to "ProtToggle", "UpdateScreen" to "Line",
            "WebUiParts" to "WToggle", "AddTorrentScreen" to "Option", "EmuleClientsTab" to "DialogSwitch",
        )
        for ((file, name) in rows) {
            val f = function(source(file), name)
            assertTrue("$file.$name", "toggleable(value, role = Role.Switch" in f && "Switch(value, null)" in f)
        }
        val emule = function(source("EmuleSettingsScreen"), "Switch2")
        // the long press still opens the help
        assertTrue("role = Role.Switch" in emule && "onLongClick = help.open" in emule && "ToggleableState(value)" in emule && "Switch(value, null)" in emule)
        val step = function(source("Onboarding"), "StepSwitch")
        assertTrue("toggleable(on, role = Role.Switch" in step && "Switch(on, null)" in step)
        val detail = function(source("TorrentDetailExtras"), "SwitchLine")
        assertTrue("toggleable(shown, enabled = enabled, role = Role.Switch" in detail && "Switch(shown, null, enabled = enabled)" in detail)
        val hub = source("DiagnosticHub")
        // JD-33: locked while a file is made, the row still reads as one control
        assertTrue("Checkbox(p in s.parts, null, enabled = !preparing)" in hub && "Switch(s.clean, null, enabled = !preparing)" in hub && "Switch(s.gzip, null, enabled = !preparing)" in hub)
        assertTrue("Checkbox(l.on, null)" in source("SearchSitesDialog"))
        val sharing = source("EmuleSharingTabs")
        for (v in listOf("power", "release", "friendsOnly")) assertTrue(v, "Switch($v, null)" in sharing && "toggleable($v, role = Role.Switch" in sharing)
        val check = function(source("ToolsScreens"), "Check")
        assertTrue("toggleable(value, role = Role.Checkbox" in check && "Checkbox(value, null)" in check)
        assertFalse(""""activé"""" in source("OrganizeParts"))
    }

    /** AC-2, AC-3: the rows of the transfer and Feed lists say what a tap does and offer their actions without a long press. */
    @Test fun listRowsOfferTheirActions() {
        val torrents = source("TorrentsScreen")
        assertTrue("onLongClickLabel" in torrents && ".rowActions(" in torrents && "vm.bt.pause(t.id)" in torrents.substringAfter(".rowActions("))
        val emule = source("EmuleDownloads")
        assertTrue("onLongClickLabel" in emule && "vm.ed2kPause(listOf(d.id))" in emule.substringAfter(".rowActions("))
        val feed = function(source("FeedScreen"), "ItemRow")
        assertTrue("onLongClickLabel" in feed && ".rowActions(" in feed)
        assertTrue("CustomAccessibilityAction(label)" in source("Accessibility"))
    }
}
