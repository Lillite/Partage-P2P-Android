// BitTorrent through libtorrent-rasterbar 2.x (C++), reached from Kotlin via libtorrent4j.
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "fr.lillite.partage.bittorrent"
    compileSdk = 36
    defaultConfig { minSdk = 26 }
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
}

dependencies {
    api(project(":core"))
    api(libs.libtorrent4j)
    implementation(libs.libtorrent4j.arm64)
    implementation(libs.libtorrent4j.arm)
    implementation(libs.libtorrent4j.x64)
    implementation(libs.coroutines.android)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    // Desktop build of the same libtorrent, to run real transfers in JVM tests.
    testImplementation(libs.libtorrent4j.linux)
}
