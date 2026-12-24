// Fuzzing guidé par la couverture (Jazzer) des décodeurs qui lisent ce qui vient du réseau :
// paquets eD2k (serveurs, clients) et Kad de jed2k, liens magnet/ed2k, expressions de recherche,
// trames propres à Partage P2P (messagerie, index partagé), paquets du réseau Tribler (IPv8, LZ4,
// métadonnées, Content Discovery). Les trames lues dans net-ed2k
// (module Android) sont dans son FuzzTest : annonces Wi-Fi, STUN, annuaire, flux NAT-T.
// Dans `./gradlew test`, chaque cible rejoue seulement son corpus (quelques secondes) ; le robot
// fuzzing.yml la fait chercher pour de bon (JAZZER_FUZZ=1) chaque semaine.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    testImplementation(project(":core"))
    testImplementation(project(":third-party:jed2k"))
    // LH-24: the Tribler decoders and the handlers of Content Discovery
    testImplementation(project(":net-tribler"))
    testImplementation(platform(libs.junit5.bom))
    testImplementation(libs.junit5.jupiter)
    testRuntimeOnly(libs.junit5.launcher)
    testImplementation(libs.jazzer.junit)
}

tasks.test {
    useJUnitPlatform()
    // Jazzer s'attache à la JVM des tests ; son mode fuzzing passe par la variable JAZZER_FUZZ.
    jvmArgs("-XX:+EnableDynamicAgentLoading")
    environment("JAZZER_FUZZ", System.getenv("JAZZER_FUZZ") ?: "")
}
