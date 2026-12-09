// Contrat d'échange entre Partage P2P et son extension RAR (APK séparé).
// Sous licence Apache-2.0 (voir LICENSE de ce dossier), pour servir des deux côtés :
// dans l'appli (GPL-3) et dans l'extension (notre code Apache-2.0 + UnRAR sous licence RARLAB).
// Rien d'Android ici : seulement des noms et des codes.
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
