package fr.lillite.partage.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

/** A save that fails is told to the user and never closes the app. */
class SavingTest {
    @Test fun aSaveThatFailsIsToldAndNotThrown() = runBlocking {
        val told = ArrayList<String?>()
        assertNull(attempt<Unit>({ told += it.message }) { throw IOException("No space left on device") })
        assertEquals(listOf<String?>("No space left on device"), told)
    }

    @Test fun aSaveThatWorksGivesItsResultAndSaysNothing() = runBlocking {
        val told = ArrayList<String?>()
        assertEquals("cle", attempt({ told += it.message }) { "cle" })
        assertEquals(emptyList<String?>(), told)
    }

    @Test fun aClosedScreenIsNotAFailure() {
        val told = ArrayList<String?>()
        assertThrows(CancellationException::class.java) {
            runBlocking { attempt<Unit>({ told += it.message }) { throw CancellationException("closed") } }
        }
        assertEquals(emptyList<String?>(), told)
    }
}
