package fr.lillite.partage.nav

import fr.lillite.partage.EmuleSettings
import fr.lillite.partage.EmuleSettingsCatalog
import fr.lillite.partage.UserSettings
import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.bittorrent.BtSettingsCatalog
import fr.lillite.partage.bittorrent.SettingItem
import fr.lillite.partage.find.AppFind
import fr.lillite.partage.freshSettings
import fr.lillite.partage.migrate
import fr.lillite.partage.nav.SettingLevels.Level
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Lot 5 of the cahier OA (NiveauxTest): each setting has a level, Essentiel or Avancé (OA-40), the
 * global choice with « Tous » for the phones that had the app before (OA-41), the advanced lines
 * folded with a changed one always shown (OA-42), and the search that still finds them (OA-43).
 */
class SettingLevelsTest {
    private val main = File("src/main/kotlin/fr/lillite/partage")
    private fun src(name: String) = File(main, name).readText()

    private val bt = BtSettings.preset(BtSettings().profile)
    private val base = BtSettings.preset(bt.profile)

    @Test fun oa40EverySettingHasALevel() {
        val keys = BtSettingsCatalog.items.map { it.key }.toSet()
        // every essential key is a real setting of the catalogue; every other one is advanced
        assertTrue((SettingLevels.BT_ESSENTIAL - keys).toString(), keys.containsAll(SettingLevels.BT_ESSENTIAL))
        assertTrue(SettingLevels.BT_ESSENTIAL.size in 20..35)
        BtSettingsCatalog.items.forEach { i -> assertEquals(i.key, if (i.key in SettingLevels.BT_ESSENTIAL) Level.ESSENTIAL else Level.ADVANCED, SettingLevels.bt(i)) }
        // every section but « Avancé » keeps at least one essential setting
        SettingItem.Section.entries.filter { it != SettingItem.Section.ADVANCED }.forEach { s ->
            assertTrue(s.name, BtSettingsCatalog.items.any { it.section == s && SettingLevels.bt(it) == Level.ESSENTIAL })
        }
        // eMule: the essential level is its simple mode, each key a setting of its catalogue shown there
        val simple = src("ui/EmuleSettingsScreen.kt").substringAfter("private fun SimpleEmuleSettings(").substringBefore("\n}\n")
        SettingLevels.EMULE_ESSENTIAL.forEach { k ->
            assertTrue(k, EmuleSettingsCatalog.entry(k) != null)
            if (k !in setOf("profile", "profileAuto", "expert")) assertTrue(k, simple.contains("e.$k"))
        }
        // the lines left to the expert mode, counted once per line (several settings can share one)
        val lines = EmuleSettingsCatalog.entries.filter { it.kind != EmuleSettingsCatalog.Kind.INTERNAL }.map { it.screen }.toSet().size
        assertTrue(SettingLevels.emuleFolded() in 50 until lines)
    }

    @Test fun oa41TousForThePhonesThatHadTheAppEssentielsForANewOne() {
        // a file saved before the levels: every setting stays in sight
        val before = migrate(UserSettings())
        assertTrue(before.allSettings)
        assertEquals(1, before.levelsVersion)
        // a new installation: the essential settings
        val fresh = migrate(freshSettings())
        assertFalse(fresh.allSettings)
        // done once: a later choice stays
        assertEquals(fresh, migrate(fresh))
        val chosen = before.copy(allSettings = false)
        assertEquals(chosen, migrate(chosen))
        // a new installation is the reference of « Ce que j'ai changé »; the version is the app's own state
        // (a stored file that cannot be read is not a new installation)
        assertTrue(src("Prefs.kt").contains("val settings = migrate(saved ?: if (raw != null) UserSettings() else freshSettings())"))
        val center = src("automation/AutomationCenter.kt")
        assertTrue(center.contains("migrate(fr.lillite.partage.freshSettings())") && center.contains("|levelsVersion|"))
        // the choice itself is how the pages look: never listed as « changed by me »
        assertTrue(center.contains("base.copy(allSettings = current.allSettings)"))
        assertTrue(src("diag/ReportContext.kt").contains("diff(fr.lillite.partage.freshSettings(), app.prefs.settings.value)"))
        // one choice in Apparence for every page, eMule's simple mode follows
        assertTrue(src("ui/AppearanceScreen.kt").contains("{ v -> vm.setAllSettings(v) }"))
        assertTrue(src("MainViewModel.kt").contains("it.copy(allSettings = all, emule = it.emule.copy(expert = all))"))
    }

