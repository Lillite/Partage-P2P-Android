package fr.lillite.partage.search

import fr.lillite.partage.core.SearchQuery
import fr.lillite.partage.search.cardigann.CardigannDefinition
import fr.lillite.partage.search.cardigann.CardigannSource
import org.junit.Test
import java.io.File

/**
 * Every real definition (Prowlarr, Jackett), read and turned into requests. Opt-in: DEFS=<folder of
 * .yml> (the app downloads them, the repository never holds them).
 */
class AllDefinitionsTest {
    @Test
    fun everyDefinitionIsUnderstood() {
        val dir = File(System.getenv("DEFS") ?: return)
        val fails = sortedMapOf<String, String>()
        var ok = 0
        for (f in dir.listFiles()!!.filter { it.name.endsWith(".yml") }.sortedBy { it.name }) {
            val id = f.name.removeSuffix(".yml")
            try {
                val d = CardigannDefinition.parse(f.readText())
                val cfg = d.defaultConfig().toMutableMap()
                d.settings.forEach { s -> val n = s["name"]?.toString() ?: return@forEach
                    if (s["type"]?.toString() in setOf("text", "password") && cfg[n].toString().isBlank()) cfg[n] = "abc123" }
                val src = CardigannSource(d, cfg)
                val q = SearchQuery("ubuntu linux")
                val r0 = src.requests(q, 0)
                check(r0.isNotEmpty()) { "aucune requête" }
                src.requests(q, 1)
                runCatching { src.requests(SearchQuery(""), 0) }
                runCatching { src.parse("<html><body></body></html>", "https://x.invalid/", "html", null, q) }
                    .recoverCatching { src.parse("[]", "https://x.invalid/", "json", null, q) }.recoverCatching { src.parse("{}", "https://x.invalid/", "json", null, q) }.getOrThrow()
                ok++
            } catch (e: Throwable) {
                fails[id] = (e::class.simpleName + ": " + e.message).take(160)
            }
        }
        println("Définitions comprises : $ok, refusées : ${fails.size}")
        org.junit.Assert.assertTrue(fails.entries.joinToString("\n") { "${it.key}\t${it.value}" }, fails.isEmpty())
    }
}
