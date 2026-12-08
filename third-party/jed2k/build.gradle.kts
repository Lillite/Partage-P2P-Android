// jed2k (Andrey Pavlov, Apache-2.0) — eD2k/Kad engine, vendored from
// github.com/a-pavlov/jed2k @ bc10ef8a7c966ccde1590a1077b32f01ac94122a.
// Removed: the GitHub configurator, the OkHttp 2 client and the plain-HTTP
// nodes.dat downloader. Kad bootstrap is handled by :net-ed2k instead.
plugins {
    `java-library`
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    api(libs.slf4j.api)
    implementation(libs.gson)
}
