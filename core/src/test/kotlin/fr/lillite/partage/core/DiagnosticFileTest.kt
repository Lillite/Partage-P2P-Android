package fr.lillite.partage.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.TimeZone
import java.util.zip.GZIPInputStream

/** Cahier JD : le fichier unique de diagnostic, ses parties au choix et le masque des trackers privés. */
class DiagnosticFileTest {
    private fun sections(vararg parts: DiagnosticFile.Part) = parts.map { p -> DiagnosticFile.Section(p) { line -> line("ligne de ${p.id}") } }

    private fun written(chosen: Set<DiagnosticFile.Part>, all: List<DiagnosticFile.Section>, filter: (String) -> String = { it }): Pair<String, DiagnosticFile.Result> {
        val out = ByteArrayOutputStream()
        val r = DiagnosticFile.write(out, "En-tête", all, chosen, filter)
        return out.toString(Charsets.UTF_8) to r
    }

    /** JD-6 : seules les parties cochées sont écrites. */
    @Test fun onlyTheTickedPartsAreWritten() {
        val all = sections(*DiagnosticFile.Part.entries.toTypedArray())
        val (text, r) = written(setOf(DiagnosticFile.Part.CRASHES, DiagnosticFile.Part.SETTINGS), all)
        assertTrue(text.contains("ligne de plantages") && text.contains("ligne de reglages"))
        assertFalse(text.contains("ligne de journal") || text.contains("ligne de android") || text.contains("ligne de reseaux"))
        assertEquals(listOf(DiagnosticFile.Part.SETTINGS, DiagnosticFile.Part.CRASHES), r.parts.map { it.part })
    }

    /** JD-6 : ordre fixe des parties, quel que soit l'ordre donné, et un titre par partie. */
    @Test fun partsKeepTheirOrderAndTitle() {
        val all = sections(DiagnosticFile.Part.ANDROID, DiagnosticFile.Part.APP, DiagnosticFile.Part.JOURNAL)
        val (text, _) = written(DiagnosticFile.Part.entries.toSet(), all)
        val a = text.indexOf("Appli et téléphone"); val j = text.indexOf("Journal complet de l'appli"); val d = text.indexOf("Journal Android de l'appli")
        assertTrue(text.startsWith("En-tête\n"))
        assertTrue(a in 0 until j && j < d)
    }

    /** JD-10, JD-11 : chaque ligne passe par le filtre, en-tête compris. */
    @Test fun everyLineGoesThroughTheFilter() {
        val all = listOf(DiagnosticFile.Section(DiagnosticFile.Part.JOURNAL) { line -> line("a secret\nb secret"); line("c secret") })
        val (text, r) = written(setOf(DiagnosticFile.Part.JOURNAL), all) { it.replace("secret", "***") }
        assertFalse(text.contains("secret"))
        assertEquals(3, r.parts.single().lines)
    }

    /** JD-14 : taille et début de chaque partie pour l'aperçu, taille totale exacte. */
    @Test fun sizesAndHeadsAreGivenForThePreview() {
        val big = "x".repeat(1000)
        val all = listOf(DiagnosticFile.Section(DiagnosticFile.Part.JOURNAL) { line -> repeat(100) { line(big) } })
        val out = ByteArrayOutputStream()
        val r = DiagnosticFile.write(out, "h", all, setOf(DiagnosticFile.Part.JOURNAL)) { it }
        assertEquals(out.size().toLong(), r.bytes)
        val p = r.parts.single()
        assertEquals(100_100L, p.bytes)
        assertTrue(p.head.length <= DiagnosticFile.HEAD_CHARS + 30)
    }

    /** Une partie qui échoue le dit et les suivantes sont quand même écrites. */
    @Test fun aFailingPartDoesNotStopTheFile() {
        val all = listOf(
            DiagnosticFile.Section(DiagnosticFile.Part.NETWORKS) { throw IllegalStateException("panne") },
            DiagnosticFile.Section(DiagnosticFile.Part.SETTINGS) { it("réglages") },
        )
        val (text, r) = written(setOf(DiagnosticFile.Part.NETWORKS, DiagnosticFile.Part.SETTINGS), all)
        assertTrue(text.contains("(illisible : IllegalStateException)") && text.contains("réglages"))
        assertEquals("(illisible : IllegalStateException)", r.parts.first().error)
        assertNull(r.parts.last().error)
    }

    @Test fun anEmptyPartSaysSo() {
        val (text, _) = written(setOf(DiagnosticFile.Part.CRASHES), listOf(DiagnosticFile.Section(DiagnosticFile.Part.CRASHES) { }))
        assertTrue(text.contains("(aucun)"))
    }

    /** JD-7 : préréglages ; « Rapport de bug » = les parties de l'ancien « Signaler un bug ». */
    @Test fun presets() {
        assertEquals(DiagnosticFile.Part.entries.toSet(), DiagnosticFile.Preset.ALL.parts)
        assertTrue(DiagnosticFile.Preset.NONE.parts.isEmpty())
        assertEquals(
            setOf("description", "plantages", "contexte", "anomalies", "actions", "durees", "dernieres-lignes"),
            DiagnosticFile.Preset.BUG.parts.map { it.id }.toSet(),
        )
        assertEquals(DiagnosticFile.Preset.BUG, DiagnosticFile.Preset.of(DiagnosticFile.Preset.BUG.parts))
        assertNull(DiagnosticFile.Preset.of(setOf(DiagnosticFile.Part.JOURNAL)))
        assertEquals(DiagnosticFile.Preset.BUG.parts, DiagnosticFile.PUBLIC_PARTS)
    }

