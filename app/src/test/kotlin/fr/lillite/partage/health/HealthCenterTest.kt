package fr.lillite.partage.health

import fr.lillite.partage.bittorrent.BtReach
import fr.lillite.partage.ed2k.HealthAction
import fr.lillite.partage.ed2k.HealthLevel
import fr.lillite.partage.ed2k.HealthPoint
import fr.lillite.partage.ed2k.HealthSummary
import fr.lillite.partage.health.HealthCenter.Light
import fr.lillite.partage.health.HealthCenter.Repair
import fr.lillite.partage.nav.PageRegistry
import fr.lillite.partage.networks.ItemState
import fr.lillite.partage.networks.NetworkCatalog
import fr.lillite.partage.networks.StateKind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Lot 6 of the cahier OA (CentreSanteTest): each state becomes the right line (OA-50), « Tout
 * réparer » only runs the safe list and changes no setting (OA-51), the Diagnostic part and the old
 * routes (OA-52), refreshed only when shown, the Accueil's card and the mark on Réglages (OA-53, OA-18).
 */
class HealthCenterTest {
    // lot L3: the sentences are read from the strings files; the test checks the French ones
    @Before fun french() = fr.lillite.partage.i18n.SourceTexts.useFrench()

    @After fun done() {
        fr.lillite.partage.i18n.AppText.forTests = null
    }

    private val main = File("src/main/kotlin/fr/lillite/partage")

    // CF-62 (lot L3): the texts moved to the strings files are read back in place, in French
    private fun src(name: String) = fr.lillite.partage.i18n.SourceTexts.resolve(File(main, name).readText())

    private val good = HealthCenter.Input(
        btOn = true, bt = BtReach.Level.OPEN, btPort = 6881,
        emuleOn = true, emule = HealthSummary(HealthLevel.GOOD, "eMule marche"), emulePorts = "TCP 4662 · UDP 4672",
        networksStarted = true, freeBytes = 50L shl 30, minFreeBytes = 500L shl 20,
        batteryOptimized = false, notificationsAllowed = true,
    )

    private fun line(i: HealthCenter.Input, id: String) = HealthCenter.lines(i).first { it.id == id }

