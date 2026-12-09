// BitTorrent through libtorrent-rasterbar (C++), reached from Kotlin via libtorrent4j.
// libtorrent4j is kept over jlibtorrent: it is on Maven Central (no access token needed
// to build) and wraps the newer libtorrent branch (WebTorrent, BEP 51 sampling, pread disk I/O).
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.test.retry)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "fr.lillite.partage.bittorrent"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig { minSdk = 28 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

// JVM tests load the desktop (x86-64 Linux) libtorrent from the libtorrent4j-linux jar.
val desktopNative = configurations.create("desktopNative")
dependencies { desktopNative(libs.libtorrent4j.linux) }
val extractDesktopNative = tasks.register<Sync>("extractDesktopNative") {
    from({ desktopNative.map { zipTree(it) } }) { include("lib/x86_64/libtorrent4j.so") }
    into(layout.buildDirectory.dir("desktop-native"))
}
android.testOptions.unitTests.all {
    it.dependsOn(extractDesktopNative)
    it.systemProperty("libtorrent4j.jni.path", layout.buildDirectory.file("desktop-native/lib/x86_64/libtorrent4j.so").get().asFile.absolutePath)
    // If the native library crashes, say which test was running and keep the JVM crash report.
    it.jvmArgs("-XX:ErrorFile=${rootDir}/build/hs_err/hs_err_pid%p.log")
    // libtorrent (try_signal, for its memory-mapped disk I/O) installs a SIGSEGV/SIGBUS handler
    // that does not chain: a fault it does not own resets the default action and kills the
    // process. The JVM uses SIGSEGV itself (null checks, safepoints), which made the test JVM
    // die at random with exit code 139 and no crash report. libjsig keeps the JVM's handler first
    // and chains to libtorrent's. On Android, ART's sigchain does the same for the app.
    val jsig = File(System.getProperty("java.home"), "lib/libjsig.so")
    if (jsig.isFile) it.environment("LD_PRELOAD", jsig.absolutePath)
    it.testLogging { events("started", "passed", "failed", "skipped"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}

dependencies {
    api(project(":core"))
    api(libs.libtorrent4j)
    implementation(libs.libtorrent4j.arm64)
    implementation(libs.libtorrent4j.arm)
    implementation(libs.libtorrent4j.x64)
    implementation(libs.coroutines.android)
    implementation(libs.serialization.json)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    // Desktop build of the same libtorrent, to run real transfers in JVM tests.
    testImplementation(libs.libtorrent4j.linux)
}

// Les tests d'interopérabilité (aMule, vrais sockets, VPN) dépendent du temps : sur une CI chargée,
// l'un d'eux échoue parfois sans bogue. Un test en échec est relancé jusqu'à 2 fois ; il reste
// signalé comme instable dans le rapport, et un vrai bogue (échec à chaque essai) fait toujours échouer.
tasks.withType<Test>().configureEach {
    retry {
        maxRetries.set(2)
        maxFailures.set(5)
        failOnPassedAfterRetry.set(false)
    }
}
