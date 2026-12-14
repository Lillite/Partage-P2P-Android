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
}
