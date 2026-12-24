// Tribler network (lot 7, cahier LH): IPv8 peers, decentralised search (Content Discovery), and its
// anonymous tunnels (ipv8-rust-tunnels through native/tunnels). Pure Kotlin, no Android: the phone and a future desktop version share it.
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
    // Ed25519 signatures and X25519 keys of IPv8 identities, on every Android version (lightweight API)
    implementation(libs.bouncycastle.prov)
    implementation(libs.coroutines.core)
    // the search requests of Content Discovery are JSON
    implementation(libs.serialization.json)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
}

tasks.test {
    // LH-3, LH-21: the interop test drives the real Tribler when the CI gives its Python and its sources
    // LH-13 to LH-15: the tunnel tests also need py-ipv8's sources, the interop scripts and the native libraries
    for (p in listOf("tribler.python", "tribler.src", "tribler.pyipv8", "tribler.interop", "java.library.path", "tunnels.log")) System.getProperty(p)?.let { systemProperty(p, it) }
    testLogging { events("passed", "failed", "skipped"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
