package fr.lillite.partage.bittorrent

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
object MovedTorrents {
    /** Whether [name] (relative to the engine's folder) is the resume data of a torrent. */
    fun isState(name: String) = name.startsWith("resume/") && name.endsWith(".resume")

    /** libtorrent's file of the pieces shared with files not wanted: found by its name only. */
    fun isPartsFile(f: File) = PARTS.matches(f.name)

    private val PARTS = Regex("""\.[0-9a-f]{40}\.parts""")

    /** One file of a torrent in progress: [path] from the folder of its torrent. */
    class Unfinished(val file: File, val path: String)

    /** The files on this phone of the torrents whose resume data are in [dir] and that miss something. */
    internal fun unfinished(dir: File): List<Unfinished> = dir.listFiles { f -> f.name.endsWith(".resume") }.orEmpty().sorted().flatMap { f ->
        val atp = runCatching { read(f.readBytes()) }.getOrNull() ?: return@flatMap emptyList()
        try {
            if (complete(atp)) return@flatMap emptyList()
            val save = atp.save_path.orEmpty()
            (paths(atp) + ("." + atp.info_hashes.get_best().to_hex() + ".parts")).map { Unfinished(at(save, it), it) }
                .filter { it.file.isFile && !File(it.path).isAbsolute }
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

    /** Whether at least one file of [atp] that holds something is there. */
    internal fun anyFile(atp: add_torrent_params): Boolean = paths(atp).any { at(atp.save_path.orEmpty(), it).exists() }

    /**
     * The resume data [state] with each file where [placed] says (path on the other phone → file here).
     * A file that did not come takes a name [free] on this phone: nothing of this phone is written
     * over. The files of a complete torrent, copied here by the user, are left where they are. As it
     * was when unreadable.
     */
    fun attach(state: ByteArray, placed: Map<String, File>, free: (File) -> File): ByteArray = runCatching {
        val atp = read(state) ?: return state
        val from = atp.save_path.orEmpty()
        val came = paths(atp).associateWith { placed[at(from, it).path] }
        val save = folderOf(came) ?: from
        atp.ti_ptr()?.let { rename(atp, TorrentInfo(it).files(), came, save, free) }
        atp.save_path = save
        org.libtorrent4j.AddTorrentParams.writeResumeDataBuf(org.libtorrent4j.AddTorrentParams(atp))
    }.getOrDefault(state)

    /** The files of the resume data [state] (tests). */
    internal fun names(state: ByteArray): List<String> = read(state)?.let(::paths).orEmpty()

    private fun rename(atp: add_torrent_params, fs: FileStorage, came: Map<String, File?>, save: String, free: (File) -> File) {
        val done = complete(atp)
        val renamed = atp.get_renamed_files()
        for (i in (0 until fs.numFiles()).filterNot { fs.padFileAt(it) }) {
            val name = renamed[i] ?: fs.filePath(i)
            val own = at(save, name)
            val to = came[name] ?: own.takeIf { File(name).isAbsolute || (done && it.length() == fs.fileSize(i)) } ?: free(own)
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
    came.firstNotNullOfOrNull { (name, f) -> f?.path?.takeIf { it.endsWith("/$name") }?.removeSuffix("/$name") }
        ?: came.firstNotNullOfOrNull { (name, f) -> f?.let { name.split('/').fold(it as File?) { d, _ -> d?.parentFile } }?.path }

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
