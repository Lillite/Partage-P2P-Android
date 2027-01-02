import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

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
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        applicationId = "fr.lillite.partage"
        // Android 9 minimum : le moteur BitTorrent (libtorrent4j) appelle aligned_alloc, absent
        // avant Android 9 ; sur Android 8 l'appli plantait au lancement (trouvé par le test « singe »).
        minSdk = 28
        // Tests sur Android (workflow tests-android.yml).
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Chaque test démarre l'appli à neuf, données effacées : un test n'influence pas le suivant.
        testInstrumentationRunnerArguments["clearPackageData"] = "true"
        // Captures d'écran des tests (AF-30) : écrites par TestStorage, rapatriées dans
        // app/build/outputs/connected_android_test_additional_output/.
        testInstrumentationRunnerArguments["useTestStorageService"] = "true"
        targetSdk = 37
        versionCode = ciBuild?.let { 1000 + it } ?: 100
        versionName = providers.gradleProperty("partage.version").get()
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        // Relais des rapports de bug (Cloudflare Worker du mainteneur, dossier relais/) : adresse donnée par la CI
        // (variable du dépôt PARTAGE_RELAIS_URL). Vide : l'appli propose seulement le ticket pré-rempli et le partage.
        val relais = providers.environmentVariable("PARTAGE_RELAIS_URL").orElse(providers.gradleProperty("relaisUrl")).getOrElse("")
        buildConfigField("String", "RELAIS_URL", "\"" + relais.replace("\"", "") + "\"")
        buildConfigField("String", "DEPOT", "\"Lillite/Partage-P2P-Android\"")
        // Mise à jour intégrée : coupée par -PsansMiseAJour (version F-Droid, qui fait ses propres mises à jour).
        // Version optimisée par R8 (vraie seulement pour release) : indiqué dans les rapports (cahier PF-A7).
        buildConfigField("boolean", "OPTIMISEE", "false")
        buildConfigField("boolean", "MISE_A_JOUR", (!providers.gradleProperty("sansMiseAJour").isPresent).toString())
    }

    // Certificates of the built-in I2P router, from native/build-native.sh
    sourceSets.getByName("main").assets.srcDir(rootProject.file("native/out/i2pd-assets"))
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
            // Symboles des bibliothèques natives gardés à part (native-debug-symbols.zip) : les .so de
            // l'APK restent dépouillées, et un plantage natif reste lisible (cahier PF-A8).
            ndk { debugSymbolLevel = "FULL" }
            buildConfigField("boolean", "OPTIMISEE", "true")
            ciBuild?.let { versionNameSuffix = "+build.$it" }
        }
        // PF-A4 : les tests Android sur la version optimisée (R8, non débogable), lancés par
        // parite-optimisee.yml avec -Ppartage.testsOptimises. Copie exacte de release, plus les règles
        // de app/proguard-tests-android.pro : le code du projet et les bibliothèques que l'APK de test
        // partage avec l'appli y sont gardés (R8 ne voit pas les tests). Ce job vérifie donc surtout
        // l'appli non débogable, les ressources réduites et le renommage ; le retrait et l'optimisation
        // par R8 sont vérifiés sur la vraie version publiée (job « parite »). Créé seulement avec la
        // propriété : aucune autre compilation n'a de variante en plus.
        if (providers.gradleProperty("partage.testsOptimises").isPresent) {
            create("optimiseeTests") {
                initWith(getByName("release"))
                matchingFallbacks += "release"
                proguardFile("proguard-tests-android.pro")
                // l'APK de test lui-même passe aussi par R8 : ses propres règles
                testProguardFile("proguard-apk-de-test.pro")
            }
        }
    }
    if (providers.gradleProperty("partage.testsOptimises").isPresent) testBuildType = "optimiseeTests"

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
    buildFeatures { compose = true; buildConfig = true }
    // CF-62: the language is chosen inside the app, so every language stays in an App Bundle too.
    bundle { language { enableSplit = false } }
    testOptions {
        execution = "ANDROIDX_TEST_ORCHESTRATOR"
        animationsDisabled = true
    }
    // Android Lint : rapport SARIF envoyé à l'onglet Security par la CI, où une erreur arrête lint.yml, pas la compilation.
    lint {
        sarifReport = true
        abortOnError = false
        checkDependencies = true
        // vendored Media3 decoder sources: see lint.xml
        lintConfig = file("lint.xml")
    }
    packaging {
        resources.excludes += setOf("META-INF/*.kotlin_module", "META-INF/versions/9/OSGI-INF/MANIFEST.MF")
    }
}

