package fr.lillite.partage.core.files

import org.apache.commons.compress.archivers.ArchiveEntry
import org.apache.commons.compress.archivers.ArchiveInputStream
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipFile
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import org.apache.commons.compress.PasswordRequiredException
import org.apache.commons.compress.utils.MultiReadOnlySeekableByteChannel
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * Unpacks finished archives (CF-34) next to them: zip, 7z (with password and .7z.001 volumes),
 * tar, tar.gz, tar.bz2, tar.xz and single .gz, .bz2, .xz files. Safe by construction: every
 * entry must land inside the destination (no « ../ », no absolute path, no link), the total
 * written is capped (free space, and a ratio that only a zip bomb reaches), and a failed or
 * cancelled extraction leaves nothing behind. RAR is recognised and reported, not unpacked yet.
 */
object Extractor {
    enum class Kind(val label: String) { ZIP("zip"), SEVEN_Z("7z"), TAR("tar"), TAR_GZ("tar.gz"), TAR_BZ2("tar.bz2"), TAR_XZ("tar.xz"), GZ("gz"), BZ2("bz2"), XZ("xz"), RAR("rar") }

    sealed interface Result {
        /** Unpacked into [dir]: [files] files, [bytes] bytes. */
        data class Done(val dir: File, val files: Int, val bytes: Long) : Result
        /** Protected by a password: ask the user, then call again with it (wrong one: same answer). */
        data object NeedsPassword : Result
        data class Unsupported(val reason: String) : Result
        data class Failed(val reason: String) : Result
        /** A later volume of a split archive: the first one is unpacked, this one is used by it. */
        data object LaterVolume : Result
    }

    class Limits(
        /** Most bytes written in all (the free space, less a margin). */
        val maxBytes: Long = Long.MAX_VALUE,
        /** Output over this many times the archive's size, past [ratioFloor], stops: a zip bomb. */
        val maxRatio: Long = 1_000,
        val ratioFloor: Long = 1L shl 30,
        val maxEntries: Int = 200_000,
    )

    private class Stop(msg: String) : IOException(msg)

    /** The archive kind, from the first bytes (the name only tells a tar apart in a compressed file). */
    fun kindOf(f: File): Kind? {
        if (!f.isFile || f.length() < 4) return null
        val head = ByteArray(264)
        val n = runCatching { f.inputStream().use { it.readNBytes(head, 0, head.size) } }.getOrDefault(0)
        fun at(i: Int, vararg b: Int) = n >= i + b.size && b.indices.all { head[i + it] == b[it].toByte() }
        val lower = f.name.lowercase()
        val tarName = Regex("\\.(tar\\.[a-z0-9]+|tgz|tbz2?|txz)$").containsMatchIn(lower)
        return when {
            at(0, 0x50, 0x4B, 0x03, 0x04) || at(0, 0x50, 0x4B, 0x05, 0x06) -> Kind.ZIP
            at(0, 0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C) -> Kind.SEVEN_Z
            at(0, 0x52, 0x61, 0x72, 0x21, 0x1A, 0x07) -> Kind.RAR
            at(0, 0x1F, 0x8B) -> if (tarName) Kind.TAR_GZ else Kind.GZ
            at(0, 0x42, 0x5A, 0x68) -> if (tarName) Kind.TAR_BZ2 else Kind.BZ2
            at(0, 0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00) -> if (tarName) Kind.TAR_XZ else Kind.XZ
            at(257, 0x75, 0x73, 0x74, 0x61, 0x72) -> Kind.TAR
            else -> null
        }
    }

    /** True for « film.7z.002 », « film.part2.rar », « film.r00 »: unpacked from their first volume. */
    fun isLaterVolume(f: File): Boolean {
        val n = f.name.lowercase()
        return Regex("\\.7z\\.(\\d{3})$").find(n)?.groupValues?.get(1)?.let { it != "001" } == true ||
            Regex("\\.part0*(\\d+)\\.rar$").find(n)?.groupValues?.get(1)?.let { it != "1" } == true ||
            Regex("\\.r\\d{2}$").containsMatchIn(n)
    }

