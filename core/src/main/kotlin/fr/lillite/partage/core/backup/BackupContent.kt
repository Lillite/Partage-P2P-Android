package fr.lillite.partage.core.backup

import java.io.Closeable
import java.io.File
import java.io.InputStream

/**
 * What a backup holds: small [parts] in memory, and big ones (the torrents index, the Flux) as
 * [files] of this phone, never loaded whole (PN-15). [close] deletes those files.
 */
class BackupContent(val parts: Map<String, ByteArray>, val files: Map<String, File> = emptyMap(), val missing: List<String> = emptyList()) : Closeable {
    val names: Set<String> get() = parts.keys + files.keys

    fun open(name: String): InputStream? = parts[name]?.inputStream() ?: files[name]?.inputStream()

    override fun close() {
        files.values.forEach { it.delete() }
    }
}
