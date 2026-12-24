package fr.lillite.partage

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** RS-43: the Flux enrichment is on from the start (bench rs43, 24 Dec.: complete entries 0 % to 36 %). */
class FluxEnrichDefautTest {
    @Test fun rs43OnByDefaultTheDhtPartStaysTheSearchsChoice() {
        val s = UserSettings()
        assertTrue(s.fluxEnrich)
        // the bench measured it with the DHT count off, as the app ships it (RS-26)
        assertFalse(s.countSearchSourcesDht)
    }
}
