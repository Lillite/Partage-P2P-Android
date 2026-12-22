package fr.lillite.partage.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Cahier performances et fluidité, lot 1 : ce qui garantit que la version optimisée (R8) se
 * comporte comme la version de débogage, et que ses mesures restent branchées.
 * Les tests de Gradle tournent dans le dossier du module (app/).
 */
class VersionOptimiseeTest {
    private val regles = File("proguard-rules.pro").readText()

    /** PF-A2 : chaque règle qui protège une fonction de l'appli est là. */
    @Test fun reglesR8() {
        // Noms des classes seulement : garder les membres empêcherait R8 d'optimiser le code de l'appli.
        assertTrue("-keepnames class fr.lillite.partage.** {" !in regles)
        listOf(
            "-keep class org.libtorrent4j.** { *; }",
            "-keep class fr.lillite.partage.i2p.I2pdNative { *; }",
            "-keep class org.dkf.jed2k.** { *; }",
            "-keepnames class fr.lillite.partage.**",
            "-keepattributes SourceFile,LineNumberTable",
            "-keep class fr.lillite.partage.diag.CoroutineErrors { <init>(); *; }",
            "-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*",
            "-keep class fr.lillite.partage.rar.contrat.** { *; }",
        ).forEach { assertTrue("Règle R8 manquante : $it", it in regles) }
    }

    /** PF-A2 : la classe trouvée par ServiceLoader est bien celle que la règle protège. */
    @Test fun gestionnaireDesCoroutinesProtege() {
        val service = File("src/main/resources/META-INF/services/kotlinx.coroutines.CoroutineExceptionHandler").readText().trim()
        assertEquals("fr.lillite.partage.diag.CoroutineErrors", service)
        assertTrue(service in regles)
    }

    /** PF-A13 : la version optimisée reste mesurable par adb (profileable), sans être débogable. */
    @Test fun versionMesurable() {
        val manifeste = File("src/main/AndroidManifest.xml").readText()
        assertTrue(Regex("""<profileable\s+android:shell="true"""").containsMatchIn(manifeste))
        assertTrue("android:debuggable" !in manifeste)
    }

    /** PF-A8, PF-B10 : symboles natifs à part et dex réorganisé par le profil de démarrage. */
    @Test fun compilationOptimisee() {
        val gradle = File("build.gradle.kts").readText()
        assertTrue("debugSymbolLevel = \"FULL\"" in gradle)
        assertTrue("dexLayoutOptimization = true" in gradle)
        assertTrue("isMinifyEnabled = true" in gradle)
        assertTrue("isShrinkResources = true" in gradle)
    }

    /** PF-A7 : le rapport dit quelle version l'a produit, et où retrouver la correspondance R8. */
    @Test fun genreDeVersion() {
        assertEquals("débogage", ReportContext.buildKind(debuggable = true, optimized = false, versionCode = 1200))
        assertEquals("débogage", ReportContext.buildKind(debuggable = true, optimized = true, versionCode = 1200))
        assertEquals("publiée, optimisée R8 (correspondance : build 1200)", ReportContext.buildKind(false, true, 1200))
        assertEquals("publiée", ReportContext.buildKind(false, false, 1200))
    }

    /** PF-H4 : chaque étape nommée du lancement est mesurée par la CI, sous le même nom. */
    @Test fun etapesMesurees() {
        assertEquals(Sections.ALL.size, Sections.ALL.toSet().size)
        assertTrue(Sections.ALL.all { it.startsWith("Partage.") })
        val mesures = File("../baselineprofile/src/main/kotlin/fr/lillite/partage/baselineprofile/Mesures.kt").readText()
        Sections.ALL.forEach { assertTrue("Étape non mesurée : $it", "\"$it\"" in mesures) }
    }

    /** PF-B1, PF-B2 : froid, tiède et chaud mesurés ; l'affichage complet est signalé à Android. */
    @Test fun demarragesMesures() {
        val mesures = File("../baselineprofile/src/main/kotlin/fr/lillite/partage/baselineprofile/Mesures.kt").readText()
        listOf("StartupMode.COLD", "StartupMode.WARM", "StartupMode.HOT", "TraceSectionMetric", "ITERATIONS = 10")
            .forEach { assertTrue("Mesure absente : $it", it in mesures) }
        val activite = File("src/main/kotlin/fr/lillite/partage/MainActivity.kt").readText()
        assertTrue("ReportDrawnWhen" in activite)
    }

    /** PF-B11 : le parcours du profil fait défiler chaque onglet. */
    @Test fun parcoursComplet() {
        val parcours = File("../baselineprofile/src/main/kotlin/fr/lillite/partage/baselineprofile/Parcours.kt").readText()
        listOf("Accueil", "Flux", "Torrents", "eMule", "Plus", "Réglages", "Recherche de fichiers", "File search", "faireDefiler()").forEach { assertTrue(it in parcours) }
    }

    /** PF-C11, PF-C12 : la barre change d'abord, la page à l'image d'après ; le tout est mesuré. */
    @Test fun changementDOngletEnDeuxImages() {
        val main = File("src/main/kotlin/fr/lillite/partage/MainActivity.kt").readText()
        assertTrue("KeptPages(page)" in main && "Sections.tabChange" in main)
        val mesures = File("../baselineprofile/src/main/kotlin/fr/lillite/partage/baselineprofile/Mesures.kt").readText()
        assertTrue("fun changementOnglet()" in mesures && Sections.ONGLET in mesures)
    }

    /** PF-C14 : la recherche est mesurée (saisie, résultats, défilement). */
    @Test fun rechercheMesuree() {
        val mesures = File("../baselineprofile/src/main/kotlin/fr/lillite/partage/baselineprofile/Mesures.kt").readText()
        val parcours = File("../baselineprofile/src/main/kotlin/fr/lillite/partage/baselineprofile/Parcours.kt").readText()
        assertTrue("fun fluiditeRecherche()" in mesures && "chercher()" in mesures)
        assertTrue("fun MacrobenchmarkScope.chercher()" in parcours && "pressEnter()" in parcours)
    }
}
