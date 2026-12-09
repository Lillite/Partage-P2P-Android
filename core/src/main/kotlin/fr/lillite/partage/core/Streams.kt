package fr.lillite.partage.core

import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * Reads at most [max] bytes (fewer at end of stream). InputStream.readNBytes would do,
 * but Android only has it from API 33 and the app starts at API 26.
 */
fun InputStream.readUpTo(max: Int): ByteArray {
    val out = ByteArrayOutputStream(minOf(max, 64 * 1024).coerceAtLeast(0))
    val buf = ByteArray(64 * 1024)
    var left = max
    while (left > 0) {
        val n = read(buf, 0, minOf(buf.size, left))
        if (n < 0) break
        out.write(buf, 0, n)
        left -= n
    }
    return out.toByteArray()
}