    /** JD-9 : choix relu des réglages, identifiants inconnus ignorés ; défaut = tout. */
    @Test fun choiceReadBackFromSettings() {
        assertEquals(setOf(DiagnosticFile.Part.JOURNAL), DiagnosticFile.Part.parse(listOf("journal", "inconnu")))
        assertEquals(DiagnosticFile.Part.entries.toSet(), DiagnosticFile.Part.parse(DiagnosticFile.DEFAULT_IDS))
        assertEquals(DiagnosticFile.Part.entries.size, DiagnosticFile.Part.entries.map { it.id }.toSet().size)
    }

    /** JD-20 : le nom ne dit que le moment. */
    @Test fun fileName() {
        val utc = TimeZone.getTimeZone("UTC")
        assertEquals("diagnostic-partage-20261214-214000.txt", DiagnosticFile.fileName(1_797_284_400_000L, false, utc))
        assertEquals("diagnostic-partage-20261214-214000.txt.gz", DiagnosticFile.fileName(1_797_284_400_000L, true, utc))
        assertEquals("application/gzip", DiagnosticFile.mime(true))
        assertEquals("text/plain", DiagnosticFile.mime(false))
    }

    /** JD-12 : copie compressée relue à l'identique, copie simple identique. */
    @Test fun gzipCopyRoundTrips() {
        // java.nio: the file is readable by its owner only
        val f = java.nio.file.Files.createTempFile("diag", ".gz").toFile().apply { deleteOnExit() }
        val all = listOf(DiagnosticFile.Section(DiagnosticFile.Part.JOURNAL) { line -> repeat(5000) { line("bonjour") } })
        val plain = ByteArrayOutputStream()
        val told = DiagnosticFile.write(DiagnosticFile.packed(plain, gzip = false), "Titre", all, setOf(DiagnosticFile.Part.JOURNAL)) { it }
        val packed = DiagnosticFile.packed(f.outputStream(), gzip = true).use { DiagnosticFile.write(it, "Titre", all, setOf(DiagnosticFile.Part.JOURNAL)) { l -> l } }
        // DG-53: compressed as it is written, the sizes told stay those of the text
        assertTrue(f.length() < plain.size() / 10)
        assertEquals(plain.size().toLong(), packed.bytes)
        assertEquals(told.bytes, packed.bytes)
        val out = ByteArrayOutputStream().also { DiagnosticFile.copy(f, it) }
        assertEquals(plain.toString(Charsets.UTF_8), GZIPInputStream(out.toByteArray().inputStream()).readBytes().toString(Charsets.UTF_8))
    }

    /** JD-11 : valeurs connues des trackers à compte retirées, majuscules comprises. */
    @Test fun maskRemovesKnownTrackerValues() {
        val m = PrivateMask(listOf("indexeur.exemple.test", "monsite-a-compte"))
        val out = m.mask("lecture https://INDEXEUR.exemple.test/rss et site monsite-a-compte")
        assertFalse(out.lowercase().contains("indexeur.exemple.test") || out.contains("monsite-a-compte"))
        assertTrue(out.contains(PrivateMask.MASK))
    }

    /** JD-11 : un identifiant court de site ne coupe pas un mot qui le contient. */
    @Test fun maskReplacesWholeWordsOnly() {
        val out = PrivateMask(listOf("bit")).mask("BitTorrent démarre ; site bit ouvert")
        assertTrue(out.contains("BitTorrent"))
        assertTrue(out.contains("site ${PrivateMask.MASK} ouvert"))
    }

    /** JD-11 : tout domaine de la liste des trackers privés connus est masqué, sous-domaine compris. */
    @Test fun maskRemovesAnyKnownPrivateTrackerDomain() {
        // pris dans la liste embarquée : aucun nom de tracker privé n'est écrit dans le dépôt
        val d = PrivateTrackers.domains.first { it.count { c -> c == '.' } == 1 }
        val out = PrivateMask(emptyList()).mask("annonce udp://tracker.$d:80/announce puis https://www.$d/rss")
        assertFalse(out.contains(d))
        assertEquals(2, Regex(Regex.escape(PrivateMask.MASK)).findAll(out).count())
    }

    /** JD-11 : secrets masqués ; adresses publiques, IP, numéros et noms de classes laissés. */
    @Test fun maskKeepsThePublicRest() {
        val m = PrivateMask(emptyList())
        val out = m.mask("webUiPassword=s3cr3tPassw0rd · https://github.com/x · 1.2.3.4 · v1.0.2 · fr.lillite.partage.core.Journal")
        assertFalse(out.contains("s3cr3tPassw0rd"))
        assertTrue(out.contains("github.com") && out.contains("1.2.3.4") && out.contains("v1.0.2") && out.contains("fr.lillite.partage.core.Journal"))
    }
}
