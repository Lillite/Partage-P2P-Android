package fr.lillite.partage.core

import fr.lillite.partage.core.DiagnosticPeriod.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.TimeZone

/** JD-34 à JD-41 : la période du fichier de diagnostic, jugée ligne par ligne sur l'heure écrite. */
class DiagnosticPeriodTest {
    @get:Rule val dossier = TemporaryFolder()

    private val h = 3_600_000L
    private val maintenant = 1_797_300_000_000L
    private val paris = TimeZone.getTimeZone("Europe/Paris")

    private fun ligne(t: Long, msg: String, session: String = "abc123", champs: Map<String, String> = emptyMap(), pile: String? = null) =
        Journal.Event(session, 1, t, 60, 5, Journal.Level.INFO, "Test", "main", msg, champs, pile).json()

    private fun gardees(p: DiagnosticPeriod, lignes: List<String>) = PeriodLines(p).let { f -> lignes.filter(f::keep) }

    private fun fichier(nom: String, lignes: List<String>, ecrit: Long = maintenant): File =
        dossier.newFile(nom).apply {
            writeText(lignes.joinToString("\n", postfix = "\n"))
            setLastModified(ecrit)
        }

    private fun exporte(p: DiagnosticPeriod, fichiers: List<File>, cleaner: ReportScrubber? = null): Pair<Long, List<String>> {
        val out = ArrayList<String>()
        val n = JournalExport(p, cleaner, { it.removePrefix(JournalExport.CLEANED) }, threads = 2).write(fichiers) { out += it }
        return n to out
    }

    /** JD-34 : les cinq choix ; l'intégralité garde tout. */
    @Test fun theFivePeriods() {
        assertEquals(listOf("Intégralité", "Dernière heure", "Dernières 24 heures", "Depuis le dernier lancement de l'appli", "Période précise…"), Kind.entries.map { it.label })
        val heure = DiagnosticPeriod.of(Kind.HOUR, maintenant, 0)
        assertTrue(maintenant - h in heure && maintenant in heure)
        assertFalse(maintenant - h - 1 in heure)
        val jour = DiagnosticPeriod.of(Kind.DAY, maintenant, 0)
        assertTrue(maintenant - 24 * h in jour)
        assertFalse(maintenant - 24 * h - 1 in jour)
        assertTrue(0L in DiagnosticPeriod.of(Kind.ALL, maintenant, 0) && Long.MAX_VALUE in DiagnosticPeriod.ALL)
    }

    /** JD-34 : « depuis le dernier lancement » suit aussi le nom de la session, même si l'horloge a changé depuis. */
    @Test fun sinceTheLaunchFollowsTheRun() {
        val p = DiagnosticPeriod.of(Kind.LAUNCH, maintenant, maintenant - 2 * h, "5e5510")
        val lignes = listOf(
            ligne(maintenant - 3 * h, "avant"), ligne(maintenant - 5 * h, "horloge avancée ensuite", session = "5e5510"), ligne(maintenant - h, "après", session = "5e5510"),
        )
        assertEquals(lignes.drop(1), gardees(p, lignes))
    }

    /** JD-39 : horloge fausse au démarrage puis corrigée : les fichiers de ce lancement sont lus malgré leur date. */
    @Test fun sinceTheLaunchOpensItsFilesWhateverTheirDate() {
        val p = DiagnosticPeriod.of(Kind.LAUNCH, maintenant, maintenant - 2 * h, "5e5510")
        val an = 365 * 24 * h
        val f = listOf(
            fichier("ancien.log", listOf(ligne(maintenant - 9 * h, "lancement d'avant")), maintenant - 9 * h),
            fichier("mixte.log", listOf(ligne(maintenant - 8 * h, "encore avant"), ligne(maintenant - an, "début", session = "5e5510")), maintenant - an),
            fichier("tourné.log", listOf(ligne(maintenant - an + 1, "suite", session = "5e5510")), maintenant - an + 1),
            fichier("courant.log", listOf(ligne(maintenant, "fin", session = "5e5510"))),
        )
        val (n, texte) = exporte(p, f)
        assertEquals(3L, n)
        assertEquals(listOf("début", "suite", "fin"), texte.filterNot { it.startsWith("---") }.map { it.substringAfterLast(": ") })
    }

