package fr.lillite.partage

import fr.lillite.partage.bittorrent.OriginCount
import fr.lillite.partage.bittorrent.PeerOrigin
import fr.lillite.partage.core.DiagnosticFile
import fr.lillite.partage.core.DiagnosticPeriod
import fr.lillite.partage.diag.DiagnosticExport.Span
import fr.lillite.partage.diag.nothingIn
import fr.lillite.partage.ed2k.SourceAge
import fr.lillite.partage.ed2k.SourceOrigin
import fr.lillite.partage.ed2k.SourceTally
import fr.lillite.partage.ui.ComposerState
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
        assertTrue("Signaler un bug = préréglage Rapport de bug", hub.contains("if (start == \"bug\") it.preset(Preset.BUG)"))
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
        listOf("FilterChip(current == p", "toggleable(p in s.parts", "Checkbox(p in s.parts", "toggleable(s.clean", "Switch(s.clean", "toggleable(s.gzip", "Switch(s.gzip", "PeriodRow(s.span", "SplitRow(s.split").forEach { k ->
            assertTrue(k, c.substringAfter(k).substringBefore("\n").contains("enabled = !preparing"))
        }
        assertTrue(c.contains("DiagnosticJob.taken(job.choice)") && c.contains("r.files.all { it.isFile }"))
        val job = File("src/main/kotlin/fr/lillite/partage/diag/DiagnosticJob.kt").readText()
        assertTrue(job.contains("previous?.cancel()") && job.contains("previous?.join()"))
        val export = File("src/main/kotlin/fr/lillite/partage/diag/DiagnosticExport.kt").readText()
        assertTrue(export.contains("Files.createTempFile(dir.toPath()") && export.contains("partial.renameTo(file)") && export.contains("partials.forEach { it.delete() }"))
        assertTrue(export.substringAfter("DiagnosticFile.Section(s.part, s.filtered) { w ->").substringBefore("s.write(w)").contains("if (stop())"))
    }

    /** DG-53 : compressé dès l'écriture, et sorti tel quel (plus de copie en clair d'un gigaoctet). */
    @Test fun compressedFromTheStart() {
        val e = src("diag/DiagnosticExport.kt")
        assertTrue(e.contains("DiagnosticFile.writePieces(c.split, c.gzip, header, sections, c.parts, filter) {"))
        assertEquals("un fichier, ou chaque morceau : Téléchargements et dossier", 1 to 2, e.split("DiagnosticFile.copy(r.file, it)").size - 1 to e.split("DiagnosticFile.copy(f, it)").size - 1)
        assertTrue(e.contains("fun outgoing(r: Ready): List<File> = r.files.onEach { it.setLastModified("))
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
        assertTrue("fichier à moitié écrit effacé", dl.contains("resolver.delete(uri, null, null)") && e.contains("done.forEach { t -> runCatching { t.delete() } }"))
        val pub = e.substringAfter("fun publicParts(").substringBefore("\n    }")
        assertTrue("relais et GitHub : parties courtes, nettoyées, masque des trackers", pub.contains("DiagnosticFile.PUBLIC_PARTS") && pub.contains("BugReport(app).build(") && pub.contains("mask.mask(l)"))
    }

    /** JD-10, JD-11 : le masque des trackers privés s'applique nettoyé ou non. */
    @Test fun privateTrackersAreAlwaysMasked() {
        val f = src("diag/DiagnosticExport.kt").substringAfter("fun filter(").substringBefore("\n    }")
        assertTrue(f.contains("val mask = PrivateMask(trackerValues())"))
        assertTrue(f.contains("if (scrubber == null) return { line -> mask.mask(line.removePrefix(JournalExport.CLEANED)) }"))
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
        assertEquals("partagé ou enregistré : nettoyé", 2, Regex("""export\.crashText\([^\n]*clean = true\)""").findAll(c).count())
        assertTrue(c.contains("export.crashTexts(rows.map { it.file }, clean = true)"))
        assertTrue(hub.contains("state.preset(Preset.BUG); state.crash = row.file"))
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
        assertTrue(hub.contains("state.preset(Preset.ALL)"))
        assertTrue(src("diag/DiagnosticSections.kt").contains("DiagnosticFile.Section(Part.ANDROID, ::writeAndroidLog)"))
    }

    /** JR-15 : le journal du routeur I2P est une partie du diagnostic, toujours masqué (I2pdLog). */
    @Test fun i2pRouterLogIsAPart() {
        val sections = src("diag/DiagnosticSections.kt")
        assertTrue(sections.contains("DiagnosticFile.Section(Part.I2P_ROUTER) { w -> writeI2pRouterLog(app.filesDir, w, cleaner) }"))
        assertTrue(sections.contains("fr.lillite.partage.core.I2pdLog.tail(f, cleaner).forEach { line -> w(if (cleaner != null) JournalExport.CLEANED + line else line) }"))
        assertTrue(DiagnosticFile.Part.I2P_ROUTER in DiagnosticFile.Preset.ALL.parts)
    }

    /** JD-34, JD-35 : cinq choix sous les cases, verrouillés pendant la création ; début et fin aux sélecteurs, jamais tapés. */
    @Test fun periodChoices() {
        val u = src("ui/DiagnosticPeriodUi.kt")
        val row = u.substringAfter("internal fun PeriodRow(").substringBefore("\n}")
        assertTrue(row.contains("Kind.entries.forEach { k ->") && row.contains("{ Text(k.label) }, enabled = enabled"))
        val moment = u.substringAfter("private fun Moment(").substringBefore("\n}")
        assertTrue(moment.contains("DatePicker(state)") && moment.contains("TimePicker(state)"))
        assertFalse("rien à taper", u.contains("TextField("))
        assertTrue("fin avant le début refusée", row.contains("if (!span.valid())") && hub.contains("s.parts.isNotEmpty() && s.span.valid()"))
        val c = hub.substringAfter("fun DiagnosticComposer(")
        assertTrue("sous les cases, avant le nettoyage", c.indexOf("Part.entries.forEach") < c.indexOf("PeriodRow(s.span") && c.indexOf("PeriodRow(s.span") < c.indexOf("toggleable(s.clean"))
    }

    /** JD-35 : la période précise ; « maintenant » reste vrai jusqu'à la création, une fin avant le début n'est pas valable. */
    @Test fun preciseSpan() {
        val precise = DiagnosticPeriod.Kind.PRECISE
        assertTrue(Span().valid(50) && Span(precise, 10, 10).valid(50) && Span(precise, 10).valid(50))
        assertFalse("début dans le futur", Span(precise, 60).valid(50))
        assertFalse(Span(precise, 10, 9).valid(50))
        val p = Span(precise, 10).period(50)
        assertTrue(10L in p && 60L in p && 9L !in p)
        assertTrue(11L !in Span(precise, 5, 10).period(50))
    }

    /** JD-36, JD-40 : plantages, anomalies et dernières lignes suivent la période ; un rapport choisi reste ; période vide dite. */
    @Test fun datedPartsFollowThePeriod() {
        val d = src("diag/DiagnosticSections.kt")
        assertTrue(d.contains("crash?.let { listOf(it) } ?: app.crashes.list().filter { it.lastModified() in period }"))
        assertTrue(d.contains("Journal.anomalies.value.filter { it.last in period }"))
        assertTrue(d.contains("Journal.ring().filter { it.wall in period || it.session == period.session }"))
        assertTrue("valeurs privées hors période apprises", d.contains("Journal.ring().forEach(cleaner::learn)"))
        assertTrue(d.contains("(aucune ligne de journal dans cette période)"))
        assertTrue(src("diag/DiagnosticExport.kt").contains("Période : \" + period.describe(now)"))
        val vide = hub.substringAfter("if (r.empty) EmptyPeriod {").substringBefore("}")
        assertTrue(vide.contains("choose(span = DiagnosticExport.Span())") && vide.contains("prepare()"))
    }

    /** JD-40 : la ligne qui note la demande ne suffit pas à dire que la période a du journal. */
    @Test fun emptyPeriodIsTold() {
        fun c(vararg p: DiagnosticFile.Part) = fr.lillite.partage.diag.DiagnosticExport.Choice(p.toSet(), clean = true, gzip = false)
        val heure = DiagnosticPeriod.of(DiagnosticPeriod.Kind.HOUR, 9_000_000, 0)
        val passee = DiagnosticPeriod.precise(1, 2)!!
        val journal = DiagnosticFile.Part.JOURNAL
        val vide = ::nothingIn
        assertTrue(vide(c(journal), heure, 9_000_000, 1, true) && vide(c(journal, DiagnosticFile.Part.RECENT), heure, 9_000_000, 2, true))
        assertFalse(vide(c(journal), heure, 9_000_000, 2, true) || vide(c(journal), heure, 9_000_000, 1, false) || vide(c(journal), passee, 9_000_000, 1, true))
        assertTrue(vide(c(journal), passee, 9_000_000, 0, true))
        assertFalse("journal pas demandé, ou en entier", vide(c(DiagnosticFile.Part.APP), heure, 9_000_000, 0, true) || vide(c(journal), DiagnosticPeriod.ALL, 9_000_000, 0, true))
    }

    /** JD-41 : période retenue comme les cases, sauf la précise ; Rapport de bug = 24 heures, Tout = intégralité. */
    @Test fun periodRemembered() {
        assertTrue(hub.contains("diagnosticPeriod = Kind.remembered(span.kind.id).id, diagnosticSplit = split"))
        assertTrue(hub.contains("Kind.remembered(settings.diagnosticPeriod)") && hub.contains("split = DiagnosticFile.splitOf(settings.diagnosticSplit)"))
        assertEquals("tout", UserSettings().diagnosticPeriod)
        assertEquals(29_000_000L, UserSettings().diagnosticSplit)
        val s = ComposerState(emptySet(), clean = true, gzip = false, span = Span(DiagnosticPeriod.Kind.HOUR))
        s.preset(DiagnosticFile.Preset.CRASHES)
        assertEquals(DiagnosticPeriod.Kind.HOUR, s.span.kind)
        s.preset(DiagnosticFile.Preset.BUG)
        assertEquals(DiagnosticPeriod.Kind.DAY, s.span.kind)
        s.preset(DiagnosticFile.Preset.ALL)
        assertEquals(DiagnosticPeriod.Kind.ALL to DiagnosticFile.Part.entries.toSet(), s.span.kind to s.parts)
    }

    /** JD-46 : tous les morceaux sortent par chaque chemin, ou un seul choisi ; un fichier unique garde ses sorties d'avant. */
    @Test fun everyWayOutForPieces() {
        assertTrue(hub.contains("ActivityResultContracts.OpenDocumentTree()") && hub.contains("if (r.files.size > 1) pickFolder.launch(null) else if (r.gzip) pickGz.launch(r.name) else pickPlain.launch(r.name)"))
        assertTrue(hub.contains("scope.launch { shareOut(r, r.files) }") && hub.contains("shareOut(r, listOf(f))"))
        val e = src("diag/DiagnosticExport.kt")
        listOf("fun saveToDownloads(", "fun saveToFolder(").forEach { assertTrue(it, e.substringAfter(it).substringBefore("\n    }").contains("saveAll(r.files)")) }
        val share = e.substringAfter("fun shareUris(").substringBefore("\n        }")
        assertTrue(share.contains("Intent.ACTION_SEND_MULTIPLE") && share.contains("if (uris.size == 1) Intent(Intent.ACTION_SEND)") && share.contains("clipData"))
        val list = src("ui/DiagnosticPeriodUi.kt").substringAfter("internal fun PiecesList(")
        assertTrue(list.contains("r.files.forEachIndexed") && list.contains("DiagnosticExport.open(") && list.contains("share(f)") && list.contains("size("))
    }

    /** BD-13, AE-6 : l'origine des personnes dans le détail d'un torrent, d'un téléchargement eMule et dans le diagnostic. */
    @Test fun whoFoundThePeople() {
        val torrent = src("ui/TorrentDetailExtras.kt")
        assertTrue(torrent.contains("vm.bt.peerFinds.of(t.id)") && torrent.contains("finds.filter { it.origin.peersOnly }"))
        assertTrue(src("ui/EmuleDownloads.kt").contains("SourceTally.of(sources).forEach { o ->"))
        assertTrue(src("diag/DiagnosticSections.kt").contains("runCatching { writeOrigins(e, w) }"))
        val written = fr.lillite.partage.diag.originLines(
            listOf(OriginCount(PeerOrigin.TRACKER, 9, 4, 3, 1), OriginCount(PeerOrigin.I2P_DHT, 5, 0, 5, 0)),
            listOf(SourceTally(SourceOrigin.KAD, 7, 2, 6, 1)),
            listOf(SourceAge(1, 10, 6, minimum = false), SourceAge(7, 8, 1, minimum = true), SourceAge(30, 0, 0, minimum = true)),
        )
        assertEquals(6, written.size)
        assertTrue(written[1].endsWith("9 trouvés, 4 joints ; elle seule : 3 trouvés, 1 joints"))
        assertTrue("I2P : on ne sait pas qui a répondu", written[2].endsWith("5 trouvés, ? joints ; elle seule : 5 trouvés, ? joints"))
        assertTrue(written.last(), written.last().contains("1 j : 6 sur 10 · 7 j : 1 sur 8 (minimum)."))
        assertTrue("rien quand rien n'est compté", fr.lillite.partage.diag.originLines(emptyList(), emptyList(), emptyList()).isEmpty())
        // each network the app asks itself says it is the one that found the peer
        assertTrue(src("Engines.kt").contains("p.address.port, fr.lillite.partage.bittorrent.PeerOrigin.VUZE)"))
    }

    private enum class HubPart { CREATE, CRASHES, HEALTH, JOURNAL }
}