    @Test fun oa50EachStateBecomesTheRightLine() {
        val lines = HealthCenter.lines(good)
        // every line of the cahier, each with words and a page at its single place
        assertEquals(listOf("networks", "bittorrent", "emule", "ports", "vpn", "space", "battery", "permissions", "app", "crashes"), lines.map { it.id })
        assertTrue(lines.all { it.light == Light.GREEN && it.text.isNotBlank() })
        lines.mapNotNull { it.route }.forEach { r -> assertNotNull(r, PageRegistry.resolve(r)) }
        assertEquals(Light.GREEN, HealthCenter.worst(lines))
        assertEquals("Centre de santé : tout va bien", HealthCenter.summary(lines))
        // a network in error is red, with its name and its reason
        val id = NetworkCatalog.items.first().id
        val net = line(good.copy(networks = mapOf(id to ItemState(StateKind.ERROR, "port pris"))), "networks")
        assertEquals(Light.RED, net.light)
        assertTrue(net.why.contains(NetworkCatalog.items.first().title) && net.why.contains("port pris"))
        assertEquals(Light.ORANGE, line(good.copy(networks = mapOf(id to ItemState(StateKind.NO_EFFECT, "x"))), "networks").light)
        // BitTorrent: closed port orange; stopped while the networks run, red
        assertEquals(Light.ORANGE, line(good.copy(bt = BtReach.Level.CLOSED), "bittorrent").light)
        assertEquals(Light.RED, line(good.copy(bt = BtReach.Level.STOPPED), "bittorrent").light)
        assertEquals(Light.ORANGE, line(good.copy(bt = BtReach.Level.STOPPED, networksStarted = false), "bittorrent").light)
        // eMule's own health check, its points as « Pourquoi »
        val fix = HealthPoint("server", HealthLevel.FIX, "Serveur", "aucun serveur", action = HealthAction.RECONNECT)
        val emule = line(good.copy(emule = HealthSummary(HealthLevel.FIX, "eMule isolé"), emulePoints = listOf(fix)), "emule")
        assertEquals(Light.RED, emule.light)
        assertTrue(emule.why.contains("aucun serveur"))
        assertEquals(Light.ORANGE, line(good.copy(emule = HealthSummary(HealthLevel.INFO, "ID basse")), "emule").light)
        // ports: CGNAT explained; both ports said
        val ports = line(good.copy(cgnat = true), "ports")
        assertEquals(Light.ORANGE, ports.light)
        assertTrue(ports.why.contains("CGNAT") && ports.text.contains("6881") && ports.text.contains("4662"))
        // VPN asked by a setting and missing: red
        assertEquals(Light.RED, line(good.copy(vpnRequired = true), "vpn").light)
        assertEquals(Light.GREEN, line(good.copy(vpnRequired = true, vpn = true), "vpn").light)
        // a failed network reading is not « VPN absent »: orange, read again in a few seconds
        assertEquals(Light.ORANGE, line(good.copy(vpnRequired = true, vpnKnown = false), "vpn").light)
        assertEquals(Light.GREEN, line(good.copy(vpnKnown = false), "vpn").light)
        // space under the threshold red, low orange
        assertEquals(Light.RED, line(good.copy(freeBytes = 100L shl 20), "space").light)
        assertEquals(Light.ORANGE, line(good.copy(freeBytes = 800L shl 20), "space").light)
        // battery optimisation, notifications, anomalies, crashes
        assertEquals(Light.ORANGE, line(good.copy(batteryOptimized = true), "battery").light)
        assertEquals(Light.ORANGE, line(good.copy(notificationsAllowed = false), "permissions").light)
        assertEquals(Light.ORANGE, line(good.copy(anomalies = 2), "app").light)
        val crashed = HealthCenter.lines(good.copy(unseenCrashes = 1))
        assertEquals(Light.RED, crashed.first { it.id == "crashes" }.light)
        assertEquals(Light.RED, HealthCenter.worst(crashed))
        assertEquals("Centre de santé : 1 point(s) à corriger", HealthCenter.summary(crashed))
        // an error the app went on after is said, without the red of a crash
        val survived = line(good.copy(unseenErrors = 2), "crashes")
        assertEquals(Light.ORANGE, survived.light)
        assertEquals("2 erreur(s) imprévue(s), sans arrêt de l'application", survived.text)
        // an unknown value is left out rather than guessed
        assertTrue(HealthCenter.lines(good.copy(batteryOptimized = null, notificationsAllowed = null)).none { it.id == "battery" || it.id == "permissions" })
        // disabled networks: said, never red
        val off = HealthCenter.lines(good.copy(btOn = false, emuleOn = false))
        assertTrue(off.first { it.id == "bittorrent" }.text == "Désactivé" && off.none { it.id == "ports" })
    }

    @Test fun oa51RepairEverythingRunsOnlyTheSafeListAndChangesNoSetting() {
        assertTrue(HealthCenter.repairs(good).isEmpty())
        // networks stopped: started (it starts eMule too, not asked twice)
        val start = HealthPoint("start", HealthLevel.FIX, "eMule", "arrêté", action = HealthAction.START)
        val stopped = good.copy(bt = BtReach.Level.STOPPED, networksStarted = false, emulePoints = listOf(start))
        assertEquals(listOf(Repair.START_NETWORKS), HealthCenter.repairs(stopped))
        // eMule's fixes that are repairs; those that change a setting or ask an outside service are not
        val points = HealthAction.entries.map { HealthPoint(it.name, HealthLevel.FIX, it.name, "", action = it) }
        val running = HealthCenter.repairs(good.copy(emulePoints = points.filter { it.action != HealthAction.START }))
        assertEquals(
            listOf(Repair.EMULE_RECONNECT, Repair.EMULE_RETRY_PORTS, Repair.EMULE_SERVER_LIST, Repair.EMULE_RELOAD_KAD, Repair.EMULE_IP_FILTER),
            running,
        )
        // while eMule is being started, the fixes that need it running wait for the next reading
        assertEquals(listOf(Repair.EMULE_START, Repair.EMULE_SERVER_LIST, Repair.EMULE_IP_FILTER), HealthCenter.repairs(good.copy(emulePoints = points)))
        val allStopped = HealthCenter.repairs(good.copy(bt = BtReach.Level.STOPPED, networksStarted = false, emulePoints = points))
        assertEquals(listOf(Repair.START_NETWORKS, Repair.EMULE_SERVER_LIST, Repair.EMULE_IP_FILTER), allStopped)
        // a good point is not repaired
        assertTrue(HealthCenter.repairs(good.copy(emulePoints = listOf(start.copy(level = HealthLevel.GOOD)))).isEmpty())
        // the list is shown before anything runs; the run only calls the repairs the app already has
        val screen = src("ui/HealthCenterScreen.kt")
        val dialog = screen.substringAfter("if (asking) {").substringBefore("\n    }\n")
        assertTrue(dialog.contains("RepairDialog(repairs, { asking = false }) {") && dialog.contains("vm.runRepairs(repairs)"))
        assertFalse("rien ne tourne avant « Réparer »", screen.substringBefore("if (asking) {").contains("runRepairs"))
        val run = src("MainViewModel.kt").substringAfter("fun runRepairs(").substringBefore("\n    }\n")
        assertFalse("aucun réglage changé", run.contains("update {") || run.contains("updateEmule") || run.contains("updateBt"))
        listOf("ALLOW_MOBILE", "ENABLE_UPLOAD", "RECOMMENDED", "TEST_PORTS").forEach { assertFalse(it, run.contains("HealthAction.$it")) }
    }

