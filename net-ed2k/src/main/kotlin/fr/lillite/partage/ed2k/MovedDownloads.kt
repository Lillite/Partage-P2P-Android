package fr.lillite.partage.ed2k

import org.dkf.jed2k.AddTransferParams
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Properties

/** The saved state of a download that came from another phone, attached to where its file is on this one (PN-2). */
object MovedDownloads {
    /** Whether [name] (relative to the engine's folder) is such a saved state. */
    fun isState(name: String) = name.startsWith("resume/") && (name.endsWith(".atp") || name.endsWith(".bak"))

    /**
     * [state] with its file where [placed] says (path on the other phone → file here). A download
     * whose file did not come takes a name free on this phone ([free]). As it was when unreadable.
     */
    fun attach(state: ByteArray, placed: Map<String, File>, free: (File) -> File): ByteArray = runCatching {
        val p = AddTransferParams().apply { get(ByteBuffer.wrap(state).order(ByteOrder.LITTLE_ENDIAN)) }
        val from = p.filepath.asString()
        val to = placed[from] ?: free(File(from))
        if (to.path == from) return state
        p.filepath.assignString(to.path)
        ByteBuffer.allocate(p.bytesCount()).order(ByteOrder.LITTLE_ENDIAN).also { p.put(it) }.array()
    }.getOrDefault(state)

    /** Whether [name] (relative to the engine's folder) is what eMule remembers of a download, finished or not. */
    fun isMemory(name: String) = name.startsWith("downloads/") && name.endsWith(".properties")

    /** PN-26: [memory], of a finished download, with its file where [placed] says. As it was when that file did not come. */
    fun attachFinished(memory: ByteArray, placed: Map<String, File>): ByteArray = runCatching {
        val p = Properties().apply { load(memory.inputStream()) }
        val to = placed[p.getProperty("path").orEmpty()] ?: return memory
        p["path"] = to.path
        ByteArrayOutputStream().also { p.store(it, null) }.toByteArray()
    }.getOrDefault(memory)
}
