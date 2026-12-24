// Web catalogues for the unified search: Torznab (Jackett, Prowlarr…) and Internet Archive.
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
    api(project(":core"))
    // LD-39: the result lines and plugin headers of qBittorrent plugins, shared with the Python extension
    api(project(":extension-python-contrat"))
    api(libs.okhttp)
    // PF-F4: Brotli answers (as browsers ask for them), gzip kept
    implementation(libs.okhttp.brotli)
    implementation(libs.jsoup)
    implementation(libs.snakeyaml)
    implementation(libs.serialization.json)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}

tasks.withType<Test>().configureEach {
    // LE-38..42: the real clients started by interop/clients-distants.sh (RemoteInteropTest skipped without them)
    systemProperty("remote.endpoints", rootProject.file("build/clients-distants/endpoints.properties").absolutePath)
    // the real clients change each night: never taken from the build cache
    outputs.cacheIf { false }
    outputs.upToDateWhen { false }
}
