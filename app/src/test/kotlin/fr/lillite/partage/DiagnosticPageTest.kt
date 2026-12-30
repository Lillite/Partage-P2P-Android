package fr.lillite.partage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Cahier JD : contrôles sur le code de l'appli (écrans Compose, sorties Android). Le moteur du
 * fichier est testé pour de vrai dans core (DiagnosticFileTest), la page sur un vrai Android
 * (DiagnosticCapturesTest).
 */
class DiagnosticPageTest {
    // lot L3: the screens read their texts from strings*.xml; the French is put back for the checks below
    private fun src(p: String) = fr.lillite.partage.i18n.SourceTexts.resolve(File("src/main/kotlin/fr/lillite/partage/$p").readText())
    private val hub get() = src("ui/DiagnosticHub.kt")
    private val settings get() = src("ui/SettingsScreen.kt")

    /** JD-1 : une seule entrée à la place des quatre ; OA-52 : elle est dans le Centre de santé, partie « Diagnostic ». */
    @Test fun oneEntryInsteadOfFour() {
        val centre = src("ui/HealthCenterScreen.kt")
        assertTrue(centre.contains("Entry(DIAGNOSTIC_TITLE, diagnosticSummary(unseen)) { open(\"diagnostic\") }"))
        // the list of Réglages (after its search results) no longer has the entry; the search shortcut stays (JD-3)
        assertFalse("une seule place", settings.substringAfter("return@LazyColumn").contains("Entry(DIAGNOSTIC_TITLE, diagnosticSummary(unseen))"))
        listOf("Entry(\"Journal et diagnostic\"", "Entry(\"Rapports de plantage\"", "Entry(\"Santé de l'appli\"", "Entry(\"Signaler un bug\"").forEach {
            assertFalse("entrée en double : $it", settings.contains(it) || centre.contains(it))
        }
        assertTrue("plantages non lus lus hors du fil principal", centre.contains("withContext(Dispatchers.IO) {") && centre.contains("unseenCrashes = runCatching { vm.crashes.unseenStops() }"))
        assertTrue(hub.contains("const val DIAGNOSTIC_TITLE = \"Journal, plantages et rapports\""))
    }

    /** JD-2 : les anciennes pages mènent à la page unique, sur la bonne partie. */
    @Test fun oldPagesLeadToTheSinglePage() {
        assertTrue(settings.contains(""""diagnostic", "crashes", "journal", "health", "bug" -> DiagnosticHubScreen(vm, p)"""))
        val focus = hub.substringAfter("fun hubFocus(").substringBefore("\n}")
        assertTrue(focus.contains("\"crashes\" -> HubPart.CRASHES") && focus.contains("\"health\" -> HubPart.HEALTH") && focus.contains("\"journal\" -> HubPart.JOURNAL"))
        assertTrue("défilement une fois les plantages lus", hub.contains("LaunchedEffect(crashes != null) { if (crashes != null) hubFocus(start)"))
        assertTrue("Signaler un bug = préréglage Rapport de bug", hub.contains("if (start == \"bug\") it.parts = Preset.BUG.parts"))
        val vm = src("MainViewModel.kt")
        assertFalse(vm.contains("Réglages › Rapports de plantage"))
        assertTrue(vm.contains("Réglages › Centre de santé › Journal, plantages et rapports"))
    }

