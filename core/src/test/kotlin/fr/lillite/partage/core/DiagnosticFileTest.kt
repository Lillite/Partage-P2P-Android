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
        val told = DiagnosticFile.write(plain, "Titre", all, setOf(DiagnosticFile.Part.JOURNAL)) { it }
        val packed = DiagnosticFile.writePieces(0, true, { "Titre" }, all, setOf(DiagnosticFile.Part.JOURNAL), { it }) { f.outputStream() }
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

    /** Les morceaux écrits en mémoire, chacun relu seul. */
    private class Morceaux(limite: Long, gzip: Boolean, sections: List<DiagnosticFile.Section>, filtre: (String) -> String = { it }) {
        private val sorties = ArrayList<ByteArrayOutputStream>()
        val resultat = DiagnosticFile.writePieces(
            limite, gzip, { k -> "En-tête\nPartie $k" }, sections, DiagnosticFile.Part.entries.toSet(), filtre,
        ) { ByteArrayOutputStream().also { o -> sorties += o } }
        val tailles = sorties.map { it.size().toLong() }
        val textes = sorties.map { o -> (if (gzip) GZIPInputStream(o.toByteArray().inputStream()).readBytes() else o.toByteArray()).toString(Charsets.UTF_8) }
    }

    /** Lignes peu compressibles, d'une longueur variable, avec des accents. */
    private fun lignes(n: Int): List<String> {
        val r = java.util.Random(7)
        return List(n) { i -> "é$i " + String(CharArray(20 + r.nextInt(300)) { ' ' + r.nextInt(94) }) }
    }

    private fun journal(lignes: List<String>) = listOf(DiagnosticFile.Section(DiagnosticFile.Part.JOURNAL, filtered = true) { w -> lignes.forEach(w) })

    /** JD-42 : au-delà de la limite, plusieurs morceaux, tous sous la limite et bien remplis ; en dessous ou sans limite, un seul. */
    @Test fun splitsUnderLimit() {
        val l = lignes(6_000)
        for (gzip in listOf(false, true)) {
            val m = Morceaux(200_000, gzip, journal(l))
            assertTrue("plusieurs morceaux", m.resultat.pieces > 2 && m.resultat.pieces == m.textes.size)
            m.tailles.forEach { assertTrue("morceau de $it octets", it <= 200_000) }
            m.tailles.dropLast(1).forEach { assertTrue("morceau mal rempli : $it octets", it > 190_000) }
            assertEquals("aucune ligne perdue, ordre gardé", l, m.textes.flatMap { t -> t.lines().filter { it.startsWith("é") } })
            assertEquals(1, Morceaux(0, gzip, journal(l)).resultat.pieces)
            val petit = Morceaux(200_000, gzip, journal(l.take(50)))
            assertEquals(1, petit.resultat.pieces)
            assertFalse("un seul fichier : pas de fin de partie", petit.textes.single().contains("dernière"))
        }
        assertEquals(listOf(10_000_000L, 25_000_000L, 29_000_000L, 0L), DiagnosticFile.SPLIT_CHOICES)
        assertTrue(DiagnosticFile.SPLIT_DEFAULT < 30_000_000L)
    }

    /** JD-43 : la taille mesurée est celle du disque : un texte qui se compresse dix fois donne des morceaux aussi pleins. */
    @Test fun pieceSizeIsMeasuredCompressed() {
        val r = java.util.Random(3)
        val l = List(120_000) { "ligne du journal ${r.nextInt(1000)} : BitTorrent, 45 pairs, annonce acceptée par le tracker" }
        val m = Morceaux(300_000, gzip = true, journal(l))
        assertTrue(m.resultat.pieces >= 2)
        m.tailles.dropLast(1).forEach { assertTrue("morceau de $it octets", it in 285_000..300_000) }
        assertTrue("le texte d'un morceau dépasse la limite, pas le fichier", m.textes.first().length > 1_000_000)
    }

    /** JD-44 : un événement et sa pile d'appels restent ensemble ; un événement plus gros que la limite a son morceau et le dit. */
    @Test fun neverSplitsALine() {
        val piles = List(400) { i -> "DEBUT$i\n" + List(30) { "\tat fr.lillite.partage.Classe$it.methode(Fichier.kt:$i)" }.joinToString("\n") + "\nFIN$i" }
        val m = Morceaux(60_000, gzip = false, journal(piles))
        assertTrue(m.resultat.pieces > 5)
        piles.forEach { p -> assertEquals("événement entier dans un seul morceau", 1, m.textes.count { it.contains(p) }) }
        assertEquals(0, m.resultat.oversized)

        val gros = "GROS" + "x".repeat(100_000)
        for (suite in listOf(listOf("apres"), emptyList())) {
            val g = Morceaux(60_000, gzip = false, journal(listOf("avant", gros) + suite))
            assertEquals(1, g.resultat.oversized)
            val seul = g.textes.single { it.contains(gros) }
            assertTrue(seul.contains("Un seul événement remplit ce morceau"))
            assertFalse(seul.contains("avant") || seul.contains("apres"))
            assertEquals(2 + suite.size, g.resultat.pieces)
        }
    }

    /** Un titre ne reste jamais seul en fin de morceau, et une partie qui commence sur une coupure n'est pas « suite ». */
    @Test fun titlesGoWithTheirFirstLines() {
        val parties = DiagnosticFile.Part.entries.take(8)
        for (longueur in 1..60) {
            val m = Morceaux(3_000, gzip = false, parties.map { p -> DiagnosticFile.Section(p) { w -> repeat(longueur) { w("${p.id} ligne $it") } } })
            val texte = m.textes.joinToString("")
            parties.forEach { p ->
                val titre = "= ${p.title} ="
                assertEquals(1, texte.split(titre).size - 1)
                assertTrue(texte.substringAfter(titre).substringAfter("\n").startsWith("${p.id} ligne 0\n"))
                assertTrue("suite avant le début", texte.indexOf("= ${p.title} (suite) =").let { it < 0 || it > texte.indexOf(titre) })
            }
        }
    }

    /** Une taille absurde dans des réglages restaurés ne fait pas des milliers de fichiers. */
    @Test fun splitSizeIsChecked() {
        assertEquals(DiagnosticFile.SPLIT_DEFAULT, DiagnosticFile.splitOf(12))
        assertEquals(DiagnosticFile.SPLIT_DEFAULT, DiagnosticFile.splitOf(-1))
        DiagnosticFile.SPLIT_CHOICES.forEach { assertEquals(it, DiagnosticFile.splitOf(it)) }
    }

    /** JD-45 : chaque morceau est complet (en-tête, titre de la partie, gzip valide, fin) et le même nettoyeur sert à tous. */
    @Test fun piecesAreStandaloneAndConsistent() {
        val nettoyeur = ReportScrubber(emptyList())
        val l = List(8_000) { "Pair 203.0.113.${it % 5 + 1}:6881 connecté, repère é$it ${java.util.UUID(it * 7919L, it * 104_729L)}" }
        val m = Morceaux(20_000, gzip = true, listOf(DiagnosticFile.Section(DiagnosticFile.Part.JOURNAL) { w -> l.forEach(w) })) { nettoyeur.scrub(it) }
        val n = m.resultat.pieces
        assertTrue(n > 2)
        m.textes.forEachIndexed { i, t ->
            assertTrue(t.startsWith("En-tête\nPartie ${i + 1}\n"))
            assertTrue(t.contains("==================== Journal complet de l'appli" + if (i > 0) " (suite) =" else " ="))
            assertTrue(t.trimEnd().endsWith(if (i == n - 1) "Partie $n, dernière" else "Partie ${i + 1}, suite dans la partie ${i + 2}"))
            assertFalse(t.contains("203.0.113."))
        }
        // la même adresse garde son repère d'un morceau à l'autre
        val reperes = m.textes.map { t -> Regex("""IP-\d+""").findAll(t).map { it.value }.toSet() }
        assertEquals(1, reperes.toSet().size)
        assertEquals("diagnostic-partage-20261214-214000-partie-2-sur-3.txt.gz", DiagnosticFile.pieceName("diagnostic-partage-20261214-214000.txt.gz", 2, 3))
        assertEquals("a.txt", DiagnosticFile.pieceName("a.txt", 1, 1))
    }
}
