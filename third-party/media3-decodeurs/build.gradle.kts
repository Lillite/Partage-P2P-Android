// Software decoders of Media3 (lot 6c, LG-18): the Java side of androidx/media's decoder_ffmpeg and
// decoder_av1 modules, vendored unchanged from github.com/androidx/media @ 1.11.2
// (c2ad13e8f34b72c4b4bf63bfa0af811e0f129e14, Apache-2.0, LICENSE of this folder), because Google
// does not publish them on its Maven repository. DefaultRenderersFactory finds their renderers by
// name; with EXTENSION_RENDERER_MODE_ON they come after the phone's own decoders.
// The native side (libffmpegJNI.so with FFmpeg, libdav1dJNI.so with dav1d) is built by
// native/build-decodeurs.sh (CI: .github/workflows/moteur-natif.yml, job « decodeurs »). Without it
// (a build on a machine that did not run that script) the libraries say they are unavailable and
// the player keeps the phone's decoders only.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "fr.lillite.partage.decodeurs"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        minSdk = 28
        consumerProguardFiles("proguard-rules.txt")
    }
    // native/out/decodeurs/jniLibs/<abi>/, from native/build-decodeurs.sh android-*
    sourceSets.getByName("main").jniLibs.srcDir(rootProject.file("native/out/decodeurs/jniLibs"))
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint {
        // vendored code: its findings belong upstream
        checkReleaseBuilds = false
        abortOnError = false
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.compilerArgs.add("-Xlint:none")
    options.compilerArgs.add("-nowarn")
}

dependencies {
    api(libs.media3.decoder)
    implementation(libs.media3.exoplayer)
    // @MonotonicNonNull in FfmpegAudioDecoder: an annotation for the checker, nothing at run time
    compileOnly(libs.checker.qual)
    // @Nullable, @GuardedBy of the unchanged Media3 sources, as in their own build.gradle
    implementation(libs.androidx.annotation)
}