    @Test fun oa42AdvancedLinesFoldedAChangedOneAlwaysShown() {
        val connection = BtSettingsCatalog.items.filter { it.section == SettingItem.Section.CONNECTION }
        val essential = connection.filter { SettingLevels.bt(it) == Level.ESSENTIAL }
        // « Essentiels »: the essential lines, the others counted under one line
        val folded = SettingLevels.section(connection, bt, base, all = false, unfolded = false)
        assertEquals(essential.map { it.key }, folded.items.map { it.key })
        assertEquals(connection.size - essential.size, folded.folded)
        // unfolded on the spot, or « Tous »: everything, in the catalogue order
        assertEquals(connection, SettingLevels.section(connection, bt, base, all = false, unfolded = true).items)
        assertEquals(connection, SettingLevels.section(connection, bt, base, all = true, unfolded = false).items)
        // an advanced setting changed from the profile's value stays in sight, marked
        val smooth = connection.first { it.key == "multipleConnectionsPerIp" } as SettingItem.Bool
        val changed = smooth.set(bt, !smooth.get(bt))
        val shown = SettingLevels.section(connection, changed, base, all = false, unfolded = false)
        assertTrue(shown.items.contains(smooth))
        assertEquals(folded.folded - 1, shown.folded)
        assertTrue(SettingLevels.changedAdvanced(smooth, changed, base))
        assertFalse(SettingLevels.changedAdvanced(smooth, bt, base))
        // and « Revenir au défaut » takes it back
        assertTrue(smooth.isDefault(smooth.reset(changed, base), base))
    }

    @Test fun oa42EmuleChangedAdvancedSettingsAndBackToDefault() {
        val rec = EmuleSettings()
        assertTrue(SettingLevels.emuleChanged(rec, rec).isEmpty())
        val mine = rec.copy(halfOpen = rec.halfOpen + 7)
        assertEquals(listOf("halfOpen"), SettingLevels.emuleChanged(mine, rec).map { it.key })
        // an essential one is on the simple page already: not listed twice
        assertTrue(SettingLevels.emuleChanged(mine.copy(maxSourcesPerFile = 77), rec).none { it.key == "maxSourcesPerFile" })
        val back = EmuleSettingsCatalog.revert("halfOpen", mine, rec)
        assertEquals(rec.halfOpen, back.halfOpen)
        // only that setting goes back
        assertEquals(55, EmuleSettingsCatalog.revert("halfOpen", mine.copy(maxSourcesPerFile = 55), rec).maxSourcesPerFile)
    }

    @Test fun oa43TheSearchFindsTheAdvancedSettingsAndOpensThemUnfolded() {
        // every setting of the catalogue is in the search, whatever its level
        assertEquals(BtSettingsCatalog.items.size, AppFind.btSettings().size)
        // a BitTorrent setting opens the BitTorrent settings filtered by its title (every level)
        assertTrue(src("ui/UniversalSearch.kt").contains("vm.openNetworkPage(Tabs.TORRENTS, \"Réglages\", null, e.title)"))
        // eMule: a setting asked by the search unfolds the page
        val emule = src("ui/EmuleSettingsScreen.kt")
        assertTrue(emule.contains("val asked = target?.let { it.page == \"emule\" && FindMark.fresh(it) } == true"))
        assertTrue(emule.contains("LaunchedEffect(asked) { if (asked) unfolded = true }") && emule.contains("val full = e.expert || unfolded"))
        // BitTorrent sections fold only in « Essentiels »
        val screen = src("ui/SettingsScreen.kt")
        assertTrue(screen.contains("SettingLevels.section(list, bt, base, all.allSettings, unfolded)"))
        assertTrue(screen.contains("if (!all.allSettings) item(key = \"levels\") { FoldLine(shown.folded, unfolded) { unfolded = !unfolded } }"))
        // once unfolded, folding again is at the top too; the « modifié » mark only in « Essentiels »
        assertTrue(screen.contains("""item(key = "levels-top") { FoldLine(0, unfolded = true, tag = "niveaux-replier-haut") { unfolded = false } }"""))
        assertTrue(screen.contains("if (!levels.allSettings && !showSection && fr.lillite.partage.nav.SettingLevels.changedAdvanced(item, bt, base))"))
        // eMule's marks of the settings that differ from the recommended value follow the unfolded list
        assertTrue(emule.contains("EmuleHelp(e, recommended, full)"))
    }
}
