package fr.lillite.partage.core.feed

import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** The rules and the settings of the Flux survive a value that no longer reads. */
class FeedAbimeTest {
    private val dir: File = Files.createTempDirectory("flux-abime").toFile()

    @Test fun oneDamagedRuleIsTurnedOffAndTheOthersAreKept() {
        val f = File(dir, "flux-regles.json")
        FeedRuleBook(f).apply {
            save(FluxRule(0, "abîmée", accept = "linux", reject = listOf("cam")))
            save(FluxRule(0, "saine", accept = "debian"))
        }
        f.writeText(f.readText().replaceFirst("[\"cam\"]", "{\"cam\":1}"))
        val rules = FeedRuleBook(f).settings.rules
        assertEquals(listOf("abîmée", "saine"), rules.map { it.name })
        assertFalse("sans sa condition, elle prendrait trop", rules[0].enabled)
        assertTrue(rules[1].enabled)
        assertTrue(dir.list()!!.any { it.startsWith("flux-regles.json.illisible-") })
        dir.deleteTree()
    }

    @Test fun oneDamagedFeedSettingKeepsTheOthers() {
        val f = File(dir, "flux.json").apply { writeText("""{"highlights":["linux"],"retentionDays":"jamais"}""") }
        val s = FeedBook(f).settings
        assertEquals(listOf("linux"), s.highlights)
        assertEquals(0, s.retentionDays)
        dir.deleteTree()
    }
}