    @Test fun oa52TheDiagnosticPartAndTheOldRoutes() {
        assertEquals(PageRegistry.Place(PageRegistry.Host.SETTINGS), PageRegistry.resolve("sante")!!.target)
        listOf("diagnostic", "journal", "crashes", "health", "bug", "keepalive").forEach { r ->
            val p = PageRegistry.resolve(r)!!
            assertEquals(r, PageRegistry.Place(PageRegistry.Host.HEALTH, "Diagnostic"), p.target)
            assertEquals(r, p.target, p.now)
        }
        val screen = src("ui/HealthCenterScreen.kt")
        assertTrue(screen.contains("{ open(\"diagnostic\") }") && screen.contains("{ open(\"keepalive\") }"))
        // one place: the two entries left the Application part of Réglages, the Centre is at its top
        val settings = src("ui/SettingsScreen.kt")
        assertFalse(settings.contains("{ open(\"keepalive\") }"))
        val list = settings.substringAfter("return@LazyColumn")
        assertTrue(list.indexOf("{ open(\"sante\") }") in 1 until list.indexOf("Entry(ALL_NETWORKS_TITLE, ALL_NETWORKS_SUMMARY) { open(\"allnetworks\") }"))
        assertTrue(settings.contains("\"sante\" -> HealthCenterScreen(vm)"))
    }

    @Test fun oa53RefreshedOnlyWhenShownTheAccueilAndTheMark() {
        val screen = src("ui/HealthCenterScreen.kt")
        assertTrue(screen.contains("WhileVisible {") && screen.contains("delay(REFRESH_MS)"))
        // nothing outside the phone is asked: no port test, no clock check
        listOf("testPorts", "emuleClockSkew", "TEST_PORTS").forEach { assertFalse(it, screen.contains(it)) }
        assertTrue(screen.contains("LaunchedEffect(worst, summary) { vm.setHealth(worst, summary) }"))
        // nothing is published before the first reading (an empty one would say « tout va bien »)
        assertTrue(screen.contains("mutableStateOf<HealthReading?>(null)") && screen.contains("if (now == null) {"))
        // away from the page, the card and the mark are read again every minute while the app is on screen
        val watch = screen.substringAfter("fun HealthWatch(").substringBefore("\n}\n")
        assertTrue(watch.contains("WhileVisible {") && watch.contains("vm.setHealth(") && watch.contains("delay(WATCH_MS)"))
        assertTrue(src("MainActivity.kt").contains("fr.lillite.partage.ui.HealthWatch(vm)"))
        // OA-18: the Accueil's « Réseaux » card opens the Centre and shows its summary
        val home = src("ui/HomeScreen.kt")
        assertTrue(home.contains("""HomeCard("Réseaux", { vm.openSettings("sante") })""") && home.contains("h.summary"))
        // the « Démarrer les réseaux » button stays in the card
        assertTrue(home.substringAfter("HomeCard(\"Réseaux\"").substringBefore("HomeCard(").contains("vm.startNetworks()"))
        // a red line marks Réglages
        assertTrue(src("MainActivity.kt").contains("Tabs.SETTINGS -> if (health?.light == fr.lillite.partage.health.HealthCenter.Light.RED) 1 else 0"))
    }

