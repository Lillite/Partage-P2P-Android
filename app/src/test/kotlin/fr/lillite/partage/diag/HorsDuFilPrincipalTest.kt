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
        val init = autour(source("src/main/kotlin/fr/lillite/partage/MainViewModel.kt"), "app.crashes.unseenStops()", 10)
        val bloc = source("src/main/kotlin/fr/lillite/partage/MainViewModel.kt").substringBefore("app.crashes.unseenStops()").takeLast(200)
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
        // JD-33 : préparé par l'appli dans sa portée d'arrière-plan (PartageApp.io), pas par la page
        assertTrue("vm.prepareDiagnostic(choice())" in page)
        val job = source("src/main/kotlin/fr/lillite/partage/diag/DiagnosticJob.kt")
        assertTrue("job = app.io.launch {" in job && "DiagnosticExport(app).prepare(" in job)
        assertTrue("Dispatchers.IO" in source("src/main/kotlin/fr/lillite/partage/PartageApp.kt").substringAfter("val io").substringBefore("\n"))
    }

    /** PF-D1 : StrictMode surveille aussi la construction des moteurs (posé avant Engines). */
    @Test fun strictModeAvantLesMoteurs() {
        val app = source("src/main/kotlin/fr/lillite/partage/PartageApp.kt")
        val pose = app.indexOf("AppWatch.strictModeFor(this, prefs.settings.value.detailedLog)")
        // PN-21 : les moteurs sont construits à leur première lecture, faite après la pose
        assertTrue("Engines(this, prefs, rescue)" in app.substringAfter("val builtEngines = lazy {").substringBefore("val engines"))
        val premiere = app.indexOf("trace(sections.MOTEURS) { engines.hashCode() }")
        assertTrue(pose >= 0 && pose < premiere)
        val avant = app.substringAfter("    private fun start() {").substringBefore("trace(sections.MOTEURS)")
        assertTrue("moteurs lus avant la pose", !Regex("""\bengines\.""").containsMatchIn(avant))
        assertTrue("AppWatch.strictModeFor(this, it)" in app)
    }

    /** PF-D2 : ni runBlocking ni Thread.sleep sur le fil principal : seulement sur un fil à part, dit dans le code. */
    @Test fun niRunBlockingNiSleepSurLeFilPrincipal() {
        val fichiers = File("src/main/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue(fichiers.size > 50)
        // Un runBlocking n'est admis que sur un fil à part, dit juste au-dessus (« own thread ») :
        // celui de libtorrent qui attend le rangement d'un torrent fini (lot 3a), par exemple.
        val runBlocking = fichiers.flatMap { f ->
            val lignes = f.readLines()
            lignes.indices.filter { "runBlocking" in lignes[it] }
                .filterNot { i -> (maxOf(0, i - 3)..i).any { "own thread" in lignes[it] } }
                .map { "${f.name}:${it + 1}" }
        }
        assertTrue("runBlocking sans fil à part dit au-dessus : $runBlocking", runBlocking.isEmpty())
        // Un Thread.sleep n'est admis que dans le chien de garde (son propre fil) ou sur une ligne
        // précédée de « off the main thread » ; seules les lignes fautives sont citées.
        val sleep = fichiers.flatMap { f ->
            val lignes = f.readLines()
            lignes.indices.filter { "Thread.sleep(" in lignes[it] }
                .filterNot { i -> f.name == "AppWatch.kt" && lignes[i].trim().startsWith("sleep = {") }
                .filterNot { i -> (maxOf(0, i - 3)..i).any { "off the main thread" in lignes[it] } }
                .map { "${f.name}:${it + 1}" }
        }
        assertTrue("Thread.sleep sur le fil principal possible : $sleep", sleep.isEmpty())
        // Le redémarrage après restauration attend 1,5 s : chaque appel passe par Dispatchers.IO.
        val redemarrages = fichiers.flatMap { f -> f.readLines().filter { "Backups.restart(" in it }.map { f.name to it.trim() } }
        assertTrue(redemarrages.isNotEmpty())
        assertTrue("Backups.restart hors de Dispatchers.IO : $redemarrages", redemarrages.all { "Dispatchers.IO" in it.second })
    }
}
