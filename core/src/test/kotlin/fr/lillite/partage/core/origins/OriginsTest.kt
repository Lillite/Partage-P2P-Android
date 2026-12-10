package fr.lillite.partage.core.origins

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** DOC-16: the « Origines, projets et licences » page reads the real documents of the repository. */
class OriginsTest {
    private fun doc(name: String): String {
        // Tests run from the module folder (core/); the documents are at the root of the repository.
        val f = listOf(File("../docs/$name"), File("docs/$name")).first { it.isFile }
        return f.readText()
    }

    private val originsText by lazy { doc("ORIGINES.md") }
    private val origins by lazy { Origins.parse(originsText) }
    private val projects by lazy { Projects.parse(doc("PROJETS.md")) }

    /** « | [ED](#ed) | … | 89 | 89 | 0 | 0 | 0 | » and the bold total row of the summary. */
    private fun summary(): Map<String, List<Int>> {
        val out = linkedMapOf<String, List<Int>>()
        originsText.lines().forEach { l ->
            val c = cells(l)
            val code = Regex("^\\[(\\w+)]").find(c.getOrElse(0) { "" })?.groupValues?.get(1)
                ?: if (c.getOrElse(0) { "" } == "**Total**") "TOTAL" else return@forEach
            val n = c.drop(2).take(5).map { it.removeSurrounding("**").toIntOrNull() }
            if (n.size == 5 && n.all { it != null }) out[code] = n.map { it!! }
        }
        return out
    }

    private fun Counts.list() = listOf(total, done, inProgress, planned, other)

    @Test fun everyFeatureRowIsRead() { // DOC-16.2
        val s = summary()
        assertEquals(s.getValue("TOTAL")[0], origins.features.size)
        assertTrue(origins.features.size > 700)
        assertTrue(origins.features.all { it.id.startsWith(it.family + "-") })
        assertEquals(origins.features.size, origins.features.map { it.id }.toSet().size)
    }

    @Test fun familiesMatchTheSummary() { // DOC-16.2, DOC-16.10
        val s = summary()
        assertEquals(s.keys - "TOTAL", origins.families.map { it.code }.toSet())
        origins.families.forEach { f ->
            val rows = origins.features.filter { it.family == f.code }
            assertEquals(f.code, f.count, rows.size)
            assertEquals(f.code, s.getValue(f.code), Origins.countsOf(rows).list())
        }
        assertEquals(s.getValue("TOTAL"), origins.counts.list())
    }

    @Test fun statusCategories() { // DOC-16.4
        val cases = mapOf(
            "Fait, PR 9" to StatusKind.DONE, "Fait avant l'inventaire" to StatusKind.DONE, "Mesuré, PR 20 : réglage" to StatusKind.DONE,
            "Couvert par LSD (BEP 14)" to StatusKind.DONE, "En cours, PR 24" to StatusKind.IN_PROGRESS, "Partiel (BU-67)" to StatusKind.IN_PROGRESS,
            "Dans le moteur ; à vérifier" to StatusKind.IN_PROGRESS, "Compilé, à activer" to StatusKind.IN_PROGRESS,
            "Caché après l'ajout (BU-26)" to StatusKind.IN_PROGRESS, "À afficher (BU-50)" to StatusKind.IN_PROGRESS,
            "Prévu, lot 3 de l'inventaire BitTorrent" to StatusKind.PLANNED, "À faire (BU-81)" to StatusKind.PLANNED,
            "Validé le 9 déc., prévu (lots A, B, C)" to StatusKind.PLANNED, "Proposé (plus tard)" to StatusKind.PLANNED,
            "Écarté : voir la section des écarts" to StatusKind.DROPPED, "Reporté (décision du mainteneur)" to StatusKind.DROPPED,
            "Non fait dans la PR 29" to StatusKind.DROPPED, "**Fait**" to StatusKind.DONE,
        )
        cases.forEach { (s, k) -> assertEquals(s, k, StatusKind.of(s)) }
        // Every real status falls in a named category; « Autre » stays for wording nobody uses yet.
        assertEquals(emptyList<String>(), origins.features.filter { it.kind == StatusKind.OTHER }.map { it.id + " " + it.status })
        assertTrue(origins.features.first { it.id == "ED-01" }.status.isNotBlank())
    }

