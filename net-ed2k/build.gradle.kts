// eD2k servers + Kad, in-process, on top of the vendored jed2k engine.
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.test.retry)
}

android {
    namespace = "fr.lillite.partage.ed2k"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig { minSdk = 28 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    api(project(":core"))
    api(project(":third-party:jed2k"))
    implementation(libs.coroutines.android)
    implementation(libs.serialization.json)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    // RS-137: the eMule index base (core's Ed2kStore) opens in the unit tests, which run on the computer's
    // JVM: SQLite's JVM build carries the computer's native library, the Android one only Android's
    testRuntimeOnly("androidx.sqlite:sqlite-bundled-jvm:${libs.versions.sqlite.bundled.get()}")
    testRuntimeOnly("androidx.sqlite:sqlite-jvm:${libs.versions.sqlite.bundled.get()}")
}

// RS-137: the Android builds of SQLite left out of the unit tests only (the app keeps them): the JVM ones above
configurations.matching { it.name.endsWith("UnitTestRuntimeClasspath") }.configureEach {
    exclude(group = "androidx.sqlite", module = "sqlite-bundled-android")
    exclude(group = "androidx.sqlite", module = "sqlite-android")
}

// Un test en échec est relancé jusqu'à 2 fois, seulement pour le diagnostic : le rapport dit s'il
// échoue à chaque fois ou par intermittence. Dans les deux cas la compilation reste en échec
// (failOnPassedAfterRetry) : un échec intermittent est un vrai problème à corriger, jamais caché.
// Seule exception : un test inscrit dans config/tests-instables.txt avec le ticket de sa cause,
// accepté après UN échec et toujours signalé (contrôle commun dans build.gradle.kts, à la racine).
// Les tests contre aMule (Amule*) ne sont jamais relancés : leurs causes d'échec intermittent ont
// été corrigées (PR 60, reprises ciblées écrites dans la sortie du test), donc un échec y est un
// vrai problème à corriger.
tasks.withType<Test>().configureEach {
    retry {
        maxRetries.set(2)
        maxFailures.set(5)
        failOnPassedAfterRetry.set(true)
        filter {
            excludeClasses.add("fr.lillite.partage.ed2k.Amule*")
            // le banc sur les vrais réseaux (RS-83) n'est jamais relancé : une heure par passage
            excludeClasses.add("fr.lillite.partage.ed2k.MesuresEmuleTest")
            excludeClasses.add("fr.lillite.partage.ed2k.MesuresRechercheEmuleTest")
            excludeClasses.add("fr.lillite.partage.ed2k.MesuresTableauEmuleTest")
            // les bancs de vitesse (VT-M2) confirment eux-mêmes une baisse par une seconde mesure
            excludeClasses.add("fr.lillite.partage.ed2k.BancVitesse*")
            excludeClasses.add("fr.lillite.partage.ed2k.Comparaison*")
        }
    }
    // Bancs de vitesse : fichiers de 780 Mo gardés en mémoire, résultats dans le journal, jamais « à jour »
    if (System.getenv("BANCS_VITESSE") == "1" || System.getenv("BANCS_COMPARAISON") == "1") {
        maxHeapSize = "2g"
        testLogging.showStandardStreams = true
        outputs.upToDateWhen { false }
    }
    // Le message complet d'un échec (assertion, journal d'aMule joint au message) dans le journal
    // du job : sans lui, un échec seulement vu en CI se résume à « AssertionError at Test.kt:31 »
    // (cas de AmulePortTest, PR 138, 16 déc. 2026), et les artefacts ne sont pas toujours lisibles.
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

// aMule 2.3.3 stops answering under heavy CPU load (see AmuleStallWatch): run alongside the app
// module's Kotlin compilation, its file completion stalled and AmuleSxTest.callsBackLowIdInQueue
// failed in CI (2 runs out of 3, 9 Dec. 2026) while it passes every time alone. The eD2k
// interoperability tests start once the app is compiled and tested.
tasks.withType<Test>().configureEach {
    rootProject.findProject(":app")?.let { app ->
        mustRunAfter(app.tasks.matching { (it.name.startsWith("compile") && it.name.contains("Kotlin")) || it is Test })
    }
}