    /** PN-3, PN-4: a backup that fails, or a restore that left something out, is in the table until it is over. */
    @Test fun theBackupsThatFailAreInTheTable() {
        val failing = fr.lillite.partage.core.backup.BackupState(error = "dossier absent", missing = listOf("fichiers/a.json"))
        val on = good.copy(backupOn = true, backup = failing)
        assertEquals(Light.RED, line(on, "backup").light)
        assertEquals("dossier absent", line(on, "backup").why)
        assertNotNull(PageRegistry.resolve(line(on, "backup").route!!))
        val off = line(on.copy(backupOn = false), "backup")
        assertEquals(Light.ORANGE, off.light)
        assertTrue(off.why, "a.json" in off.why)
        val waiting = line(good.copy(backup = fr.lillite.partage.core.backup.BackupState(waiting = true)), "backup")
        assertEquals("la restauration pas finie se voit sans notification", Light.ORANGE, waiting.light)
        val fine = good.copy(backup = fr.lillite.partage.core.backup.BackupState())
        assertTrue(HealthCenter.lines(fine).none { it.id == "backup" })
        assertEquals(Light.GREEN, line(fine.copy(backupOn = true), "backup").light)
    }

    /** PN-25, PN-28: a passage to end, a base to repair: said while it lasts, each with its page. */
    @Test fun aCutPassageAndADamagedBaseAreSaid() {
        assertTrue(HealthCenter.lines(good).none { it.id == "passage" || it.id == "repair" })
        val bad = good.copy(passage = 5, toRepair = listOf("dht-index.db"))
        assertEquals(HealthCenter.Light.ORANGE to "passage", line(bad, "passage").let { it.light to it.route })
        assertTrue("dht-index.db" in line(bad, "repair").text)
        listOf("passage", "fullbackup").forEach { assertTrue(it, fr.lillite.partage.nav.PageRegistry.resolve(it) != null) }
    }

    /** PN-6, PN-8, PN-14: a damaged file or a folder out of reach is in the table, and only then. */
    @Test fun damagedFilesAndFoldersOutOfReachAreSaid() {
        assertTrue(HealthCenter.lines(good).none { it.id == "damaged" || it.id == "folders" })
        val bad = good.copy(damaged = listOf("flux.db"), folders = listOf(fr.lillite.partage.files.FolderChoice.Problem("eMule", "/storage/carte", "/appli")))
        listOf("damaged" to "flux.db", "folders" to "/storage/carte").forEach { (id, said) ->
            assertEquals(Light.ORANGE, line(bad, id).light)
            assertTrue(said in line(bad, id).text)
            assertNotNull(PageRegistry.resolve(line(bad, id).route!!))
        }
    }

    @Test fun pn23AndCm3SayWhatIsWrongOnlyWhenItIs() {
        assertTrue(HealthCenter.lines(good).none { it.id == "internet" || it.id == "exposed" })
        val net = line(good.copy(internet = fr.lillite.partage.core.net.NoInternet.LOGIN), "internet")
        assertEquals(Light.RED, net.light)
        assertEquals("Connecté, mais sans Internet", net.text)
        assertTrue("page" in net.why)
        val shared = line(good.copy(exposed = 3), "exposed")
        assertEquals(Light.ORANGE, shared.light)
        assertTrue("3" in shared.text)
        assertNotNull(PageRegistry.resolve(shared.route!!))
    }

    @Test fun pn29SaysInOneLineWhatGoesOnAndWhatWaits() {
        val states = List(12) { fr.lillite.partage.core.TransferState.DOWNLOADING } + fr.lillite.partage.core.TransferState.ERROR
        val r = fr.lillite.partage.core.ResumeReport.of(fr.lillite.partage.core.ResumeReport.Cause.CRASH, 0, states, started = true, online = true, careful = 2, held = 0)
        assertEquals("Après un plantage : transferts repris 12, en pause par prudence après deux plantages 2, en erreur 1", ResumeNotice.text(r))
    }

