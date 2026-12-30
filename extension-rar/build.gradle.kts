// Extension RAR de Partage P2P : un APK séparé qui ouvre les archives RAR, y compris protégées par
// un mot de passe, avec UnRAR de RARLAB (licence UnRAR, voir src/main/assets/licence-unrar.txt).
//
// Frontière de licences : ce module ne dépend d'aucun module de l'appli (GPL-3) et l'appli ne
// dépend pas de lui. Les deux ne partagent que :extension-rar-contrat (Apache-2.0). Notre code ici
// est sous Apache-2.0 (LICENSE de ce dossier). L'échange passe par un service Android lié, entre
// deux applis distinctes.
plugins {
    alias(libs.plugins.android.application)
}

// Même numérotation et même clé que l'appli (voir app/build.gradle.kts) : l'extension n'accepte
// que l'appli signée par la même clé, et l'appli ne propose d'installer qu'une extension signée pareil.
val ciBuild: Int? = providers.environmentVariable("GITHUB_RUN_NUMBER").orNull?.toIntOrNull()
val keystorePath: String? = providers.environmentVariable("PARTAGE_KEYSTORE").orNull?.takeIf { file(it).isFile }

android {
    namespace = "fr.lillite.partage.rar"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    // Fixée ici : la CI l'installe avant Gradle (.github/actions/ndk), avec plusieurs essais.
    ndkVersion = "30.0.16248370"

    defaultConfig {
        applicationId = "fr.lillite.partage.rar"
        minSdk = 26
        targetSdk = 37
        versionCode = ciBuild?.let { 1000 + it } ?: 100
        versionName = providers.gradleProperty("partage.version").get()
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        externalNativeBuild {
            cmake {
                // La source d'UnRAR est téléchargée une seule fois pour toutes les ABI.
                arguments += "-DUNRAR_CACHE_DIR=" + layout.buildDirectory.dir("unrar").get().asFile.absolutePath
                arguments += "-DANDROID_STL=c++_static"
                // Compilation reproductible (cahier RP-3) : aucun chemin de la machine dans la bibliothèque.
                val carte = "-ffile-prefix-map=" + rootDir.absolutePath + "=/partage"
                cFlags += carte
                cppFlags += carte
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            // Installé par la CI avant Gradle avec le NDK (.github/actions/ndk), avec plusieurs essais.
            version = "4.4.5"
        }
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
            if (keystorePath != null) signingConfig = signingConfigs.getByName("partage")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint {
        sarifReport = true
        abortOnError = false
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":extension-rar-contrat"))
}
