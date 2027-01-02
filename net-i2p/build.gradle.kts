// I2P router built into the app: i2pd (C++, BSD-3) in libi2pd4j.so, from native/build-native.sh.
// Pure Kotlin: the Android service that runs it in its own process is in :app.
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
    api(project(":core"))
    testImplementation(libs.junit)
}

// JVM tests load the desktop (x86-64 Linux) build of the same router.
val desktopNative = rootProject.file("native/out/linux-x86_64/libi2pd4j.so")
tasks.test {
    doFirst {
        check(desktopNative.isFile) { "Routeur I2P natif absent : lancer native/build-native.sh linux-x86_64 (voir native/README.md)" }
    }
    inputs.files(desktopNative).withPropertyName("desktopNative")
    systemProperty("i2pd4j.jni.path", desktopNative.absolutePath)
    // Robot AddressSanitizer (asan.yml) : le détecteur, puis libstdc++, chargés avant tout le reste
    // quand le routeur instrumenté est testé ; ramasse-miettes série qui passe sans arrêt (objets
    // natifs libérés trop tôt côté Java), comme dans net-bittorrent.
    System.getenv("PARTAGE_ASAN_PRELOAD")?.takeIf { p -> p.isNotBlank() }?.let { p ->
        environment("LD_PRELOAD", p)
        jvmArgs("-XX:+UseSerialGC", "-Xmn2m")
    }
    // i2pd starts once per process: one test class per process (I2pReseedTimeoutTest needs its own).
    forkEvery = 1
    testLogging { events("started", "passed", "failed", "skipped"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
