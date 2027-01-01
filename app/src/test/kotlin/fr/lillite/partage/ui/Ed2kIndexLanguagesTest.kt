package fr.lillite.partage.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

/** RS-170: the line of the languages on the « Index eMule » page. */
class Ed2kIndexLanguagesTest {
    @Test fun rs170EachLanguageNamedWithItsPartTheRestSummed() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.FRENCH)
            // the most first, as Ed2kIndex.languages gives them
            val counts = listOf("fr" to 50, "ru" to 20, "" to 10, "ja" to 5, "ko" to 4, "de" to 3, "es" to 2, "it" to 2, "pt" to 2, "zh" to 1, "ar" to 1)
            val line = languageLine(counts, 100, "langue non dite", "autres")
            assertEquals("français 50 % · russe 20 % · langue non dite 10 % · japonais 5 % · coréen 4 % · allemand 3 % · espagnol 2 % · italien 2 % · autres 4 %", line)
            // rounded: 2 of 3 is 67 %, not 66 %
            assertEquals("français 67 % · russe 33 %", languageLine(listOf("fr" to 2, "ru" to 1), 3, "?", "autres"))
            assertEquals("—", languageLine(emptyList(), 0, "langue non dite", "autres"))
        } finally {
            Locale.setDefault(before)
        }
    }
}