    @Test fun droppedAndNotFound() { // DOC-16.5
        val announced = Regex("Plus (\\d+) fonctions écartées").find(originsText)!!.groupValues[1].toInt()
        assertEquals(announced, origins.dropped.size)
        assertTrue(origins.dropped.all { it.function.isNotBlank() && it.reason.isNotBlank() })
        assertTrue(origins.notFound.isNotEmpty())
        val ids = origins.features.map { it.id }.toSet()
        origins.notFound.forEach { (family, list) -> list.forEach { assertTrue("$family $it", it in ids) } }
    }

    @Test fun searchIgnoresAccentsAndCase() { // DOC-16.8
        val r = origins.filter("ECARTE")
        assertEquals(origins.filter("écarté").map { it.id }, r.map { it.id })
        assertTrue(origins.filter("ed-01").any { it.id == "ED-01" })
        val both = origins.filter("kad serveur")
        assertTrue(both.isNotEmpty())
        assertTrue(both.all { "kad" in it.haystack && "serveur" in it.haystack })
        assertTrue(origins.filter("zzzz-introuvable-zzzz").isEmpty())
        assertEquals(origins.features.size, origins.filter("   ").size)
    }

    @Test fun filtersCombine() { // DOC-16.9
        val ed = origins.filter(families = setOf("ED"))
        assertTrue(ed.isNotEmpty() && ed.all { it.family == "ED" })
        val planned = origins.filter(kinds = setOf(StatusKind.PLANNED))
        assertTrue(planned.isNotEmpty() && planned.all { it.kind == StatusKind.PLANNED })
        val emuleBu = origins.filter(families = setOf("MOD", "BU"), origins = setOf(OriginKind.EMULE))
        assertTrue(emuleBu.all { it.family in setOf("MOD", "BU") && OriginKind.EMULE in it.origins })
        val own = origins.filter(origins = setOf(OriginKind.OWN))
        assertTrue(own.isNotEmpty() && own.all { it.origins == setOf(OriginKind.OWN) })
        val f = Feature("X-1", "X", "f", "", "—", "—", "—", "—", "", "", "", "Fait")
        assertEquals(setOf(OriginKind.OWN), f.origins)
        assertEquals(10, f.columns.size)
    }

    @Test fun projectsAreRead() { // DOC-16.3, DOC-16.11
        val p = projects.projects
        assertTrue(p.size > 60)
        assertTrue(projects.sections.any { it.startsWith("1.") } && projects.sections.any { it.startsWith("10.") })
        assertFalse(projects.sections.any { it.startsWith("Tenir") })
        val jed2k = p.first { it.name.startsWith("jed2k") }
        assertEquals("https://github.com/a-pavlov/jed2k", jed2k.link)
        assertTrue(jed2k.licence.startsWith("Apache-2.0"))
        // Only encrypted links are ever opened.
        assertTrue(p.mapNotNull { it.link }.all { it.startsWith("https://") })
        assertTrue(p.count { it.link != null } > 50)
        val okhttp = p.first { it.name == "OkHttp" }
        assertTrue(okhttp.coordinates.contains("com.squareup.okhttp3:okhttp"))
        assertTrue(projects.filter("okhttp").any { it.name == "OkHttp" })
        assertTrue(projects.filter(section = jed2k.section).all { it.section == jed2k.section })
    }

