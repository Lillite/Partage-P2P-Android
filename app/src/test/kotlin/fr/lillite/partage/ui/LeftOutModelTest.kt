package fr.lillite.partage.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LeftOutModelTest {
    private val many = (1..50_000).map { "/storage/emulated/0/Dossier/fichier-$it.jpg" }.toSet()

    @Test
    fun aShortListGoesWithThePage() {
        val files = setOf("/a", "/b")
        assertEquals(files, LeftOutModel().restored(LeftOutModel().saved(files)))
    }

    @Test
    fun aVeryLongListStaysInTheApp() {
        val model = LeftOutModel()
        val saved = model.saved(many)
        assertTrue(saved.sumOf { it.length } < 100)
        assertEquals(many, model.restored(saved))
    }

    /** Never an empty list: the files left out would be shared. */
    @Test
    fun aListLostWithTheAppIsSaid() {
        assertEquals(setOf(LeftOutModel.LOST), LeftOutModel().restored(LeftOutModel().saved(many)))
    }
}
