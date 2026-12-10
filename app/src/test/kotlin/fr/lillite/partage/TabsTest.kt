package fr.lillite.partage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The bottom bar and the « Plus » pages (cahier BB) built from the saved order: one test per line. */
class TabsTest {
    @Test fun bb1PlusBadgeAddsUpTheBadgesOfItsPages() {
        val badges = mapOf("emule" to 3, "torrents" to 2, "settings" to 1)
        // default bar: eMule and Torrents are in the bar, only Réglages is behind « Plus »
        assertEquals(1, Tabs.moreBadge(Tabs.ALL, { badges[it] ?: 0 }))
        // eMule moved behind « Plus »: its unread messages show on « Plus »
        val order = listOf("home", "search", "feed", "torrents", "settings", "emule")
        assertEquals(3, Tabs.moreBadge(order, { badges[it] ?: 0 }))
    }

    @Test fun bb2EveryPageOutsideTheBarIsBehindPlusAndNewPagesLandThere() {
        assertEquals(listOf("settings", "files", "transfers"), Tabs.more(Tabs.ALL))
        // an order saved before « Mes fichiers » and « Transferts » existed still lists them, behind « Plus »
        val saved = listOf("home", "search", "feed", "torrents", "emule", "settings")
        assertEquals(listOf("settings", "files", "transfers"), Tabs.more(saved))
        assertEquals(Tabs.ALL.toSet(), (Tabs.bar(saved) + Tabs.more(saved)).toSet())
    }

    @Test fun bb3MovingAPageChangesTheBar() {
        val moved = Tabs.move(Tabs.ALL, Tabs.ALL.indexOf("settings"), 0)
        assertEquals(listOf("settings", "home", "search", "feed", "torrents"), Tabs.bar(moved))
        assertEquals(listOf("emule", "files", "transfers"), Tabs.more(moved))
        // a move outside the list (first page « up », last page « down ») changes nothing
        assertEquals(Tabs.ALL, Tabs.move(Tabs.ALL, 0, -1))
        assertEquals(Tabs.ALL, Tabs.move(Tabs.ALL, Tabs.ALL.size - 1, Tabs.ALL.size))
    }

    @Test fun bb4TheBarAlwaysHoldsFivePages() {
        listOf(emptyList(), listOf("feed"), listOf("gone", "unknown"), Tabs.ALL, Tabs.ALL.reversed()).forEach {
            assertEquals(Tabs.BAR, Tabs.bar(it).size)
            assertEquals(Tabs.ALL.size, Tabs.order(it).size)
        }
    }

    @Test fun bb4DefaultBarAndRestoringIt() {
        assertEquals(listOf("home", "search", "feed", "torrents", "emule"), Tabs.bar(Tabs.ALL))
        // the old default order, never changed, becomes the new default
        assertEquals(Tabs.ALL, Tabs.migrate(listOf("home", "search", "torrents", "emule", "settings")))
    }

    @Test fun bb4AnOrderSavedBeforeTheFeedIsKeptTheFeedTakingTheSettingsPlace() {
        val old = Tabs.migrate(listOf("emule", "settings", "search", "home", "torrents"))
        assertEquals(listOf("emule", "feed", "search", "home", "torrents"), Tabs.bar(old))
        assertEquals(listOf("settings", "files", "transfers"), Tabs.more(old))
        // once migrated, an order the user saves is shown as saved, even without the Flux page in the bar
        val mine = listOf("settings", "home", "search", "torrents", "emule")
        assertEquals(mine, Tabs.bar(mine))
        assertEquals(listOf("feed", "files", "transfers"), Tabs.more(mine))
    }

    @Test fun bb4TheSettingsMoveTheOrderOnceOnly() {
        val saved = UserSettings(tabOrder = listOf("emule", "settings", "search", "home", "torrents"))
        val once = migrate(saved)
        assertEquals(1, once.barVersion)
        assertEquals(listOf("emule", "feed", "search", "home", "torrents"), Tabs.bar(once.tabOrder))
        // the user then puts Réglages back in the bar: a later launch keeps it
        val mine = once.copy(tabOrder = listOf("settings", "home", "search", "torrents", "emule"))
        assertEquals(mine, migrate(mine))
    }

    @Test fun bb5EveryPageHasItsOwnIdForTheKeptState() {
        // KeptPages keeps one state per page id: ids must be distinct, labels too
        assertEquals(Tabs.ALL.size, Tabs.ALL.toSet().size)
        assertEquals(Tabs.ALL.size, Tabs.ALL.map(Tabs::label).toSet().size)
    }

    @Test fun bb6TheOpeningPageCanBeAnyPage() {
        // the « Onglet d'ouverture » choice lists Tabs.order: bar and « Plus » pages alike
        assertTrue(Tabs.order(Tabs.ALL).containsAll(Tabs.more(Tabs.ALL)))
    }

    @Test fun bb7WideScreensUseTheRail() {
        assertFalse(Tabs.useRail(411))
        assertTrue(Tabs.useRail(600))
        assertTrue(Tabs.useRail(840))
    }

    @Test fun aChosenOrderIsKeptAndUnknownPagesDropped() {
        val mine = listOf("settings", "feed", "gone", "home", "search", "emule", "torrents")
        assertEquals(listOf("settings", "feed", "home", "search", "emule"), Tabs.bar(mine))
        assertEquals(listOf("torrents", "files", "transfers"), Tabs.more(mine))
    }
}
