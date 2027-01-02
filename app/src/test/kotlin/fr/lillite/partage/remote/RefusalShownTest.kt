package fr.lillite.partage.remote

import org.junit.Assert.assertEquals
import org.junit.Test

/** Un refus venu d'une action ou de la surveillance en arrière-plan se voit sur la page, avec son bouton. */
class RefusalShownTest {
    @Test fun aRefusalIsShownOnTheClientConcernedOnly() {
        val v = RemoteModel.View(id = "1", loading = true)
        assertEquals(v.copy(error = "refusé", refused = true, loading = false), v.refusedBy("1", "refusé"))
        assertEquals(v, v.refusedBy("2", "refusé"))
        assertEquals(v, v.refusedBy("1", null))
    }
}
