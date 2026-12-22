// Contrat d'échange entre Partage P2P et son extension Python (APK séparé, LD-39) : les noms des
// messages et le format des résultats, lus des deux côtés. Rien d'Android ici, donc testé en JVM.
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
    testImplementation(libs.junit)
}
