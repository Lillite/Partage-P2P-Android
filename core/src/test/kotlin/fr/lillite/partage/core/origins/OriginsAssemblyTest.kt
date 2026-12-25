package fr.lillite.partage.core.origins

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * docs/ORIGINES.md is kept in pieces, one file per family (docs/origines/<FAMILLE>.md), so that two pull
 * requests adding rows to different families never touch the same file. Origins.assemble puts them back:
 * it must give, from the same example, exactly what .github/scripts/origines_familles.py gives (the robots,
 * the site), read here from .github/scripts/tests/origines-exemple/attendu.md.
 */
class OriginsAssemblyTest {
    private fun repo(path: String): File = listOf(File("../$path"), File(path)).first { it.exists() }

    private val example = repo(".github/scripts/tests/origines-exemple")

    private fun family(root: File): (String) -> String? = { code -> File(root, "docs/origines/$code.md").takeIf { it.isFile }?.readText() }

    @Test fun sameResultAsTheRobots() {
        val assembled = Origins.assemble(File(example, "docs/ORIGINES.md").readText(), family(example))
        assertEquals(File(example, "attendu.md").readText(), assembled)
    }

    @Test fun theRealDocumentIsWholeAgain() {
        val root = repo("docs").parentFile
        val skeleton = File(root, "docs/ORIGINES.md").readText()
        val assembled = Origins.assemble(skeleton, family(root))
        assertFalse(assembled.lines().any { it.startsWith("Lignes de cette famille : [origines/") }) // no pointer left
        val families = File(root, "docs/origines").listFiles { f -> f.name.endsWith(".md") }!!.map { it.name.removeSuffix(".md") }.sorted()
        assertTrue(families.size >= 39)
        val parsed = Origins.parse(assembled)
        families.forEach { code -> assertTrue(code, parsed.features.any { it.family == code }) }
    }

    @Test fun aMissingOrMalformedFamilyIsAnError() {
        val skeleton = File(example, "docs/ORIGINES.md").readText()
        try {
            Origins.assemble(skeleton) { null }
            fail("a missing family must not be skipped")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("AB.md introuvable"))
        }
        try {
            Origins.assemble(skeleton) { "| AB-1 | x |\n" }
            fail("a family without its title must not be read")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("doit commencer par"))
        }
    }
}
