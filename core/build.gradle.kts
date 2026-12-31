// Pure Kotlin: the shared model, link parsing and the unified search.
// No Android dependency, so everything here runs in fast JVM unit tests.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    api(libs.coroutines.core)
    implementation(libs.serialization.json)
    // Archives finished downloads are unpacked from (CF-34): zip, 7z, tar, gz, bz2, xz; xz brings LZMA for 7z.
    implementation(libs.commons.compress)
    implementation(libs.xz)
    // RS-98: zstd lists, through commons-compress; the app brings the decoder (AAR, its own ABIs), core only
    // compiles against it and reads zstd when it is there (refused with its reason otherwise).
    compileOnly(libs.zstd.jni)
    // RS-64: the local torrent index on disk, with full-text search (SQLite FTS5 built in, JVM and Android).
    implementation(libs.sqlite.bundled)
    // PN-15: AES-GCM given piece by piece, for backups bigger than the memory.
    implementation(libs.bouncycastle.prov)
    testImplementation(libs.junit)
    testImplementation(libs.zstd.jni)
    testImplementation(libs.coroutines.test)
}

// The « catalogue des trackers » robot (.github/workflows/catalogue-trackers.yml): its own source
// set, so that nothing of it (JDK-only WebSocket and DNS code) ships in the app.
val robot: SourceSet by sourceSets.creating {
    compileClasspath += sourceSets.main.get().output + sourceSets.main.get().compileClasspath
    runtimeClasspath += output + compileClasspath + sourceSets.main.get().runtimeClasspath
}

dependencies {
    "robotImplementation"(libs.serialization.json)
}

tasks.register<JavaExec>("catalogueTrackers") {
    description = "Construit le catalogue des trackers publics (args : -ProbotArgs=\"sortie [précédent] [listes hors ligne]\")."
    classpath = robot.runtimeClasspath
    mainClass.set("fr.lillite.partage.core.trackers.robot.CatalogueRobotKt")
    jvmArgs("-Dstdout.encoding=UTF-8", "-Dfile.encoding=UTF-8")
    args = (project.findProperty("robotArgs") as String?)?.split(' ')?.filter { it.isNotBlank() } ?: emptyList()
}

// The robot is compiled with the tests, so a change of the catalogue code cannot break it unseen.
tasks.named("test") { dependsOn("compileRobotKotlin") }

// RS-98: zstd-jni is a multi-release jar; on Java 22+ the JVM takes its foreign-memory classes, the
// phone its JNI ones. The zstd tests run once more on the JNI classes, as on the phone.
val testZstdJni by tasks.registering(Test::class) {
    description = "Tests zstd (RS-98) sur les classes JNI de zstd-jni, celles du téléphone."
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter { includeTestsMatching("*DataSetFormatsTest.rs98*") }
    jvmArgs("-Djdk.util.jar.enableMultiRelease=false")
}
tasks.named("test") { finalizedBy(testZstdJni) }

// OriginsTest (DOC-16) reads the documents and build files of the whole repository: they are
// inputs of the tests, so a pull request that only edits docs/ still runs them (no cache hit).
tasks.named<Test>("test") {
    inputs.files(
        rootProject.files(
            "docs/ORIGINES.md", "docs/origines", "docs/PROJETS.md", "gradle/libs.versions.toml", "app/build.gradle.kts", "core/build.gradle.kts",
            "search/build.gradle.kts", "net-ed2k/build.gradle.kts", "net-bittorrent/build.gradle.kts", "net-i2p/build.gradle.kts",
        ),
    ).withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("documentsOrigines")
    // LoopbackTest (DG-34) reads the sources of every module
    inputs.files(
        rootProject.fileTree(rootProject.projectDir) {
            include("*/src/main/**/*.kt", "*/src/main/**/*.java", "third-party/*/src/main/**/*.kt", "third-party/*/src/main/**/*.java")
        },
    ).withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("sourcesDesModules")
}