    /** The first volume of a split 7z (« .7z.001 »): read as one archive with its siblings. */
    private fun sevenZVolumes(f: File): List<File>? {
        val m = Regex("^(.*\\.7z)\\.(\\d{3})$", RegexOption.IGNORE_CASE).find(f.name) ?: return null
        if (m.groupValues[2] != "001") return null
        val list = ArrayList<File>()
        var i = 1
        while (true) {
            val v = File(f.parentFile, m.groupValues[1] + ".%03d".format(i))
            if (!v.isFile) break
            list += v; i++
        }
        return list
    }

    /** Where [archive] is unpacked: a folder named after it, next to it, never over an existing one. */
    fun destinationFor(archive: File): File {
        val base = archive.name
            .replace(Regex("(?i)\\.(tar\\.(gz|bz2|xz)|tgz|tbz2?|txz|7z\\.001|zip|7z|tar|gz|bz2|xz|rar)$"), "")
            .ifBlank { archive.name + " (contenu)" }
        var d = File(archive.parentFile, base)
        var i = 2
        while (d.exists()) { d = File(archive.parentFile, "$base ($i)"); i++ }
        return d
    }

    /**
     * Unpacks [archive] into [dest] (default: [destinationFor]). [cancelled] is polled between
     * blocks; [progress] gets the bytes written so far.
     */
    fun extract(
        archive: File,
        dest: File = destinationFor(archive),
        password: CharArray? = null,
        limits: Limits = Limits(),
        cancelled: () -> Boolean = { false },
        progress: (Long) -> Unit = {},
    ): Result {
        if (isLaterVolume(archive)) return Result.LaterVolume
        val volumes = sevenZVolumes(archive)
        val kind = if (volumes != null) Kind.SEVEN_Z else kindOf(archive) ?: return Result.Unsupported("ce fichier n'est pas une archive reconnue")
        if (kind == Kind.RAR) return Result.Unsupported("les archives RAR ne sont pas encore prises en charge")
        val work = File(dest.parentFile, "." + dest.name + ".extraction")
        work.deleteRecursively()
        if (!work.mkdirs()) return Result.Failed("impossible de créer le dossier ${dest.name}")
        val sizeIn = volumes?.sumOf { it.length() } ?: archive.length()
        val out = Writer(work, limits, sizeIn, cancelled, progress)
        return try {
            when (kind) {
                Kind.ZIP -> unzip(archive, out)
                Kind.SEVEN_Z -> un7z(archive, volumes, password, out)
                Kind.TAR -> untar(BufferedInputStream(archive.inputStream()), out)
                Kind.TAR_GZ -> untar(gunzip(archive), out)
                Kind.TAR_BZ2 -> untar(BZip2CompressorInputStream(BufferedInputStream(archive.inputStream()), true), out)
                Kind.TAR_XZ -> untar(unxz(archive), out)
                Kind.GZ -> single(gunzip(archive), archive.name.replace(Regex("(?i)\\.gz$"), ""), out)
                Kind.BZ2 -> single(BZip2CompressorInputStream(BufferedInputStream(archive.inputStream()), true), archive.name.replace(Regex("(?i)\\.bz2$"), ""), out)
                Kind.XZ -> single(unxz(archive), archive.name.replace(Regex("(?i)\\.xz$"), ""), out)
                Kind.RAR -> error("non atteint")
            }
            if (out.files == 0) { work.deleteRecursively(); return Result.Failed("l'archive est vide") }
            if (!work.renameTo(dest)) { work.deleteRecursively(); return Result.Failed("impossible de renommer le dossier extrait") }
            Result.Done(dest, out.files, out.bytes)
        } catch (e: PasswordRequiredException) {
            work.deleteRecursively(); Result.NeedsPassword
        } catch (e: Stop) {
            work.deleteRecursively(); Result.Failed(e.message ?: "arrêté")
        } catch (e: Throwable) {
            work.deleteRecursively()
            // 7z with a wrong password fails while decoding: say so rather than « données corrompues ».
            if (kind == Kind.SEVEN_Z && password != null) Result.NeedsPassword
            else Result.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    /** Writes entries inside [root] only, counting files and bytes against the limits. */
    private class Writer(val root: File, val limits: Limits, val sizeIn: Long, val cancelled: () -> Boolean, val progress: (Long) -> Unit) {
        var files = 0; var bytes = 0L; private var entries = 0
        private val canon = root.canonicalPath + File.separator

        /** The file for entry [name], or null when it would land outside the destination. */
        fun target(name: String): File? {
            val clean = name.replace('\\', '/').trimStart('/')
            if (clean.isEmpty() || clean.split('/').any { it == ".." } || Regex("^[A-Za-z]:").containsMatchIn(clean)) return null
            val f = File(root, clean)
            return f.takeIf { it.canonicalPath.startsWith(canon) }
        }

        fun dir(name: String) { target(name)?.mkdirs() }

        fun file(name: String, input: InputStream) {
            if (++entries > limits.maxEntries) throw Stop("trop de fichiers dans l'archive")
            val f = target(name) ?: return
            f.parentFile?.mkdirs()
            f.outputStream().use { o ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    if (cancelled()) throw Stop("extraction annulée")
                    val n = input.read(buf); if (n < 0) break
                    bytes += n
                    if (bytes > limits.maxBytes) throw Stop("pas assez de place pour tout extraire")
                    if (bytes > limits.ratioFloor && bytes > sizeIn * limits.maxRatio) throw Stop("archive piégée (bombe de décompression) : extraction arrêtée")
                    o.write(buf, 0, n)
                    progress(bytes)
                }
            }
            files++
        }
    }

    private fun unzip(f: File, out: Writer) {
        ZipFile.builder().setFile(f).get().use { z ->
            for (e in z.entries) {
                if (e.isDirectory) { out.dir(e.name); continue }
                if (e.isUnixSymlink) continue
                if (e.generalPurposeBit.usesEncryption()) throw Stop("zip protégé par un mot de passe : ce chiffrement n'est pas pris en charge, ouvre-le avec une autre appli")
                if (!z.canReadEntryData(e)) throw Stop("méthode de compression zip non prise en charge (${(e as ZipArchiveEntry).method})")
                z.getInputStream(e).use { out.file(e.name, it) }
            }
        }
    }

    private fun un7z(f: File, volumes: List<File>?, password: CharArray?, out: Writer) {
        val b = SevenZFile.builder()
        if (volumes != null) b.setSeekableByteChannel(MultiReadOnlySeekableByteChannel.forFiles(*volumes.toTypedArray())) else b.setFile(f)
        if (password != null) b.setPassword(password)
        b.get().use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (e.isDirectory) { out.dir(e.name); continue }
                if (!e.hasStream()) { out.target(e.name)?.let { it.parentFile?.mkdirs(); it.createNewFile() }; continue }
                out.file(e.name, z.getInputStream(e))
            }
        }
    }

    private fun gunzip(f: File): InputStream =
        GzipCompressorInputStream.builder().setInputStream(BufferedInputStream(f.inputStream())).setDecompressConcatenated(true).get()

    private fun unxz(f: File): InputStream =
        XZCompressorInputStream.builder().setInputStream(BufferedInputStream(f.inputStream())).setDecompressConcatenated(true).get()

    private fun untar(input: InputStream, out: Writer) {
        TarArchiveInputStream(input).use { t -> entries(t, out) { e -> e.isSymbolicLink || e.isLink } }
    }

    private fun <E : ArchiveEntry> entries(s: ArchiveInputStream<E>, out: Writer, skip: (E) -> Boolean) {
        while (true) {
            val e = s.nextEntry ?: break
            if (e.isDirectory) { out.dir(e.name); continue }
            if (skip(e) || !s.canReadEntryData(e)) continue
            out.file(e.name, s)
        }
    }

    private fun single(input: InputStream, name: String, out: Writer) {
        input.use { out.file(name.ifBlank { "contenu" }, it) }
    }
}
