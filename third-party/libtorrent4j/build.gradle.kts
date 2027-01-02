// libtorrent4j (Alden Torres, MIT): Java bindings of libtorrent-rasterbar, vendored from
// github.com/aldenml/libtorrent4j @ da7d2403f06a0939bc2c51a88e67a6c4a85512ef and regenerated
// with SWIG for the libtorrent of native/versions.properties (swig/run-swig.sh).
// The native side (libtorrent4j.so) is built by native/build-native.sh.
// Changes: pread/mmap disk I/O constructors, file_priorities/file_status/ip_ban alerts,
// unknown alerts no longer throw, TorrentInfo.info(key) rebuilt on the info section,
// an object read inside another one keeps it reachable (swig/garder-parent.py).
plugins {
    `java-library`
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    // Generated code: thousands of rawtypes/deprecation warnings that say nothing useful.
    options.compilerArgs.add("-Xlint:none")
    options.compilerArgs.add("-nowarn")
}
