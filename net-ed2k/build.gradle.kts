// eD2k servers + Kad, in-process, on top of the vendored jed2k engine.
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.test.retry)
}

android {
    namespace = "fr.lillite.partage.ed2k"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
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
}

// Les tests d'interopérabilité (aMule, vrais sockets, VPN) dépendent du temps : sur une CI chargée,
// l'un d'eux échoue parfois sans bogue. Un test en échec est relancé jusqu'à 2 fois ; il reste
// signalé comme instable dans le rapport, et un vrai bogue (échec à chaque essai) fait toujours échouer.
tasks.withType<Test>().configureEach {
    retry {
        maxRetries.set(2)
        maxFailures.set(5)
        failOnPassedAfterRetry.set(false)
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
