package fr.lillite.partage.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

/** CF-62 (LG-9): the bug report says which language the app speaks, and why. */
class LangueDuRapportTest {
    @Test
    fun theLineSaysTheActiveLanguageTheChoiceAndThePhone() {
        assertEquals("en (choix : en, téléphone : fr-FR)", ReportContext.languageLine("en", Locale.ENGLISH, Locale.FRANCE))
        assertEquals("fr-FR (choix : automatique, téléphone : en-US)", ReportContext.languageLine("", Locale.FRANCE, Locale.US))
    }

    @Test
    fun theReportWritesTheLine() {
        val source = File("src/main/kotlin/fr/lillite/partage/diag/ReportContext.kt").readText()
        assertTrue(source.contains("line(\"Langue\", languageLine(chosen, AppLanguage.resolve(chosen, phone), phone))"))
        // the phone's own language, not Locale.getDefault(), which the app moves to its own choice;
        // on Android 13 and later the locale service, since the app's process resources follow the app's language
        assertTrue(source.contains("getSystemService(LocaleManager::class.java)?.systemLocales?.get(0)"))
        assertTrue(source.contains("Resources.getSystem().configuration.locales[0]"))
    }
}
