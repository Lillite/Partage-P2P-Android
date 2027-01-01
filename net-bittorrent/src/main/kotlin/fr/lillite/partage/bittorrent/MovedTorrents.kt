package fr.lillite.partage.bittorrent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.libtorrent4j.FileStorage
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.Vectors
import org.libtorrent4j.swig.add_torrent_params
import org.libtorrent4j.swig.error_code
import org.libtorrent4j.swig.libtorrent
import java.io.File

/**
 * Torrents moved to another phone, read and changed in their resume data: the engine is stopped,
 * nothing else tells what they hold (PN-2, PN-17).
 */
@Suppress("TooManyFunctions") // what is read in a resume data, then what is changed in it
object MovedTorrents {
    /** Whether [name] (relative to the engine's folder) is the resume data of a torrent. */
    fun isState(name: String) = name.startsWith("resume/") && name.endsWith(".resume")

    /** libtorrent's file of the pieces shared with files not wanted: found by its name only. */
    fun isPartsFile(f: File) = PARTS.matches(f.name)

    private val PARTS = Regex("""\.[0-9a-f]{40}\.parts""")

    /** One file of [torrent]: [path] from the folder of its torrent (its name only when it was put elsewhere). */
    class Unfinished(val torrent: String, val file: File, val path: String)

    /** The files on this phone of the torrents whose resume data are in [dir] and that miss something. */
    internal fun unfinished(dir: File): List<Unfinished> = files(dir) { !complete(it) }

    /** PN-26: the files on this phone of the complete torrents that [shared] accepts (by the name of their resume data). */
    internal fun finished(dir: File, shared: (String) -> Boolean): List<Unfinished> =
        files(dir, { shared(it.name.removeSuffix(".resume")) }) { complete(it) }

    private fun files(dir: File, state: (File) -> Boolean = { true }, which: (add_torrent_params) -> Boolean): List<Unfinished> =
        dir.listFiles { f -> f.name.endsWith(".resume") && state(f) }.orEmpty().sorted().flatMap { filesOf(it, which) }

    private fun filesOf(f: File, which: (add_torrent_params) -> Boolean): List<Unfinished> {
        val atp = runCatching { read(f.readBytes()) }.getOrNull() ?: return emptyList()
        return try {
            if (!which(atp)) return emptyList()
            val save = atp.save_path.orEmpty()
            val id = atp.info_hashes.get_best().to_hex()
            (paths(atp) + ".$id.parts").map { p -> Unfinished(id, at(save, p), File(p).let { if (it.isAbsolute) it.name else p }) }.filter { it.file.isFile }
        } finally {
            java.lang.ref.Reference.reachabilityFence(atp)
        }
    }

    /** Every wanted file whole: nothing left to download. False while its file list is not known. */
    internal fun complete(atp: add_torrent_params): Boolean {
        if (atp.flags.and_(TorrentFlags.SEED_MODE).non_zero()) return true
        val ti = atp.ti_ptr() ?: return false
        val have = atp.get_have_pieces()
        return have.size() >= ti.num_pieces() && (have.count() >= have.size() || wantedComplete(atp, TorrentInfo(ti).files()) { have.get_bit(it) })
    }

    /** Whether the user still wants a file of [atp]: an archive let go once extracted is not missing. */
    internal fun wanted(atp: add_torrent_params): Boolean {
        val n = TorrentInfo(atp.ti_ptr() ?: return false).files().numFiles()
        val chosen = Vectors.byte_vector2bytes(atp.get_file_priorities())
        return (0 until n).any { chosen.getOrElse(it) { 4 } != 0.toByte() }
    }

    /** Whether at least one file of [atp] is there. */
    internal fun anyFile(atp: add_torrent_params): Boolean = paths(atp).any { at(atp.save_path.orEmpty(), it).exists() }

    /**
     * The resume data [state] with each file where [placed] says (path on the other phone → file here).
     * A file that did not come takes a name [free] on this phone: nothing of this phone is written
     * over. The files of a complete torrent, copied here by the user, are left where they are. As it
     * was when unreadable.
     */
    fun attach(state: ByteArray, placed: Map<String, File>, free: (File, (File) -> Boolean) -> File): ByteArray = runCatching {
        val atp = read(state) ?: return state
        val from = atp.save_path.orEmpty()
        val came = paths(atp).associateWith { placed[at(from, it).path] }
        val save = folderOf(came) ?: from
        atp.ti_ptr()?.let { rename(atp, TorrentInfo(it).files(), came, save, free) }
        atp.save_path = save
        org.libtorrent4j.AddTorrentParams.writeResumeDataBuf(org.libtorrent4j.AddTorrentParams(atp))
    }.getOrDefault(state)

