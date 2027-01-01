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
            val counts = listOf("fr" to 50, "ru" to 20, "" to 10, "zh" to 1, "ja" to 5, "ko" to 4, "de" to 3, "es" to 2, "it" to 2, "pt" to 2, "ar" to 1)
            val line = languageLine(counts, 100, "langue non dite", "autres")
            assertEquals("français 50 % · russe 20 % · langue non dite 10 % · chinois 1 % · japonais 5 % · coréen 4 % · allemand 3 % · espagnol 2 % · autres 5 %", line)
            assertEquals("—", languageLine(emptyList(), 0, "langue non dite", "autres"))
        } finally {
            Locale.setDefault(before)
        }
    }
}
