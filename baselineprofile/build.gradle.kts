// Mesure des performances (Macrobenchmark) et production du profil de démarrage (Baseline Profile).
// Ce module ne contient que des tests : il pilote la version optimisée de l'appli sur un
// Android (l'émulateur de la CI, workflow performances.yml) et n'entre jamais dans l'APK.
plugins {
    alias(libs.plugins.android.test)
    alias(libs.plugins.baselineprofile)
}

android {
    namespace = "fr.lillite.partage.baselineprofile"
    compileSdk { version = release(37) { minorApiLevel = 1 } }

    defaultConfig {
        // Le profil de démarrage s'enregistre à partir d'Android 9.
        minSdk = 28
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // La CI mesure sur un émulateur : les chiffres servent à comparer deux versions entre elles,
        // pas à donner la vitesse réelle d'un téléphone.
        testInstrumentationRunnerArguments["androidx.benchmark.suppressErrors"] = "EMULATOR"
    }

    targetProjectPath = ":app"

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

// L'émulateur est lancé par la CI : on l'utilise tel quel.
baselineProfile {
    useConnectedDevices = true
}

dependencies {
    implementation(libs.androidx.test.ext.junit)
    implementation(libs.uiautomator)
    implementation(libs.benchmark.macro)
}
