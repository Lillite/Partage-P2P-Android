package fr.lillite.partage.core.find

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Cahier OA, lot 7: pins (OA-70) and recent pages and settings (OA-71). */
class FindPinsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun e(id: String, kind: FindKind = FindKind.PAGE, title: String = id) = FindEntry(id, kind, title, listOf("Réglages", "Lieu"))

    @Test fun oa70PinsOrderedMovedAndKept() {
        var l = emptyList<FindEntry>()
        l = FindPins.toggle(l, e("route:a"))
        l = FindPins.toggle(l, e("route:b"))
        l = FindPins.toggle(l, e("set:app::Port", FindKind.SETTING, "Port"))
        assertEquals(listOf("route:a", "route:b", "set:app::Port"), l.map { it.id })
        // the order chosen: one up, one down, never out of the list
        assertEquals(listOf("route:a", "set:app::Port", "route:b"), FindPins.move(l, "set:app::Port", -1).map { it.id })
        assertEquals(listOf("route:b", "route:a", "set:app::Port"), FindPins.move(l, "route:a", 1).map { it.id })
        assertEquals(l, FindPins.move(l, "route:a", -1))
        assertEquals(l, FindPins.move(l, "absent", 1))
        // a second tap unpins
        assertEquals(listOf("route:a", "set:app::Port"), FindPins.toggle(l, e("route:b")).map { it.id })
        // only pages, tools, networks and settings
        assertTrue(FindKind.TRANSFER !in FindPins.PINNABLE && FindKind.SETTING in FindPins.PINNABLE)
    }

    @Test fun oa71RecentFirstNoCopyAtMostEight() {
        var l = emptyList<FindEntry>()
        (1..10).forEach { l = FindPins.pushFront(l, e("route:$it"), FindPins.RECENT_MAX) }
        assertEquals((10 downTo 3).map { "route:$it" }, l.map { it.id })
        l = FindPins.pushFront(l, e("route:5"), FindPins.RECENT_MAX)
        assertEquals("route:5", l.first().id)
        assertEquals(8, l.size)
        assertEquals(1, l.count { it.id == "route:5" })
    }

    @Test fun oa71FollowsTheRegisterAndSurvivesTheFile() {
        // a page that moved is shown at its new place
        val moved = FindPins.current(listOf(e("route:create"))) { FindEntry(it, FindKind.TOOL, "Créer un torrent", listOf("BitTorrent", "Outils")) }
        assertEquals(listOf("BitTorrent", "Outils"), moved.single().path)
        assertEquals(FindKind.TOOL, moved.single().kind)
        // one line per entry, read back as written; a damaged line or a kind no longer pinnable is left out
        val x = e("set:app:Section:Titre\tavec tabulation", FindKind.SETTING, "Titre\navec retour")
        val back = FindPins.decode(FindPins.encode(x))!!
        assertEquals("Titre avec retour", back.title)
        assertNull(FindPins.decode("seulement un champ"))
        assertNull(FindPins.decode(listOf("tr:1", "TRANSFER", "Film", "BitTorrent").joinToString("\t")))
        val f = tmp.newFile("epingles.txt")
        val list = FindEntryList(f, FindPins.PIN_MAX)
        list.toggle(e("route:a"))
        list.toggle(e("route:b"))
        list.move("route:b", -1)
        assertEquals(listOf("route:b", "route:a"), FindEntryList(f, FindPins.PIN_MAX).items.value.map { it.id })
        list.clear()
        assertTrue(FindEntryList(f, FindPins.PIN_MAX).items.value.isEmpty())
    }
}