    @Test fun shippedLicences() { // DOC-16.12
        val shipped = projects.projects.filter { it.shipped }.map { it.name }
        listOf("jed2k", "libtorrent4j", "libtorrent (", "Boost", "OpenSSL", "i2pd", "OkHttp", "jsoup", "Gson").forEach { n ->
            assertTrue(n, shipped.any { it.startsWith(n) })
        }
        listOf("SWIG", "Android NDK", "JUnit 4", "Jazzer", "UnRAR", "Gradle", "Compose UI Test", "AndroidX Benchmark", "AndroidX Test", "I2P (Java)").forEach { n ->
            assertFalse(n, shipped.any { it.startsWith(n) })
        }
        val byLicence = projects.shippedByLicence()
        assertTrue("Apache-2.0" in byLicence.keys && "MIT" in byLicence.keys)
        // Licences are grouped without their parenthesis, and never twice under two spellings.
        assertTrue(byLicence.keys.none { "(" in it || "`" in it })
        assertEquals(byLicence.size, byLicence.keys.map { it.lowercase() }.distinct().size)
        // Declared in the version catalogue but used by no module: not on the licence page.
        listOf("AndroidX Navigation", "AndroidX DataStore").forEach { n -> assertFalse(n, shipped.any { it.startsWith(n) }) }
        // The Kotlin standard library is in every APK.
        assertTrue(shipped.any { it.startsWith("Bibliothèque standard Kotlin") })
        assertEquals(shipped.size, byLicence.values.sumOf { it.size })
    }

    @Test fun everyRuntimeLibraryIsListed() { // DOC-16.12: no library reaches the APK without its licence on the page
        val catalog = listOf(File("../gradle/libs.versions.toml"), File("gradle/libs.versions.toml")).first { it.isFile }.readText()
        val modules = Regex("module\\s*=\\s*\"([^\"]+)\"").findAll(catalog).map { it.groupValues[1] }.toList()
        val aliases = Regex("^([a-z0-9-]+)\\s*=\\s*\\{[^}]*module\\s*=\\s*\"([^\"]+)\"", RegexOption.MULTILINE)
            .findAll(catalog).associate { it.groupValues[1].replace('-', '.') to it.groupValues[2] }
        assertTrue(modules.isNotEmpty())
        val builds = listOf("app", "core", "search", "net-ed2k", "net-bittorrent", "net-i2p").map { m ->
            listOf(File("../$m/build.gradle.kts"), File("$m/build.gradle.kts")).first { it.isFile }.readText()
        }
        val runtime = builds.flatMap { b ->
            Regex("(?m)^\\s*(?:implementation|api)\\(libs\\.([a-zA-Z0-9.]+)\\)").findAll(b).map { it.groupValues[1] }.toList()
        }.mapNotNull { aliases[it] }.toSet()
        assertTrue(runtime.isNotEmpty())
        val listed = projects.projects.filter { it.shipped }.joinToString(" ") { it.coordinates + " " + it.name }
        runtime.forEach { coord ->
            val (group, name) = coord.split(':')
            assertTrue(coord, coord in listed || name in listed || group in listed)
        }
    }

    @Test fun readsFast() { // DOC-16.15
        Origins.parse(originsText) // warm-up
        val start = System.nanoTime()
        Origins.parse(originsText)
        Projects.parse(doc("PROJETS.md"))
        val ms = (System.nanoTime() - start) / 1_000_000
        assertTrue("$ms ms", ms < 300)
    }

    @Test fun sourcesShowAllUsageColumns() { // DOC-16.11: section 8 has « Données » and « Utilisée par »
        val sources = projects.projects.filter { it.section.startsWith("8.") }
        assertTrue(sources.isNotEmpty())
        assertTrue(sources.any { " ; " in it.usage })
    }

    @Test fun prepareBuildsSearchTextsAhead() { // DOC-16.15
        val o = Origins.parse(originsText).prepare()
        assertEquals(o.features.size, o.filter("").size)
        assertEquals(o.counts, Origins.countsOf(o.features))
    }

    @Test fun cellsKeepEscapedBars() {
        assertEquals(listOf("a", "b|c", ""), cells("| a | b\\|c | |"))
    }

    @Test fun plainTextAndLinks() { // DOC-16.7, DOC-16.14
        val cell = "**[jed2k](https://github.com/a/b)** `Kad` <br> fin [x](http://non) [y](#ancre)"
        assertEquals("jed2k Kad \n fin x y", plain(cell))
        assertEquals(listOf("jed2k" to "https://github.com/a/b"), links(cell))
        assertTrue(origins.features.all { f -> f.columns.all { (_, v) -> "**" !in plain(v) && "](" !in plain(v) } })
    }
}