    /** Un fichier abîmé le dit, compte (la période n'est pas « vide »), et les suivants sont lus. */
    @Test fun aDamagedFileDoesNotStopTheOthers() {
        val gz = dossier.newFile("coupé.log.gz")
        java.util.zip.GZIPOutputStream(gz.outputStream()).use { o -> repeat(5_000) { o.write((ligne(maintenant, "x$it ${it * 7919L}") + "\n").toByteArray()) } }
        gz.writeBytes(gz.readBytes().let { it.copyOf(it.size / 2) })
        gz.setLastModified(maintenant)
        val parti = File(dossier.root, "parti.log")
        val (n, texte) = exporte(DiagnosticPeriod.ALL, listOf(gz, parti, fichier("bon.log", listOf(ligne(maintenant, "bon")))))
        assertTrue("ce qui se lit est gardé : $n", n > 1_000)
        assertEquals(2, texte.count { it.contains("illisible à partir d'ici") })
        assertTrue(texte.last().endsWith(": bon"))
    }

    /** JD-35 : début et fin choisis sur l'heure du téléphone, convertis en UTC, minute de fin comprise. */
    @Test fun preciseIsReadOnThePhoneClock() {
        val jour = 1_797_206_400_000L // 14 décembre 2026, minuit UTC, comme le donne le sélecteur
        val debut = DiagnosticPeriod.moment(jour, 0, 30, end = false, zone = paris)
        assertEquals(jour - h + 30 * 60_000L, debut) // 23:30 UTC la veille
        assertEquals(debut + 59_999, DiagnosticPeriod.moment(jour, 0, 30, end = true, zone = paris))
        assertEquals(jour, DiagnosticPeriod.pickerDay(debut, paris))
        // un jour d'été : deux heures d'écart
        val ete = 1_782_000_000_000L / (24 * h) * (24 * h)
        assertEquals(ete + 10 * h, DiagnosticPeriod.moment(ete, 12, 0, end = false, zone = paris))
        assertTrue(DiagnosticPeriod.precise(debut, maintenant)!!.describe(maintenant, paris).contains("2026-12-14 00:30:00"))
    }

    /** JD-35 : une fin avant le début est refusée ; le même instant est accepté. */
    @Test fun preciseRefusesAnEndBeforeItsStart() {
        assertNull(DiagnosticPeriod.precise(10, 9))
        assertTrue(10L in DiagnosticPeriod.precise(10, 10)!!)
    }

    /** JD-36 : seul ce qui est daté est trié ; l'en-tête dit la période. */
    @Test fun datedPartsOnly() {
        val p = DiagnosticPeriod.of(Kind.HOUR, maintenant, 0)
        assertEquals("Dernière heure (2026-12-15 01:00:00 → 2026-12-15 02:00:00)", p.describe(maintenant, TimeZone.getTimeZone("UTC")))
        assertEquals("Intégralité", DiagnosticPeriod.ALL.describe(maintenant))
        val (n, texte) = exporte(p, listOf(fichier("journal.log", listOf(ligne(maintenant - 2 * h, "vieux"), ligne(maintenant - 5, "neuf")))))
        assertEquals(1L, n)
        assertEquals("--- journal.log", texte.first())
        assertTrue(texte.last().endsWith("Test: neuf"))
    }

    /** JD-37 : bords compris, événement gardé entier avec sa pile. */
    @Test fun lineFilterKeepsWholeEventsAndTheEdges() {
        val p = DiagnosticPeriod.precise(maintenant - h, maintenant)!!
        val pile = listOf("java.lang.Error", "\tat a.b(C.kt:1)", "\tat d.e(F.kt:2)").joinToString("\n")
        val f = fichier(
            "journal.log",
            listOf(ligne(maintenant - h - 1, "A"), ligne(maintenant - h, "B"), ligne(maintenant, "C", pile = pile), ligne(maintenant + 1, "D")),
        )
        val (n, texte) = exporte(p, listOf(f))
        assertEquals(2L, n)
        assertTrue(texte[1].endsWith(": B"))
        assertTrue("pile dans le même bloc", texte[2].endsWith(pile))
    }