    /** The engine's files that tell something of every torrent at once. */
    val SHARED = setOf("meta.json", "suspendus-espace.txt")

    /** [saved], the file [name] of a backup, with what this phone says ([mine]) of its [own] torrents (PN-16). As it was when unreadable. */
    fun keepOwn(name: String, saved: ByteArray, mine: File, own: Set<String>): ByteArray = runCatching {
        if (name == "meta.json") {
            fun entries(text: String) = Json.parseToJsonElement(text) as JsonObject
            val here = if (mine.isFile) entries(mine.readText()) else JsonObject(emptyMap())
            JsonObject(entries(String(saved)) - own + here.filterKeys { it in own }).toString()
        } else {
            val here = if (mine.isFile) mine.readLines() else emptyList()
            (String(saved).lines().filter { it.isNotBlank() && it.trim() !in own } + here.filter { it.trim() in own }).joinToString("\n")
        }.toByteArray()
    }.getOrDefault(saved)

    /** The files of the resume data [state] (tests). */
    internal fun names(state: ByteArray): List<String> = read(state)?.let(::paths).orEmpty()

    private fun rename(atp: add_torrent_params, fs: FileStorage, came: Map<String, File?>, save: String, free: (File, (File) -> Boolean) -> File) {
        val done = complete(atp)
        val renamed = atp.get_renamed_files()
        // two files of one torrent never get the same name
        val taken = came.map { (name, f) -> f ?: at(save, name) }.toHashSet()
        for (i in (0 until fs.numFiles()).filterNot { fs.padFileAt(it) }) {
            val name = renamed[i] ?: fs.filePath(i)
            val own = at(save, name)
            val to = came[name] ?: own.takeIf { done && it.length() == fs.fileSize(i) } ?: free(own) { it != own && it in taken }.also { taken += it }
            val now = to.path.removePrefix("$save/")
            if (now != name && to != own) renamed[i] = now
        }
        atp.set_renamed_files(renamed)
    }
}

private fun wantedComplete(atp: add_torrent_params, fs: FileStorage, have: (Int) -> Boolean): Boolean {
    val wanted = Vectors.byte_vector2bytes(atp.get_file_priorities())
    val length = fs.pieceLength().toLong()
    return (0 until fs.numFiles()).filter { !fs.padFileAt(it) && fs.fileSize(it) > 0 && wanted.getOrElse(it) { 4 } != 0.toByte() }
        .all { i -> (fs.fileOffset(i) / length..(fs.fileOffset(i) + fs.fileSize(i) - 1) / length).all { have(it.toInt()) } }
}

/** The folder where the files of a torrent went, its own folders left aside; null when none came. */
private fun folderOf(came: Map<String, File?>): String? =
    came.filterKeys { !File(it).isAbsolute }.entries.firstNotNullOfOrNull { (name, f) -> f?.path?.takeIf { it.endsWith("/$name") }?.removeSuffix("/$name") }
        ?: came.filterKeys { !File(it).isAbsolute }.entries.firstNotNullOfOrNull { (name, f) -> f?.let { name.split('/').fold(it as File?) { d, _ -> d?.parentFile } }?.path }

private fun read(bytes: ByteArray): add_torrent_params? {
    val ec = error_code()
    return libtorrent.read_resume_data_ex(Vectors.bytes2byte_vector(bytes), ec).takeIf { ec.value() == 0 }
}

/** The files of [atp] under their names on the disk, those that hold something; none while its file list is not known. */
private fun paths(atp: add_torrent_params): List<String> {
    val fs = TorrentInfo(atp.ti_ptr() ?: return emptyList()).files()
    val renamed = atp.get_renamed_files()
    return (0 until fs.numFiles()).filterNot { fs.padFileAt(it) }.map { renamed[it] ?: fs.filePath(it) }
}

private fun at(save: String, name: String) = File(name).takeIf { it.isAbsolute } ?: File(save, name)
