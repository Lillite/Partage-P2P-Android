// Pure Kotlin: the shared model, link parsing and the unified search.
// No Android dependency, so everything here runs in fast JVM unit tests.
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
    api(libs.coroutines.core)
    // Archives finished downloads are unpacked from (CF-34): zip, 7z, tar, gz, bz2, xz; xz brings LZMA for 7z.
    implementation(libs.commons.compress)
    implementation(libs.xz)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
}