    /** JD-3 : la recherche trouve la page par ses anciens noms et par des mots courants. */
    @Test fun searchFindsThePage() {
        val u = src("ui/UniversalSearch.kt")
        listOf(
            """"Rapports de plantage" to "crashes"""", """"Journal et diagnostic" to "journal"""", """DIAGNOSTIC_TITLE to "diagnostic"""",
            """"Santé de l'appli" to "health"""", """"Signaler un bug" to "bug"""",
        ).forEach { assertTrue(it, u.contains(it)) }
        assertTrue(u.contains("diagnosticMatches(typed)") && settings.contains("diagnosticMatches(query)"))
        val words = hub.substringAfter("DIAGNOSTIC_WORDS = listOf(").substringBefore(")")
        listOf("journal", "logs", "plantage", "crash", "diagnostic", "bug", "sante", "rapport").forEach { assertTrue(it, words.contains("\"$it\"")) }
    }

    /** JD-4, JD-5 : quatre parties dans une seule liste, raccourcis, parties repliables gardées à la rotation. */
    @Test fun fourPartsOnOnePage() {
        val h = hub
        assertTrue(h.contains("""enum class HubPart(val label: String) { CREATE("Créer le fichier"), CRASHES("Plantages"), HEALTH("Santé de l'appli"), JOURNAL("Journal en direct") }"""))
        val screen = h.substringAfter("fun DiagnosticHubScreen(").substringBefore("\n/** Header of a part")
        assertEquals("une seule liste", 1, Regex("LazyColumn\\(").findAll(screen).count())
        assertTrue(screen.contains("FilterChip(false, { go(p) }") && screen.contains("list.animateScrollToItem(indexOf(p))"))
        assertTrue(screen.contains("rememberSaveable { mutableStateOf(HubPart.entries.map { it.name }.toSet()) }"))
        HubPart.entries.forEach { assertTrue(screen.contains("hubHeader(HubPart.${it.name}, open)")) }
    }

    /** JD-13 : rien d'écrit ni lu sur le fil principal. */
    @Test fun heavyWorkIsOffTheMainThread() {
        val c = hub.substringAfter("fun DiagnosticComposer(").substringBefore("\nprivate fun size(")
        // JD-33: made in the app's own scope (Dispatchers.IO), not the page's
        assertTrue(c.contains("vm.prepareDiagnostic(choice())"))
        val job = File("src/main/kotlin/fr/lillite/partage/diag/DiagnosticJob.kt").readText()
        assertTrue(job.contains("job = app.io.launch {") && job.contains("DiagnosticExport(app).prepare("))
        assertTrue(c.contains("withContext(Dispatchers.IO) { export.saveToDownloads(r) }"))
        assertTrue(c.contains("withContext(Dispatchers.IO) { export.saveTo(r, uri) }"))
        assertTrue(c.contains("withContext(Dispatchers.IO) { export.outgoing(r) }"))
        assertTrue(hub.contains("crashes = withContext(Dispatchers.IO) { crashRows(vm) }"))
    }

    /**
     * JD-33 : un fichier en cours garde ses choix (cases, nettoyage, description verrouillés), une
     * nouvelle demande attend l'arrêt de l'ancienne, chacune écrit sous un nom à elle et ne prend
     * son vrai nom qu'une fois complète, et un fichier déjà repris n'est plus proposé plus tard.
     */
    @Test fun fileUnderWayKeepsItsChoicesAndNeverMixes() {
        val c = hub.substringAfter("fun DiagnosticComposer(").substringBefore("\nprivate fun size(")
        assertTrue(c.contains("val preparing = job.running"))
        listOf("FilterChip(current == p", "toggleable(p in s.parts", "Checkbox(p in s.parts", "toggleable(s.clean", "Switch(s.clean", "toggleable(s.gzip", "Switch(s.gzip").forEach { k ->
            assertTrue(k, c.substringAfter(k).substringBefore("\n").contains("enabled = !preparing"))
        }
        assertTrue(c.contains("DiagnosticJob.taken(job.choice)") && c.contains("r.file.isFile"))
        val job = File("src/main/kotlin/fr/lillite/partage/diag/DiagnosticJob.kt").readText()
        assertTrue(job.contains("previous?.cancel()") && job.contains("previous?.join()"))
        val export = File("src/main/kotlin/fr/lillite/partage/diag/DiagnosticExport.kt").readText()
        assertTrue(export.contains("Files.createTempFile(dir.toPath()") && export.contains("partial.renameTo(file)"))
        assertTrue(export.substringAfter("DiagnosticFile.Section(s.part, s.filtered) { w ->").substringBefore("s.write(w)").contains("if (stop())"))
    }

    /** DG-53 : compressé dès l'écriture, et sorti tel quel (plus de copie en clair d'un gigaoctet). */
    @Test fun compressedFromTheStart() {
        val e = src("diag/DiagnosticExport.kt")
        assertTrue(e.contains("DiagnosticFile.packed(partial.outputStream(), c.gzip).use { DiagnosticFile.write(it, "))
        assertEquals(2, e.split("DiagnosticFile.copy(r.file, it)").size - 1)
        assertTrue(e.contains("fun outgoing(r: Ready): File = r.file.also { it.setLastModified("))
    }

    /** JD-15 à JD-19 : toutes les sorties sont là. */
    @Test fun everyWayOut() {
        val c = hub.substringAfter("fun DiagnosticComposer(").substringBefore("\nprivate fun size(")
        listOf("Enregistrer dans Téléchargements", "Choisir où enregistrer…", "\"Partager\"", "\"Envoyer\"", "\"Ticket GitHub\"", "\"Ouvrir\"", "Partager ce fichier").forEach {
            assertTrue(it, c.contains(it))
        }
        assertTrue("sélecteur visuel Android (SAF)", c.contains("ActivityResultContracts.CreateDocument(\"text/plain\")") && c.contains("ActivityResultContracts.CreateDocument(\"application/gzip\")"))
        assertTrue("Android 9 : sélecteur à la place", c.contains("if (done.getOrNull() == null && done.isSuccess) pick(r)"))
        val e = src("diag/DiagnosticExport.kt")
        val dl = e.substringAfter("fun saveToDownloads(").substringBefore("\n    }")
        assertTrue(dl.contains("if (Build.VERSION.SDK_INT < 29) return null") && dl.contains("MediaStore.Downloads.EXTERNAL_CONTENT_URI") && dl.contains("Environment.DIRECTORY_DOWNLOADS"))
        assertTrue("fichier à moitié écrit effacé", dl.contains("resolver.delete(uri, null, null)"))
        val pub = e.substringAfter("fun publicParts(").substringBefore("\n    }")
        assertTrue("relais et GitHub : parties courtes, nettoyées, masque des trackers", pub.contains("DiagnosticFile.PUBLIC_PARTS") && pub.contains("BugReport(app).build(") && pub.contains("mask.mask(l)"))
    }

    /** JD-10, JD-11 : le masque des trackers privés s'applique nettoyé ou non. */
    @Test fun privateTrackersAreAlwaysMasked() {
        val f = src("diag/DiagnosticExport.kt").substringAfter("fun filter(").substringBefore("\n    }")
        assertTrue(f.contains("val mask = PrivateMask(trackerValues())"))
        assertTrue(f.contains("if (scrubber == null) return { line -> mask.mask(line.removePrefix(CLEANED)) }"))
        assertTrue(f.contains("mask.mask(scrubber.scrub(line))"))
    }

    /** JD-22, JD-23 : plantages lus hors du fil principal, effacement confirmé, signaler un plantage. */
    @Test fun crashPart() {
        val c = src("ui/DiagnosticCrashes.kt")
        assertTrue(c.contains("Effacer les rapports de plantage ?") && c.contains("\"Tout partager\""))
        assertTrue(c.contains("\"Enregistrer\"") && c.contains("\"Signaler ce plantage\"") && c.contains("\"Partager\""))
        assertFalse("plus de lecture de fichier dans les lignes", c.contains("f.readLines()"))
        assertFalse("texte brut jamais partagé ni enregistré", c.contains("row.file.readText()") || c.contains("it.file.readText()"))
        assertEquals(3, Regex("export\\.crashText\\(").findAll(c).count())
        assertTrue(hub.contains("state.parts = Preset.BUG.parts; state.crash = row.file"))
    }

    /** JD-24, JD-25 : santé et journal en direct gardés en entier. */
    @Test fun healthAndLiveLogKept() {
        val d = src("ui/Diagnostics.kt")
        assertTrue(d.contains("fun LazyListScope.healthContent(") && d.contains("Journal.clearAnomalies()") && d.contains("Sur les dernières 48 h"))
        val j = hub.substringAfter("private fun LazyListScope.journalItems(").substringBefore("\n/** The full-screen window")
        listOf("Journal détaillé", "JournalFilters(setFiltered)", "Journal.clear()", "showDetail(e)", "it.copy(detailedLog = v)").forEach { assertTrue(it, j.contains(it)) }
        assertTrue("rafraîchi seulement à l'écran", hub.contains("WhileVisible {"))
    }

    /** JD-19 : ce qui part en public est montré tel quel, décochable, avant tout envoi ; une erreur n'envoie rien. */
    @Test fun publicSendingIsPreviewed() {
        val c = hub.substringAfter("fun DiagnosticComposer(").substringBefore("\nprivate fun size(")
        assertTrue(c.contains("OutlinedButton({ askPublic(true) }") && c.contains("OutlinedButton({ askPublic(false) }"))
        assertTrue(c.contains("Rien n'a été envoyé."))
        assertFalse("plus d'envoi direct", c.contains("getOrDefault(emptyList())"))
        val d = hub.substringAfter("private fun PublicPreviewDialog(").substringBefore("\n/** The full-screen window")
        assertTrue(d.contains("Voici exactement ce qui sera public") && d.contains("part.copy(included = v)") && d.contains("confirm(list)"))
        val pub = src("diag/DiagnosticExport.kt").substringAfter("fun publicParts(").substringBefore("\n    }")
        assertTrue("aucun plantage joint sans le demander", pub.contains("if (Part.CRASHES in c.parts) c.crash else null"))
    }

    /** JD-5 : choix et texte gardés à la rotation. */
    @Test fun choicesSurviveRotation() {
        assertTrue(hub.contains("rememberSaveable(saver = ComposerState.Saver)"))
        val saver = hub.substringAfter("val Saver = listSaver<ComposerState, Any>(").substringBefore("\n        )")
        assertTrue(saver.contains("it.description") && saver.contains("it.clean") && saver.contains("it.gzip") && saver.contains("it.crash?.path"))
    }

    /** JD-26 : après un plantage, la même création, en plein écran. */
    @Test fun afterACrash() {
        val d = src("ui/Diagnostics.kt").substringAfter("fun CrashOfferDialog(").substringBefore("\n/** Detail of one category")
        assertTrue(d.contains("DiagnosticDialog(vm, remember { vm.crashes.lastStop() })"))
        assertTrue(hub.contains("fun DiagnosticDialog(") && hub.contains("DiagnosticComposer(vm, state, crashes, fromCrashOffer = crash != null)"))
    }

    /** JD-9 : le choix est gardé, sauf quand il vient d'un plantage. */
    @Test fun choiceIsRemembered() {
        val c = hub.substringAfter("fun choose(").substringBefore("\n    }")
        assertTrue(c.contains("if (!fromCrashOffer) vm.updateUiOnly { it.copy(diagnosticParts ="))
        val p = src("Prefs.kt")
        assertTrue(p.contains("val diagnosticParts: Set<String> = fr.lillite.partage.core.DiagnosticFile.DEFAULT_IDS"))
        assertTrue(p.contains("val diagnosticClean: Boolean = true") && p.contains("val diagnosticGzip: Boolean = false"))
    }

    /** Le diagnostic complet d'avant reste disponible : c'est le préréglage « Tout ». */
    @Test fun fullDiagnosticKept() {
        assertTrue(hub.contains("state.parts = Preset.ALL.parts"))
        assertTrue(src("diag/DiagnosticSections.kt").contains("DiagnosticFile.Section(Part.ANDROID, ::writeAndroidLog)"))
    }

    private enum class HubPart { CREATE, CRASHES, HEALTH, JOURNAL }
}
