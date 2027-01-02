// Fuzzing guidé par la couverture (Jazzer) des décodeurs qui lisent ce qui vient du réseau :
// paquets eD2k (serveurs, clients) et Kad de jed2k, liens magnet/ed2k, expressions de recherche,
// trames propres à Partage P2P (messagerie, index partagé), paquets du réseau Tribler (IPv8, LZ4,
// métadonnées, Content Discovery), messages lus par net-ed2k et net-bittorrent, réponses de
// recherche, fichiers .torrent et listes importées. net-ed2k garde aussi son propre FuzzTest :
// annonces Wi-Fi, STUN, annuaire, flux NAT-T.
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

// net-ed2k et net-bittorrent sont des modules Android dont le code n'appelle rien d'Android :
// leurs classes sont prises seules, sans rien de l'appli, et s'exécutent sur une JVM ordinaire.
val modulesAndroid: Configuration = configurations.create("modulesAndroid") {
    isCanBeConsumed = false
    isTransitive = false
}
val classesAndroid: FileCollection = modulesAndroid.incoming.artifactView {
    attributes { attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, "android-classes-jar") }
}.files

dependencies {
    listOf(":net-ed2k", ":net-bittorrent").forEach {
        modulesAndroid(project(mapOf("path" to it, "configuration" to "debugRuntimeElements")))
    }
    testImplementation(classesAndroid)
    testImplementation(project(":third-party:libtorrent4j"))
    testImplementation(project(":search"))
    testImplementation(libs.coroutines.core)
    testImplementation(libs.serialization.json)
    testRuntimeOnly(libs.bouncycastle.prov)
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
    // Sans cette liste, Jazzer n'observe que les classes de ce module : il cherche à l'aveugle
    // dans les lecteurs, qui lui arrivent en .jar.
    systemProperty("jazzer.instrument", "fr.lillite.**,org.dkf.**")
    environment("JAZZER_FUZZ", System.getenv("JAZZER_FUZZ") ?: "")
}

// les fonctions « internal » de ces deux modules, comme dans leurs propres tests
tasks.named<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>("compileTestKotlin") {
    friendPaths.from(classesAndroid)
}
