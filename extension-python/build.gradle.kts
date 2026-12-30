// Extension Python de Partage P2P (LD-39) : un APK séparé qui fait tourner les extensions de
// recherche de qBittorrent (des fichiers Python), avec Python 3.15 embarqué par Chaquopy.
//
// Pourquoi à part : Python pèse une vingtaine de Mo par processeur, et seuls ceux qui veulent ces
// extensions l'installent ; l'extension n'a PAS la permission Internet, donc une extension de
// recherche ne peut rien faire en douce : chaque page passe par l'appli et ses protections.
// Python 3.12 et plus n'existe qu'en 64 bits sur Android (arm64-v8a, x86_64) : les téléphones
// 32 bits ne peuvent pas l'installer, l'appli le dit au lieu de proposer l'installation.
//
// Frontière de licences : comme l'extension RAR, ce module ne dépend d'aucun module de l'appli
// (GPL-3) et l'appli ne dépend pas de lui ; seul :extension-python-contrat (Apache-2.0) est commun.
// Notre code ici est sous Apache-2.0 (LICENSE de ce dossier) ; Python sous licence PSF, Chaquopy
// sous MIT (textes dans src/main/assets).
import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.chaquopy)
}

// Même numérotation et même clé que l'appli (voir app/build.gradle.kts) : l'extension n'accepte
// que l'appli signée par la même clé, et l'appli ne propose d'installer qu'une extension signée pareil.
val ciBuild: Int? = providers.environmentVariable("GITHUB_RUN_NUMBER").orNull?.toIntOrNull()
val keystorePath: String? = providers.environmentVariable("PARTAGE_KEYSTORE").orNull?.takeIf { file(it).isFile }

android {
    namespace = "fr.lillite.partage.python"
    compileSdk { version = release(37) { minorApiLevel = 1 } }

    defaultConfig {
        applicationId = "fr.lillite.partage.python"
        minSdk = 28
        targetSdk = 37
        versionCode = ciBuild?.let { 1000 + it } ?: 100
        versionName = providers.gradleProperty("partage.version").get()
        // Les seuls processeurs de Python 3.15 sur Android (Chaquopy refuse les autres).
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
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

chaquopy {
    defaultConfig {
        // La version la plus récente que Chaquopy publie (17.1.0 et plus). Repli prévu : « 3.14 ».
        version = "3.15"
        // Nos fichiers restent en .py : les compiler demanderait le même Python sur la machine de
        // compilation. La bibliothèque standard, elle, arrive déjà compilée.
        pyc { src = false }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":extension-python-contrat"))
}

// Compilation reproductible (robot « Comparaison des deux compilations ») : deux compilations des
// mêmes sources donnaient deux APK différents.
// - build.json : Chaquopy range les empreintes dans un JSONObject (HashMap), dont l'ordre dépend de
//   l'ordre de lecture du disque ; on le réécrit avec les clés triées.
// - Les .imy (archives ZIP de notre code et des paquets) : leurs en-têtes changeaient d'une machine à
//   l'autre ; on les réécrit avec les entrées triées, une date fixe et aucun champ en plus.
// Contenu et empreintes inchangés : build.json est réécrit APRÈS les .imy, donc ses SHA-1 restent ceux
// des fichiers réellement embarqués (Chaquopy les compare au démarrage pour savoir quoi extraire).
val fixedZipTime = GregorianCalendar(1980, Calendar.FEBRUARY, 1, 0, 0, 0).timeInMillis

fun rezip(file: File) {
    val entries = ZipFile(file).use { z ->
        z.entries().asSequence().map { e -> e.name to (if (e.isDirectory) null else z.getInputStream(e).use { it.readBytes() }) }.toList()
    }.sortedBy { it.first }
    val tmp = File(file.path + ".tmp")
    ZipOutputStream(tmp.outputStream().buffered()).use { out ->
        for ((name, bytes) in entries) {
            val e = ZipEntry(name).apply { time = fixedZipTime }
            if (bytes == null) {
                e.method = ZipEntry.STORED
                e.size = 0
                e.compressedSize = 0
                e.crc = 0
            }
            out.putNextEntry(e)
            bytes?.let { out.write(it) }
            out.closeEntry()
        }
    }
    check(tmp.renameTo(file) || (file.delete() && tmp.renameTo(file))) { "réécriture impossible : $file" }
}

fun sortedJson(v: Any?): Any? = when (v) {
    is Map<*, *> -> sortedMapOf<String, Any?>().apply { v.forEach { (k, x) -> put(k.toString(), sortedJson(x)) } }
    is List<*> -> v.map { sortedJson(it) }
    else -> v
}

tasks.configureEach {
    val n = name
    if (n.startsWith("generate") && (n.endsWith("PythonSourceAssets") || n.endsWith("PythonRequirementsAssets"))) {
        doLast { outputs.files.asFileTree.matching { include("**/*.imy") }.forEach(::rezip) }
    }
    if (n.startsWith("generate") && n.endsWith("PythonBuildAssets")) {
        doLast {
            outputs.files.asFileTree.matching { include("**/build.json") }.forEach { f ->
                val json = JsonSlurper().parse(f)
                f.writeText(JsonOutput.prettyPrint(JsonOutput.toJson(sortedJson(json))) + "\n")
            }
        }
    }
}
