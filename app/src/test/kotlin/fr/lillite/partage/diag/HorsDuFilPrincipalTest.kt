package fr.lillite.partage.diag

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * PF-C15 : les lectures et écritures de fichiers que StrictMode signalait sur le fil principal
 * (journal du mainteneur, builds 225 à 758) passent par un fil d'entrée-sortie.
 */
class HorsDuFilPrincipalTest {
    private fun source(chemin: String) = File(chemin).readText()

    private fun autour(texte: String, repere: String, apres: Int = 600): String {
        val i = texte.indexOf(repere)
        assertTrue("repère absent : $repere", i >= 0)
        return texte.substring(i, minOf(texte.length, i + apres))
    }

    @Test fun rapportsNonVusLusHorsDuFilPrincipal() {
        val init = autour(source("src/main/kotlin/fr/lillite/partage/MainViewModel.kt"), "app.crashes.unseen()", 10)
        val bloc = source("src/main/kotlin/fr/lillite/partage/MainViewModel.kt").substringBefore("app.crashes.unseen()").takeLast(200)
        assertTrue(init.isNotEmpty() && "Dispatchers.IO" in bloc)
    }

    @Test fun definitionsDesSitesLuesDAvance() {
        assertTrue("engines.sites.warm()" in autour(source("src/main/kotlin/fr/lillite/partage/PartageApp.kt"), "io.launch { runCatching { engines.sites.warm()", 60))
    }

    @Test fun miseAJourLueHorsDuFilPrincipal() {
        assertTrue("withContext(Dispatchers.IO) { askOnOpen() }" in source("src/main/kotlin/fr/lillite/partage/update/Updater.kt"))
    }

    @Test fun resumeDesHeuresCalmesHorsDuFilPrincipal() {
        val bloc = autour(source("src/main/kotlin/fr/lillite/partage/TransferService.kt"), "summarizing.compareAndSet(false, true)", 200)
        assertTrue("app.io.launch" in bloc && "QuietHours.summaryIfDue" in bloc)
    }

    // Page « Journal, plantages et rapports » (PR 93) : elle remplace l'ancien CrashScreen et lit déjà
    // ses fichiers hors du fil principal ; ces deux contrôles gardent ce gain.
    @Test fun rapportsDePlantageLusHorsDuFilPrincipal() {
        val page = source("src/main/kotlin/fr/lillite/partage/ui/DiagnosticHub.kt")
        assertTrue("withContext(Dispatchers.IO) { crashRows(vm) }" in page)
        assertTrue("withContext(Dispatchers.IO) { vm.crashes.markSeen() }" in source("src/main/kotlin/fr/lillite/partage/ui/DiagnosticCrashes.kt"))
    }

    @Test fun fichierDeDiagnosticEcritHorsDuFilPrincipal() {
        val page = source("src/main/kotlin/fr/lillite/partage/ui/DiagnosticHub.kt")
        assertTrue("withContext(Dispatchers.IO) { export.outgoing(r) }" in page)
        assertTrue("withContext(Dispatchers.IO) { export.prepare(choice()) }" in page)
    }

    /** PF-D1 : StrictMode surveille aussi la construction des moteurs (posé avant Engines). */
    @Test fun strictModeAvantLesMoteurs() {
        val app = source("src/main/kotlin/fr/lillite/partage/PartageApp.kt")
        val pose = app.indexOf("AppWatch.strictModeFor(this, prefs.settings.value.detailedLog)")
        assertTrue(pose >= 0 && pose < app.indexOf("Engines(this, prefs)"))
        assertTrue("AppWatch.strictModeFor(this, it)" in app)
    }

    /** PF-D2 : ni runBlocking ni Thread.sleep dans l'appli, sauf le chien de garde (fil à lui). */
    @Test fun niRunBlockingNiSleepSurLeFilPrincipal() {
        val fichiers = File("src/main/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue(fichiers.size > 50)
        val runBlocking = fichiers.filter { "runBlocking" in it.readText() }.map { it.name }
        assertTrue("runBlocking dans $runBlocking", runBlocking.isEmpty())
        val sleep = fichiers.flatMap { f -> f.readLines().filter { "Thread.sleep(" in it }.map { f.name to it.trim() } }
        assertTrue("Thread.sleep hors du chien de garde : $sleep", sleep.all { (nom, ligne) -> nom == "AppWatch.kt" && ligne.startsWith("sleep = {") })
    }
}
