package fr.lillite.partage.core.index

import java.io.FilterInputStream
import java.io.InputStream

/**
 * RS-98: the Zstandard decoder, zstd-jni (native libzstd, BSD), chosen over a pure Java one: the
 * only maintained pure Java decoder (aircompressor v3) needs Java 22 and its foreign memory API,
 * which Android lacks. The app brings it as its Android archive; core only compiles against it,
 * so a build without it (or a device whose native library cannot load) refuses zstd clearly.
 * Nothing here names a zstd-jni class: only [Impl] does, and it is reached once [available] said yes.
 */
internal object ZstdDecoder {
    /** Loaded once: the classes are there and the native library loads on this device. */
    val available: Boolean by lazy {
        @Suppress("TooGenericExceptionCaught", "SwallowedException")
        try {
            Impl.load()
        } catch (e: LinkageError) {
            false
        } catch (e: Exception) {
            false
        }
    }

    /**
     * The stream inside [input]: every frame, one after the other; a file cut short fails. A frame
     * whose window is bigger than libzstd's default (128 MB, « zstd --long=31 ») is refused with its
     * reason rather than filling the phone's memory. To be closed (it frees its native memory).
     */
    fun open(input: InputStream): InputStream = Refusing(Impl.open(input))

    /** libzstd's own refusal of a too large window, told as such. */
    private class Refusing(input: InputStream) : FilterInputStream(input) {
        override fun read(): Int = told { super.read() }

        override fun read(b: ByteArray, off: Int, len: Int): Int = told { super.read(b, off, len) }

        private inline fun told(block: () -> Int): Int = try {
            block()
        } catch (e: java.io.IOException) {
            if (e.message.orEmpty().contains("too much memory", ignoreCase = true)) {
                throw DataSetArchive.Unsupported(DataSetArchive.Layer.ZSTD, LONG_WINDOW)
            }
            throw e
        }
    }

    /** The only place naming zstd-jni. */
    private object Impl {
        fun load(): Boolean {
            com.github.luben.zstd.util.Native.load()
            return com.github.luben.zstd.util.Native.isLoaded()
        }

        fun open(input: InputStream): InputStream = com.github.luben.zstd.ZstdInputStream(input).setLongMax(WINDOW_LOG_MAX)

        /** libzstd's own default (128 MB), said here so a newer library cannot widen it unseen. */
        private const val WINDOW_LOG_MAX = 27
    }

    private const val LONG_WINDOW = "Fichier zstd compressé avec une fenêtre de plus de 128 Mo (zstd --long) : décompressez-le d'abord."
}