    /** LH-11 (plan 4.9): Tribler has its line, only when switched on with BitTorrent, at its page. */
    @Test fun lh11TriblerLine() {
        // plurals are not in the French texts of the tests: « %1$d pairs » read back as is
        fr.lillite.partage.i18n.AppText.pluralsForTests = { _, n, args -> "En marche : ${args.firstOrNull() ?: n} " + if (n == 1) "pair" else "pairs" }
        try {
            lh11TriblerLines()
        } finally {
            fr.lillite.partage.i18n.AppText.pluralsForTests = null
        }
    }

    private fun lh11TriblerLines() {
        assertTrue("off: no line", HealthCenter.lines(good).none { it.id == "tribler" })
        assertTrue("BitTorrent off: no line", HealthCenter.lines(good.copy(btOn = false, triblerOn = true)).none { it.id == "tribler" })
        val on = good.copy(triblerOn = true)
        fun status(peers: Int) = fr.lillite.partage.tribler.TriblerView(fr.lillite.partage.tribler.TriblerNode.Status(true, 7760, peers, 10, 0, 0), null)
        val ids = HealthCenter.lines(on.copy(tribler = status(12))).map { it.id }
        assertEquals("right after BitTorrent", ids.indexOf("bittorrent") + 1, ids.indexOf("tribler"))
        val running = line(on.copy(tribler = status(12)), "tribler")
        assertEquals(Light.GREEN, running.light)
        assertTrue(running.text, "12" in running.text)
        assertNotNull(PageRegistry.resolve(running.route!!))
        assertEquals(Light.ORANGE, line(on.copy(tribler = status(0)), "tribler").light)
        assertEquals("not read yet", Light.ORANGE, line(on, "tribler").light)
        assertEquals("starting", Light.ORANGE, line(on.copy(tribler = fr.lillite.partage.tribler.TriblerView(null, null)), "tribler").light)
        fun stopped(kind: fr.lillite.partage.tribler.TriblerStopKind) =
            line(on.copy(tribler = fr.lillite.partage.tribler.TriblerView(null, fr.lillite.partage.tribler.TriblerBlock(kind, "pourquoi $kind"))), "tribler")
        listOf(fr.lillite.partage.tribler.TriblerStopKind.NO_IPV4, fr.lillite.partage.tribler.TriblerStopKind.PORT_BUSY).forEach {
            assertEquals(it.name, Light.RED, stopped(it).light)
        }
        listOf(fr.lillite.partage.tribler.TriblerStopKind.NO_INTERFACE, fr.lillite.partage.tribler.TriblerStopKind.KILL_SWITCH).forEach {
            assertEquals(it.name, Light.ORANGE, stopped(it).light)
        }
        assertEquals("a choice of the user: nothing to fix", Light.GREEN, stopped(fr.lillite.partage.tribler.TriblerStopKind.SETTINGS).light)
        // BitTorrent starting or stopped: its own line says it; Tribler only waits
        val bt = stopped(fr.lillite.partage.tribler.TriblerStopKind.BT_STOPPED)
        assertEquals(Light.ORANGE, bt.light)
        assertEquals("Démarrage en cours", bt.text)
        // the reason is the app's own words in its language, never the engine's log text
        fr.lillite.partage.tribler.TriblerStopKind.entries.forEach { assertTrue(it.name, "pourquoi" !in stopped(it).why) }
        assertTrue(src("health/HealthCenter.kt").contains("fr.lillite.partage.ui.triblerStopWords(b)"))
        // the screen reads the switch and the node itself
        val screen = src("ui/HealthCenterScreen.kt")
        assertTrue(screen.contains("triblerOn = runCatching { vm.btSettings().tribler }") && screen.contains("tribler = runCatching { vm.engines.triblerView() }"))
    }

    /** LH-17 (plan 4.9): the rates of the anonymous torrents are shown beside the tunnels. */
    @Test fun lh17AnonymousRatesShown() {
        val section = src("ui/TriblerSection.kt")
        assertTrue(section.contains("vm.bt.anonymousRates()"))
        assertTrue(section.contains("tribler-debit-anonyme"))
    }
}
