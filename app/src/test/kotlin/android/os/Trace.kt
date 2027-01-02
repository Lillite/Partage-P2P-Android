package android.os

/** Stands for Android's own in the tests on this machine: Compose calls it each time it composes (EditedFieldsTest). */
object Trace {
    @JvmStatic fun beginSection(@Suppress("UNUSED_PARAMETER") name: String) = Unit

    @JvmStatic fun endSection() = Unit
}
