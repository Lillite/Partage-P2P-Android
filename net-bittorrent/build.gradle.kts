// BitTorrent through libtorrent-rasterbar (C++), reached from Kotlin via libtorrent4j.
// Since Dec. 2026 both sides are built from source: the Java bindings are :third-party:libtorrent4j
// and libtorrent4j.so comes from native/build-native.sh (CI: .github/workflows/moteur-natif.yml),
// because the Maven Central packages stayed on a libtorrent snapshot older than 2.1.0.
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.test.retry)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "fr.lillite.partage.bittorrent"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig { minSdk = 28 }
    // native/out/jniLibs/<abi>/libtorrent4j.so, from native/build-native.sh android-*
    sourceSets.getByName("main").jniLibs.srcDir(rootProject.file("native/out/jniLibs"))
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

// JVM tests load the desktop (x86-64 Linux) build of the same libtorrent.
val desktopNative = rootProject.file("native/out/linux-x86_64/libtorrent4j.so")
android.testOptions.unitTests.all {
    it.doFirst {
        check(desktopNative.isFile) {
            "Moteur natif absent : lancer native/build-native.sh linux-x86_64 (voir native/README.md)"
        }
    }
    it.inputs.files(desktopNative).withPropertyName("desktopNative")
    it.systemProperty("libtorrent4j.jni.path", desktopNative.absolutePath)
    it.systemProperty("i2psnark.classes", rootProject.file("build/i2psnark/classes").absolutePath)
    it.systemProperty("biglybt.classes", rootProject.file("build/biglybt/classes").absolutePath)
    // Bench of the networks (MesuresReseauxTest): the built-in I2P router, built beside libtorrent4j.so
    it.systemProperty("i2pd4j.jni.path", desktopNative.parentFile.resolve("libi2pd4j.so").absolutePath)
    it.systemProperty("qbtapi.python", rootProject.file("build/qbittorrent-api/venv/bin/python").absolutePath)
    // LH-14 (AnonymousDownloadTest): Tribler's tunnel engine (libpartagetunnels.so, beside libtorrent4j.so)
    // and the three py-ipv8 tunnel nodes that net-tribler/interop/tunnels.sh prepares
    it.systemProperty("java.library.path", desktopNative.parentFile.absolutePath)
    it.systemProperty("tribler.interop", rootProject.file("net-tribler/interop").absolutePath)
    for (p in listOf("tribler.python", "tribler.pyipv8", "tunnels.log")) System.getProperty(p)?.let { v -> it.systemProperty(p, v) }
    // LE-28..LE-34: Playwright and axe-core from interop/webui-browser.sh; the captures where CI collects them
    it.systemProperty("webui.tests", project.file("webui-tests").absolutePath)
    it.systemProperty("webui.require", (findProperty("webui.require") as String?) ?: "false")
    it.systemProperty("webui.captures", (findProperty("webui.captures") as String?) ?: layout.buildDirectory.dir("captures-page-web").get().asFile.absolutePath)
    // If the native library crashes, say which test was running and keep the JVM crash report.
    it.jvmArgs("-XX:ErrorFile=${rootDir}/build/hs_err/hs_err_pid%p.log")
    // libtorrent (try_signal, for its memory-mapped disk I/O) installs a SIGSEGV/SIGBUS handler
    // that does not chain: a fault it does not own resets the default action and kills the
    // process. The JVM uses SIGSEGV itself (null checks, safepoints), which made the test JVM
    // die at random with exit code 139 and no crash report. libjsig keeps the JVM's handler first
    // and chains to libtorrent's. On Android, ART's sigchain does the same for the app.
    val jsig = File(System.getProperty("java.home"), "lib/libjsig.so")
    // Robot AddressSanitizer (asan.yml) : PARTAGE_ASAN_PRELOAD (libasan puis libstdc++) passe avant
    // libjsig, sinon le détecteur n'est pas le premier chargé ; ASAN_OPTIONS vient de l'environnement.
    val asanPreload = System.getenv("PARTAGE_ASAN_PRELOAD")?.takeIf { p -> p.isNotBlank() }
    listOfNotNull(asanPreload, jsig.takeIf { f -> f.isFile }?.absolutePath)
        .takeIf { l -> l.isNotEmpty() }?.let { l -> it.environment("LD_PRELOAD", l.joinToString(":")) }
    // Sous le détecteur : ramasse-miettes série avec une jeune génération minuscule, qui passe sans
    // arrêt et révèle un objet natif libéré trop tôt côté Java (mesuré par le fil de la vitesse).
    if (asanPreload != null) it.jvmArgs("-XX:+UseSerialGC", "-Xmn2m")
    // Speed benches (VT-M1): never taken as « up to date », a speed not measured says nothing
    if (System.getenv("BANCS_VITESSE") == "1" || System.getenv("BANCS_COMPARAISON") == "1") it.outputs.upToDateWhen { false }
    it.testLogging { events("started", "passed", "failed", "skipped"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL; showStandardStreams = true }
}

// The throughput tests here push gigabits through the loopback and load every core; aMule
// 2.3.3 stops reading a connection under that load (see net-ed2k's AmuleStallWatch), which
// failed the eD2k interoperability tests when both ran at once. Ours wait for them.
tasks.withType<Test>().configureEach {
    rootProject.findProject(":net-ed2k")?.let { ed2k -> mustRunAfter(ed2k.tasks.withType<Test>()) }
}

dependencies {
    api(project(":core"))
    api(project(":third-party:libtorrent4j"))
    implementation(libs.coroutines.android)
    implementation(libs.serialization.json)
    // LF-18: ECDSA on prime192v2, the curve of BiglyBT's chat keys (Android and the JVM have no such curve)
    implementation(libs.bouncycastle.prov)
    testImplementation(libs.junit)
    // LE-43: the remote-client code of the app drives this API, as it drives qBittorrent
    testImplementation(project(":search"))
    testImplementation(libs.coroutines.test)
    // LH-14: the anonymous download test drives the real tunnels of Tribler (pure Kotlin module)
    testImplementation(project(":net-tribler"))
    // i2psnark's DHT, compiled by interop/i2psnark.sh, runs on I2P's core library
    testImplementation(libs.i2p.core)
    // Bench of the networks (MesuresReseauxTest) starts the app's own I2P router
    testImplementation(project(":net-i2p"))
    // RS-94: the DHT index on disk (core's SQLite) opens in the unit tests, which run on the computer's
    // JVM: SQLite's JVM build carries the computer's native library, the Android one only Android's
    testRuntimeOnly("androidx.sqlite:sqlite-bundled-jvm:${libs.versions.sqlite.bundled.get()}")
    testRuntimeOnly("androidx.sqlite:sqlite-jvm:${libs.versions.sqlite.bundled.get()}")
}

// RS-94: the Android builds of SQLite left out of the unit tests only (the app keeps them): the JVM ones above
configurations.matching { it.name.endsWith("UnitTestRuntimeClasspath") }.configureEach {
    exclude(group = "androidx.sqlite", module = "sqlite-bundled-android")
    exclude(group = "androidx.sqlite", module = "sqlite-android")
}

// Un test en échec est relancé jusqu'à 2 fois, seulement pour le diagnostic : le rapport dit s'il
// échoue à chaque fois ou par intermittence. Dans les deux cas la compilation reste en échec
// (failOnPassedAfterRetry) : un échec intermittent est un vrai problème à corriger, jamais caché.
// Seule exception : un test inscrit dans config/tests-instables.txt avec le ticket de sa cause,
// accepté après UN échec et toujours signalé (contrôle commun dans build.gradle.kts, à la racine).
tasks.withType<Test>().configureEach {
    retry {
        maxRetries.set(2)
        maxFailures.set(5)
        failOnPassedAfterRetry.set(true)
        // la comparaison du lundi (VT-M5) dure plusieurs minutes et ne refuse rien
        filter { excludeClasses.add("fr.lillite.partage.bittorrent.Comparaison*") }
    }
}