    /** JD-37 : une ligne sans heure suit la dernière ligne datée ; avant toute ligne datée, elle est gardée. */
    @Test fun lineFilterUndatedLinesFollowTheOneBefore() {
        val p = DiagnosticPeriod.precise(maintenant - h, maintenant)!!
        val lignes = listOf("tête sans heure", ligne(maintenant - 2 * h, "vieux"), "suite du vieux", ligne(maintenant, "neuf"), "suite du neuf", "{abîmé")
        assertEquals(listOf(lignes[0], lignes[3], lignes[4], lignes[5]), gardees(p, lignes))
    }

    /** JD-37 : un message ou un champ qui imite l'heure ne trompe pas le tri ; deux événements collés par une coupure sont gardés. */
    @Test fun lineFilterIsNotFooledAndLosesNoGluedEvent() {
        val p = DiagnosticPeriod.precise(maintenant - h, maintenant)!!
        val piege = ligne(maintenant - 5 * h, """x","t":$maintenant,""", champs = mapOf("a" to "b", "t" to "$maintenant"))
        val colle = ligne(maintenant - 5 * h, "coupé").dropLast(10) + ligne(maintenant - 1, "après la coupure")
        assertEquals(listOf(colle), gardees(p, listOf(piege, colle)))
    }

    /** JD-39 : horloge reculée puis avancée : chaque ligne est jugée sur sa propre heure, aucune n'est perdue. */
    @Test fun clockWentBack() {
        val p = DiagnosticPeriod.of(Kind.HOUR, maintenant, 0)
        val lignes = listOf(
            ligne(maintenant - 10 * 60_000, "1"), ligne(maintenant - 3 * h, "2 reculée"), ligne(maintenant - 5 * 60_000, "3"),
            ligne(maintenant + 30 * 60_000, "4 avant un recul"), ligne(maintenant - 1, "5"),
        )
        assertEquals(listOf(lignes[0], lignes[2], lignes[3], lignes[4]), gardees(p, lignes))
        // un fichier écrit une demi-heure avant le début de la période est quand même ouvert
        assertTrue(p.mayHold(maintenant - h - 30 * 60_000))
        assertFalse(p.mayHold(maintenant - 2 * h - 1))
    }

    /** JD-40 : période vide : aucun événement, aucun titre de fichier. */
    @Test fun emptyPeriod() {
        val p = DiagnosticPeriod.precise(maintenant - 50 * h, maintenant - 49 * h)!!
        assertEquals(0L to emptyList<String>(), exporte(p, listOf(fichier("journal.log", listOf(ligne(maintenant, "neuf"))))))
    }

    /** JD-41 : le choix est retenu, sauf la période précise ; un identifiant inconnu donne l'intégralité. */
    @Test fun rememberedKind() {
        listOf(Kind.ALL, Kind.HOUR, Kind.DAY, Kind.LAUNCH).forEach { assertEquals(it, Kind.remembered(it.id)) }
        assertEquals(Kind.ALL, Kind.remembered(Kind.PRECISE.id))
        assertEquals(Kind.ALL, Kind.remembered("?"))
    }

    /** Masquage inchangé : une valeur privée apprise sur une ligne hors période reste cachée dans la période. */
    @Test fun privateValuesOfSkippedLinesStayHidden() {
        val lignes = listOf(ligne(maintenant - 5 * h, "ajout", champs = mapOf("!nom" to "Vacances Bretagne")), ligne(maintenant, "fini : Vacances Bretagne"))
        val (_, texte) = exporte(DiagnosticPeriod.of(Kind.HOUR, maintenant, 0), listOf(fichier("journal.log", lignes)), ReportScrubber(emptyList()))
        assertEquals(2, texte.size)
        assertFalse(texte.joinToString().contains("Bretagne"))
    }

    /** L'intégralité est identique, événement par événement, à la lecture d'avant. */
    @Test fun wholeJournalIsUnchanged() {
        val lignes = List(3_000) { ligne(maintenant + it, "événement $it") } + "ancien format"
        val f = fichier("journal.log", lignes)
        val (n, texte) = exporte(DiagnosticPeriod.ALL, listOf(f))
        assertEquals(3_001L, n)
        assertEquals(listOf("--- journal.log") + Journal.readable(f).toList(), texte)
    }
}