// Index of every setting shown in the app (title, section, summary), read by the universal search
// (CF-58). Built from the screens' sources at each compilation, so it never falls behind them.
abstract class IndexReglages : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    /** Lot L3: the texts of the app (values/strings*.xml, values-en/strings*.xml) a translated screen reads by key. */
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val texts: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun run() {
        val pages = mapOf(
            "EmuleSettingsScreen.kt" to "emule", "NetworksScreen.kt" to "search-sources", "SettingsScreen.kt" to "app",
            "ToolsScreens.kt" to "app", "SitesScreen.kt" to "privatetrackers", "AppearanceScreen.kt" to "display",
        )
        // A text is a literal or, once its screen is translated (lot L3), appText(R.string.key[, args]) or
        // stringResource(R.string.key[, args]); an argument may hold one level of parentheses.
        val str = "(?:\"((?:[^\"\\\\]|\\\\.)*)\"|(?:appText|stringResource)\\(\\s*R\\.string\\.(\\w+)(?:[^()]|\\([^()]*\\))*\\))"
        val call = Regex("\\b(Heading|Switch2|Clickable|Count|Toggle|Entry)\\(\\s*" + str + "(?:\\s*,\\s*" + str + ")?")
        fun clean(t: String) = t.replace(Regex("\\$\\{[^}]*\\}"), "…").replace(Regex("\\$[A-Za-z_][A-Za-z0-9_.]*"), "…")
            .replace("\\n", " ").replace("\\\"", "\"").replace('\t', ' ').trim()
        // The texts of one language: values/ is French, values-en/ English (a key English lacks stays French, as on screen).
        // Read as XML (entities, CDATA, inline tags, comments), then unescaped as Android does.
        fun table(dir: String): Map<String, String> = texts.files.filter { it.parentFile.name == dir }.sortedBy { it.name }
            .flatMap { f ->
                val nodes = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f)
                    .getElementsByTagName("string")
                (0 until nodes.length).map { nodes.item(it) as org.w3c.dom.Element }.map { it.getAttribute("name") to it.textContent }
            }.toMap()
        fun xmlText(t: String) = t.trim().removeSurrounding("\"").replace(Regex("\\s+"), " ").replace("\\'", "'")
            .replace("\\\"", "\"").replace("\\n", " ").replace("\\t", " ")
            .replace("%%", "\u0000").replace(Regex("%(\\d+\\$)?[-#+ 0,(]*\\d*(\\.\\d+)?[sdf]"), "…").replace("\u0000", "%").trim()
        val french = table("values")
        fun index(language: Map<String, String>): String {
            val out = StringBuilder()
            fun text(table: Map<String, String>, literal: String, key: String): String = when {
                key.isEmpty() -> clean(literal)
                else -> xmlText(table[key] ?: french[key] ?: error("indexReglages: R.string.$key is in no values*/strings*.xml"))
            }
            sources.files.sortedBy { it.name }.forEach { f ->
                val page = pages[f.name] ?: return@forEach
                var section = ""
                var sectionFr = ""
                call.findAll(f.readText()).forEach { m ->
                    // Kept or left out by its French text, so both files always hold the same settings.
                    val kept = text(french, m.groupValues[2], m.groupValues[3])
                    if (kept.isEmpty() || kept.startsWith("…")) return@forEach
                    val title = text(language, m.groupValues[2], m.groupValues[3])
                    if (m.groupValues[1] == "Heading") {
                        section = title
                        sectionFr = kept
                    } else {
                        // columns 5 and 6: the French section and title, the same in both files (place and value of a setting)
                        out.append(page).append('\t').append(section).append('\t').append(title).append('\t')
                            .append(text(language, m.groupValues[4], m.groupValues[5])).append('\t')
                            .append(sectionFr).append('\t').append(kept).append('\n')
                    }
                }
            }
            return out.toString()
        }
        val fr = index(french)
        check(fr.isNotEmpty()) { "indexReglages: no setting found, the search would find none" }
        val dir = outputDir.get().asFile
        dir.mkdirs()
        dir.resolve("reglages.tsv").writeText(fr)
        dir.resolve("reglages-en.tsv").writeText(index(french + table("values-en")))
    }
}

val indexReglages = tasks.register<IndexReglages>("indexReglages") {
    sources.from(fileTree("src/main/kotlin/fr/lillite/partage/ui") { include("*.kt") })
    texts.from(fileTree("src/main/res") { include("values/strings*.xml", "values-en/strings*.xml") })
}

// Lot L3: the unit tests read the index the task really made (ReglagesIndexTest), in both languages.
tasks.withType<Test>().configureEach {
    val index = indexReglages.flatMap { it.outputDir }
    inputs.dir(index).withPropertyName("indexReglages").withPathSensitivity(PathSensitivity.RELATIVE)
    doFirst { (this as Test).systemProperty("partage.indexReglages", index.get().asFile.absolutePath) }
}

