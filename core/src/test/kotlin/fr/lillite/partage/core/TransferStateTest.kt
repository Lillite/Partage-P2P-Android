package fr.lillite.partage.core

import org.junit.Assert.assertEquals
import org.junit.Test

class TransferStateTest {
    /** The main button of a transfer stopped by an error said « pause »: nothing on the row started it again. */
    @Test fun whatIsStoppedIsResumedWhatRunsIsPaused() {
        val stopped = setOf(TransferState.PAUSED, TransferState.FINISHED, TransferState.ERROR)
        assertEquals(stopped, TransferState.entries.filter { it.resumable }.toSet())
    }
}
