package fr.lillite.partage.find

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Lot L3 (CF-62, LG-2): « Rechercher partout » finds the settings of the app in its language. The
 * task indexReglages writes reglages.tsv (French) and reglages-en.tsv (English) from the screens; a
 * screen translated with appText(R.string.key) keeps every setting in the index, in both files.
 */
class ReglagesIndexTest {
    private val dir = File(System.getProperty("partage.indexReglages") ?: error("indexReglages output not given to the tests"))

    private fun rows(name: String): List<List<String>> =
        dir.resolve(name).readLines().filter { it.isNotBlank() }.map { it.split('\t') }

    private fun englishTexts(): Set<String> = File("src/main/res/values-en").listFiles().orEmpty()
        .filter { it.name.startsWith("strings") && it.name.endsWith(".xml") }
        .flatMap { f -> Regex("""<string\s+name="\w+"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL).findAll(f.readText()).map { it.groupValues[1] } }
        // the same unescaping as the task indexReglages
        .map {
            it.trim().removeSurrounding("\"").replace(Regex("\\s+"), " ").replace("\\'", "'").replace("\\\"", "\"")
                .replace("\\n", " ").replace("\\t", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
                .replace("%%", "\u0000").replace(Regex("""%(\d+\$)?[-#+ 0,(]*\d*(\.\d+)?[sdf]"""), "…").replace("\u0000", "%").trim()
        }
        .toSet()

    @Test
    fun bothLanguagesIndexTheSameSettingsAtTheSamePlaces() {
        val fr = rows("reglages.tsv")
        val en = rows("reglages-en.tsv")
        assertTrue("index vide", fr.size > 100)
        assertEquals("même nombre de réglages dans les deux langues", fr.size, en.size)
        for ((a, b) in fr.zip(en)) {
            assertTrue("ligne incomplète : $a / $b", a.size >= 3 && b.size >= 3 && a[2].isNotBlank() && b[2].isNotBlank())
            assertEquals("page de ${a[2]}", a[0], b[0])
        }
    }

    @Test
    fun aTranslatedTextIsTheEnglishOneAndNoKeyIsLeftRaw() {
        val english = englishTexts()
        val fr = rows("reglages.tsv")
        val en = rows("reglages-en.tsv")
        for ((a, b) in fr.zip(en)) {
            for (i in 1 until minOf(a.size, b.size)) {
                assertFalse("clé brute dans l'index : ${b[i]}", "R.string" in a[i] || "R.string" in b[i] || "appText" in b[i])
                if (a[i] != b[i]) assertTrue("« ${b[i]} » n'est pas un texte anglais de l'appli", b[i] in english)
            }
        }
    }

    @Test
    fun aSettingWrittenWithAKeyIsIndexedInBothLanguages() {
        // EmuleSettingsScreen writes these with stringResource(R.string.…): they were missing from the index.
        val fr = rows("reglages.tsv").map { it[2] }
        val en = rows("reglages-en.tsv").map { it[2] }
        for (key in listOf("moisson_kad", "cx_vpn_for_title")) {
            assertTrue("$key absent de l'index français", text("values", key) in fr)
            assertTrue("$key absent de l'index anglais", text("values-en", key) in en)
        }
    }

    private fun text(folder: String, key: String): String = File("src/main/res/$folder").listFiles().orEmpty()
        .filter { it.name.startsWith("strings") && it.name.endsWith(".xml") }
        .firstNotNullOfOrNull { f -> Regex("""<string\s+name="$key"[^>]*>(.*?)</string>""").find(f.readText())?.groupValues?.get(1) }
        ?.trim()?.removeSurrounding("\"")?.replace("\\'", "'") ?: error("$key introuvable dans $folder")

    @Test
    fun theFrenchIndexStillHoldsTheSettingsOfEachPage() {
        val pages = rows("reglages.tsv").map { it[0] }.toSet()
        for (page in listOf("emule", "app", "display")) assertTrue("aucun réglage de la page $page", page in pages)
    }
}