// « Origines, projets et licences » (DOC-16): the documents of the repository, copied as they are
// at each compilation, so the page in the app always says what docs/ says.
abstract class DocsOrigines : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    /** docs/origines/<FAMILLE>.md: each family of ORIGINES.md, put back in place by Origins.assemble. */
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val families: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    // Erased without following any symbolic link (rule checked by verifier-suppressions.py).
    @OptIn(ExperimentalPathApi::class)
    @TaskAction
    fun run() {
        val dir = outputDir.get().asFile.resolve("documentation")
        dir.toPath().deleteRecursively()
        dir.mkdirs()
        sources.files.forEach { f -> f.copyTo(dir.resolve(f.name), overwrite = true) }
        families.files.forEach { f -> f.copyTo(dir.resolve("origines/${f.name}"), overwrite = true) }
    }
}

val docsOrigines = tasks.register<DocsOrigines>("docsOrigines") {
    // LGPL 2.1 of FFmpeg (lot 6c): its text goes with the APK that carries the library
    sources.from(rootProject.files("docs/ORIGINES.md", "docs/PROJETS.md", "LICENSE", "native/decodeurs/COPYING.LGPLv2.1"))
    families.from(rootProject.fileTree("docs/origines") { include("*.md") })
}

androidComponents {
    onVariants { v ->
        v.sources.assets?.addGeneratedSourceDirectory(indexReglages, IndexReglages::outputDir)
        v.sources.assets?.addGeneratedSourceDirectory(docsOrigines, DocsOrigines::outputDir)
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

// Profil de démarrage (cahier PF-B10) : le code du lancement est aussi rangé en tête du dex, pour
// qu'Android le lise d'un bloc au démarrage (startup profile). Le profil est produit par
// performances.yml et rangé dans src/release/generated/baselineProfiles.
baselineProfile {
    dexLayoutOptimization = true
}

dependencies {
    implementation(project(":core"))
    // RS-98: the zstd decoder of core's list imports, as the Android archive (arm64, armv7, x86_64 kept by abiFilters)
    implementation(libs.zstd.jni) { artifact { type = "aar" } }
    implementation(project(":search"))
    implementation(project(":net-bittorrent"))
    implementation(project(":net-ed2k"))
    implementation(project(":net-i2p"))
    // LH-1..12: the Tribler network (IPv8, Content Discovery), pure Kotlin
    implementation(project(":net-tribler"))
    // Seulement le contrat d'échange avec l'extension RAR (Apache-2.0), jamais l'extension elle-même.
    implementation(project(":extension-rar-contrat"))

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons)
    implementation(libs.activity.compose)
    implementation(libs.androidx.window)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.service)
    implementation(libs.core.ktx)
    implementation(libs.coroutines.android)
    // Cahier LG (lot 6a): the built-in player. ExoPlayer plays (MKV, MP4, WebM, TS, audio), media3-ui
    // draws the picture and the subtitles with their styles, media3-session gives the notification,
    // the headset and lock-screen controls, the inspector reads the facts and the frames of a file
    // without playing it. HLS, DASH, RTSP and the transformer stay out (LG-23: nothing the app uses).
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.media3.session)
    implementation(libs.media3.inspector)
    implementation(libs.media3.inspector.frame)
    // Lot 6c (LG-18): FFmpeg and dav1d decoders, after the phone's own (DefaultRenderersFactory finds them).
    implementation(project(":third-party:media3-decodeurs"))
    // Lot 6c (LG-17): libass for ASS/SSA subtitles; media3-effect named so it stays on our Media3 version.
    implementation(libs.ass.media)
    implementation(libs.media3.effect)
    implementation(libs.coroutines.guava)
    implementation(libs.serialization.json)
    implementation(libs.slf4j.nop)
    // QR codes of ed2k links (Détails › Liens)
    implementation(libs.zxing.core)
    // Cahier AF : couleur d'accent, contraste, couleur tirée d'une image (Kotlin pur, MIT et Apache-2.0)
    implementation(libs.material.color.utilities)
    // App lock (CF-78): fingerprint, face or the phone's code
    implementation(libs.biometric)
    implementation(libs.androidx.webkit)

    // Installe le profil de démarrage au premier lancement, même hors Play Store (APK installé à la main).
    implementation(libs.profileinstaller)
    baselineProfile(project(":baselineprofile"))

    testImplementation(libs.junit)

    // Tests sur Android (émulateur de la CI) : écrans Compose, liens, fuite de l'écran principal.
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    // AC-5 (lot L4): Accessibility Test Framework checks on the main screens
    androidTestImplementation(libs.compose.ui.test.junit4.accessibility)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.storage)
    // LD-39 : un faux site pour les extensions de recherche qBittorrent, sur l'émulateur
    androidTestImplementation(libs.okhttp.mockwebserver)
    // GE-3 (lot L9): a foldable's hinge simulated on the CI emulator (WindowLayoutInfoPublisherRule)
    androidTestImplementation(libs.androidx.window.testing)
    androidTestUtil(libs.androidx.test.orchestrator)
    androidTestUtil(libs.androidx.test.services)
}
