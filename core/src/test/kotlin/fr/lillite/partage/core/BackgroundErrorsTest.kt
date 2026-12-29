package fr.lillite.partage.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** Une erreur imprévue d'une tâche de fond : au journal et aux rapports, sans arrêter l'appli. */
class BackgroundErrorsTest {
    private val before = Thread.getDefaultUncaughtExceptionHandler()
    private val died = CopyOnWriteArrayList<Throwable>()
    private val reports = CopyOnWriteArrayList<String>()

    init {
        Thread.setDefaultUncaughtExceptionHandler { _, e -> died += e }
        BackgroundErrors.report = { task, e -> reports += "$task / ${e.message}" }
    }

    @After fun restore() {
        Thread.setDefaultUncaughtExceptionHandler(before)
        BackgroundErrors.report = null
    }

    private fun scope(owner: String) = CoroutineScope(SupervisorJob() + Dispatchers.Default + BackgroundErrors.handler(owner))
    private fun lines(owner: String) = Journal.ring().filter { it.tag == owner }

    @Test fun anUnexpectedErrorIsLoggedAndReportedAndTheAppGoesOn() = runBlocking {
        val s = scope("Essai1")
        s.launch(CoroutineName("relevé")) { error("imprévu 1") }.join()
        assertEquals(emptyList<Throwable>(), died.toList())
        assertEquals(listOf("Essai1 : relevé / imprévu 1"), reports.toList())
        assertEquals(Journal.Level.ERROR, lines("Essai1").single().level)
        assertTrue("la pile est au journal", lines("Essai1").single().text().contains("BackgroundErrorsTest"))
        // the scope still works
        var ran = false
        s.launch { ran = true }.join()
        assertTrue(ran)
    }

    @Test fun aFullMemoryStillEndsTheAppWithItsReport() = runBlocking {
        scope("Essai2").launch { throw OutOfMemoryError("plein") }.join()
        assertEquals(listOf("plein"), died.map { it.message })
        assertTrue(reports.isEmpty())
    }

    @Test fun aLoopGoesOnAfterAFailedRoundAndTheSameErrorIsReportedOnce() = runBlocking {
        var rounds = 0
        repeat(10) {
            BackgroundErrors.guarded("Essai3", "boucle") {
                rounds++
                error("raté")
            }
        }
        assertEquals(10, rounds)
        assertEquals(1, reports.size)
        // in full the first time, then counted: 1, 2, 10
        assertEquals(3, lines("Essai3").size)
        assertTrue(lines("Essai3").last().text().contains("10 fois"))
    }

    @Test fun aCancelledLoopEndsAndACancellationFromElsewhereDoesNotEndIt() = runBlocking {
        var rounds = 0
        val job: Job = scope("Essai4").launch {
            while (true) {
                BackgroundErrors.guarded("Essai4", "boucle") {
                    if (rounds++ == 0) throw CancellationException("d'ailleurs")
                    delay(60_000)
                }
            }
        }
        while (rounds < 2) delay(5)
        job.cancelAndJoin()
        assertEquals(2, rounds)
        assertEquals(1, reports.size)
    }
}
