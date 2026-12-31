package fr.lillite.partage.core.index

import java.io.InputStream

/**
 * RS-98: the Zstandard decoder, zstd-jni (native libzstd, BSD), chosen over a pure Java one: the
 * only maintained pure Java decoder (aircompressor v3) needs Java 22 and its foreign memory API,
 * which Android lacks. The app brings it as its Android archive; core only compiles against it,
 * so a build without it (or a device whose native library cannot load) refuses zstd clearly.
 */
internal object ZstdDecoder {
    /** Loaded once: the classes are there and the native library loads on this device. */
    val available: Boolean by lazy {
        @Suppress("TooGenericExceptionCaught", "SwallowedException")
        try {
            com.github.luben.zstd.util.Native.load()
            com.github.luben.zstd.util.Native.isLoaded()
        } catch (e: LinkageError) {
            false
        } catch (e: Exception) {
            false
        }
    }

    /** The stream inside [input]: every frame, one after the other (a file made of several frames reads whole). */
    fun open(input: InputStream): InputStream = com.github.luben.zstd.ZstdInputStream(input).apply { setContinuous(false) }
}
