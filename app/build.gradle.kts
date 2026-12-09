plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    // Profil de démarrage (Baseline Profile) produit par le module :baselineprofile.
    alias(libs.plugins.baselineprofile)
}

// Numéro d'exécution de la CI (GITHUB_RUN_NUMBER) : il ne fait que monter, donc chaque APK
// publié a un versionCode plus grand que le précédent et Android accepte la mise à jour.
// Attention : renommer ou recréer le workflow build.yml remettrait ce compteur à 1.
val ciBuild: Int? = providers.environmentVariable("GITHUB_RUN_NUMBER").orNull?.toIntOrNull()

// Clé de signature fixe de l'appli, fournie par la CI depuis les secrets GitHub
// (voir .github/workflows/cle-signature.yml). Sans elle (compilation locale, PR d'un fork),
// Gradle signe avec la clé de débogage de la machine, différente partout : ces APK-là
// ne s'installent pas par-dessus ceux des Releases.
val keystorePath: String? = providers.environmentVariable("PARTAGE_KEYSTORE").orNull?.takeIf { file(it).isFile }

android {
    namespace = "fr.lillite.partage"
    compileSdk { version = release(37) { minorApiLevel = 1 } }

    defaultConfig {
        applicationId = "fr.lillite.partage"
        // Android 9 minimum : le moteur BitTorrent (libtorrent4j) appelle aligned_alloc, absent
        // avant Android 9 ; sur Android 8 l'appli plantait au lancement (trouvé par le test « singe »).
        minSdk = 28
        // Tests sur Android (workflow tests-android.yml) : lanceur qui surveille aussi les fuites de mémoire.
        testInstrumentationRunner = "fr.lillite.partage.PartageTestRunner"
        // Chaque test démarre l'appli à neuf, données effacées : un test n'influence pas le suivant.
        testInstrumentationRunnerArguments["clearPackageData"] = "true"
        targetSdk = 37
        versionCode = ciBuild?.let { 1000 + it } ?: 100
        versionName = "1.0.0-alpha1"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }

    signingConfigs {
        if (keystorePath != null) {
            create("partage") {
                storeFile = file(keystorePath)
                storePassword = providers.environmentVariable("PARTAGE_KEYSTORE_PASSWORD").get()
                keyAlias = providers.environmentVariable("PARTAGE_KEY_ALIAS").get()
                keyPassword = providers.environmentVariable("PARTAGE_KEYSTORE_PASSWORD").get()
            }
        }
    }

    buildTypes {
        debug {
            if (keystorePath != null) signingConfig = signingConfigs.getByName("partage")
            ciBuild?.let { versionNameSuffix = "+build.$it" }
        }
        release {
            // Sans la clé (mesures de performances en CI, compilation locale) : clé de débogage,
            // pour que la version optimisée puisse quand même s'installer sur l'émulateur.
            signingConfig = signingConfigs.getByName(if (keystorePath != null) "partage" else "debug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    // One APK per processor family keeps each download small.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    testOptions {
        execution = "ANDROIDX_TEST_ORCHESTRATOR"
        animationsDisabled = true
    }
    // Android Lint : rapport SARIF envoyé à l'onglet Security par la CI (lint.yml), sans bloquer la compilation.
    lint {
        sarifReport = true
        abortOnError = false
        checkDependencies = true
    }
    packaging {
        resources.excludes += setOf("META-INF/*.kotlin_module", "META-INF/versions/9/OSGI-INF/MANIFEST.MF")
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":search"))
    implementation(project(":net-bittorrent"))
    implementation(project(":net-ed2k"))

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.service)
    implementation(libs.core.ktx)
    implementation(libs.coroutines.android)
    implementation(libs.serialization.json)
    implementation(libs.slf4j.nop)
    // QR codes of ed2k links (Détails › Liens)
    implementation(libs.zxing.core)

    // Installe le profil de démarrage au premier lancement, même hors Play Store (APK installé à la main).
    implementation(libs.profileinstaller)
    baselineProfile(project(":baselineprofile"))

    testImplementation(libs.junit)

    // Tests sur Android (émulateur de la CI) : écrans Compose, liens, fuites de mémoire.
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.leakcanary.instrumentation)
    androidTestUtil(libs.androidx.test.orchestrator)
}
