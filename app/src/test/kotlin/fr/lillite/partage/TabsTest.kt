package fr.lillite.partage

import org.junit.Assert.assertEquals
import org.junit.Test

/** The bottom bar and the « Plus » pages (cahier BB) built from the saved order. */
class TabsTest {
    @Test fun defaultBar() {
        assertEquals(listOf("home", "search", "feed", "torrents", "emule"), Tabs.bar(Tabs.ALL))
        assertEquals(listOf("settings", "files", "transfers"), Tabs.more(Tabs.ALL))
    }

    @Test fun orderSavedBeforeTheFeedKeepsItsOrderAndFeedTakesTheSettingsPlace() {
        val old = listOf("emule", "settings", "search", "home", "torrents")
        assertEquals(listOf("emule", "feed", "search", "home", "torrents"), Tabs.bar(old))
        assertEquals(listOf("settings", "files", "transfers"), Tabs.more(old))
    }

    @Test fun oldDefaultOrderBecomesTheNewDefault() {
        assertEquals(Tabs.ALL, Tabs.order(listOf("home", "search", "torrents", "emule", "settings")))
    }

    @Test fun aChosenOrderIsKeptAndUnknownPagesDropped() {
        val mine = listOf("settings", "feed", "gone", "home", "search", "emule", "torrents")
        assertEquals(listOf("settings", "feed", "home", "search", "emule"), Tabs.bar(mine))
        assertEquals(listOf("torrents", "files", "transfers"), Tabs.more(mine))
    }

    @Test fun newPagesLandBehindPlus() {
        assertEquals(Tabs.ALL, Tabs.order(emptyList()))
        assertEquals(Tabs.BAR, Tabs.bar(listOf("feed")).size)
    }
}
