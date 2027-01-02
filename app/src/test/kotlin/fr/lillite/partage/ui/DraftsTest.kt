package fr.lillite.partage.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Un nombre tapé est enregistré entier, une seule fois. */
class DraftsTest {
    private val saved = ArrayList<Int>()
    private val drafts = Drafts()

    @Test fun onlyTheWholeNumberIsSaved() {
        for (text in listOf("3", "30")) typedNumber(text, 0..3650)?.let { n -> drafts.put("jours") { saved += n } }
        assertEquals(emptyList<Int>(), saved)
        drafts.save("jours")
        drafts.save("jours")
        drafts.saveAll()
        assertEquals(listOf(30), saved)
    }

    @Test fun aSwitchSavesWhatWasTypedBeforeIt() {
        drafts.put("ratio") { saved += 1 }
        drafts.put("jours") { saved += 2 }
        drafts.drop("ratio")
        drafts.saveAll()
        assertEquals(listOf(2), saved)
    }

    @Test fun whatIsNotANumberOfTheRangeIsNotOne() {
        assertNull(typedNumber("", 0..10))
        assertNull(typedNumber("11", 0..10))
        assertEquals(10, typedNumber("10", 0..10))
    }

    @Test fun aTextTypedOverAnotherValueIsForgotten() {
        assertEquals("7", typedOver("", 7))
        assertEquals("", typedOver("7:", 7))
        assertEquals("30", typedOver("7:30", 7))
        assertEquals("remis à zéro ailleurs", "0", typedOver("7:30", 0))
    }
}
