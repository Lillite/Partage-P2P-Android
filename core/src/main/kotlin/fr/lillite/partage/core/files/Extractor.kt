package fr.lillite.partage.core.files

import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.core.readInto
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
 * cancelled extraction leaves nothing behind. RAR goes through an [External] reader (on Android, the
 * separate RAR extension), which never chooses a path: it gets, entry by entry, a file made here.
 */
object Extractor {
    enum class Kind(val label: String) { ZIP("zip"), SEVEN_Z("7z"), TAR("tar"), TAR_GZ("tar.gz"), TAR_BZ2("tar.bz2"), TAR_XZ("tar.xz"), GZ("gz"), BZ2("bz2"), XZ("xz"), RAR("rar") }

    sealed interface Result {
        /** Unpacked into [dir]: [files] files, [bytes] bytes. */
        data class Done(val dir: File, val files: Int, val bytes: Long) : Result
        /** Protected by a password: ask the user, then call again with it (wrong one: same answer). */
        data object NeedsPassword : Result

        /** Not openable here. [rarExtensionMissing] says it is a RAR waiting for the RAR extension: test it, never [reason] (translated). */
        data class Unsupported(val reason: String, val rarExtensionMissing: Boolean = false) : Result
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

    /**
     * A reader that lives outside this module, for formats it cannot read itself (RAR, read by the
     * separate RAR extension). It reads [volumes] (first one first) and asks [sink] where each entry
     * goes. It must never write anywhere else, nor more than the budget it is given.
     */
    interface External {
        fun extract(volumes: List<File>, password: CharArray?, sink: ExternalSink, cancelled: () -> Boolean, progress: (Long) -> Unit): ExternalOutcome
    }

    sealed interface ExternalOutcome {
        data object Ok : ExternalOutcome
        /** No password, or a wrong one: ask (again). */
        data object NeedsPassword : ExternalOutcome
        data class Failed(val reason: String) : ExternalOutcome
    }

    /** A file made for one entry, and the bytes the reader may write into it at most. */
    class Target(val file: File, val budget: Long)

    /** The only way an [External] reader gets somewhere to write: same checks as every other format. */
    class ExternalSink internal constructor(private val out: Writer) {
        private var current: File? = null

        /** Where entry [name] goes, or null to skip it (folders are made here, links never followed). */
        fun target(name: String, isDir: Boolean, isLink: Boolean): Target? {
            finishCurrent()
            if (isLink) return null
            if (isDir) { out.dir(name); return null }
            val t = out.external(name) ?: return null
            current = t.file
            return t
        }

        /** The reader finished the whole archive without error: the last entry counts too. */
        fun finish() = finishCurrent()

        internal fun finishCurrent() {
            current?.let { out.externalDone(it) }
            current = null
        }
    }

    /** The archive kind, from the first bytes (the name only tells a tar apart in a compressed file). */
    fun kindOf(f: File): Kind? {
        if (!f.isFile || f.length() < 4) return null
        val head = ByteArray(264)
        val n = runCatching { f.inputStream().use { it.readInto(head) } }.getOrDefault(0)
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

    /**
     * Every volume of the RAR whose first volume is [first], in order: « name.part1.rar »,
     * « name.part2.rar »… (any number of leading zeros), or « name.rar », « name.r00 », « name.r01 »…,
     * « name.s00 »… For a single archive, just [first].
     */
    fun rarVolumes(first: File): List<File> {
        val dir = first.parentFile ?: return listOf(first)
        Regex("^(.*)\\.part(0*1)\\.rar$", RegexOption.IGNORE_CASE).find(first.name)?.let { m ->
            val prefix = m.groupValues[1]
            val volumes = dir.listFiles().orEmpty().mapNotNull { f ->
                Regex("^" + Regex.escape(prefix) + "\\.part(\\d+)\\.rar$", RegexOption.IGNORE_CASE).find(f.name)
                    ?.groupValues?.get(1)?.toIntOrNull()?.let { it to f }
            }.filter { it.second.isFile }.sortedBy { it.first }
            // Only the unbroken run from part 1: a missing part is reported by the reader.
            val run = ArrayList<File>()
            for ((i, v) in volumes.withIndex()) { if (v.first != i + 1) break; run += v.second }
            return run.ifEmpty { listOf(first) }
        }
        val base = first.name.replace(Regex("(?i)\\.rar$"), "")
        if (base == first.name) return listOf(first)
        val list = arrayListOf(first)
        loop@ for (letter in 'r'..'z') {
            for (i in 0..99) {
                val v = dir.listFiles().orEmpty().firstOrNull { it.name.equals(base + ".%c%02d".format(letter, i), ignoreCase = true) }
                if (v == null || !v.isFile) break@loop
                list += v
            }
        }
        return list
    }

    /** Every file of the archive whose first one is [first], [first] included. */
    fun volumes(first: File): List<File> =
        sevenZVolumes(first) ?: if (first.extension.equals("rar", true)) rarVolumes(first) else listOf(first)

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
        rar: External? = null,
    ): Result {
        if (isLaterVolume(archive)) return Result.LaterVolume
        val volumes = sevenZVolumes(archive)
        val kind = if (volumes != null) Kind.SEVEN_Z else kindOf(archive) ?: return Result.Unsupported(Texts.get("files.extract.notArchive"))
        if (kind == Kind.RAR) {
            if (rar == null) return Result.Unsupported(RAR_MISSING, rarExtensionMissing = true)
            return external(rar, rarVolumes(archive), dest, password, limits, cancelled, progress)
        }
        val work = File(dest.parentFile, "." + dest.name + ".extraction")
        work.deleteTree()
        if (!work.mkdirs()) return Result.Failed(Texts.get("files.extract.mkdir", dest.name))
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
            if (out.files == 0) { work.deleteTree()
                return Result.Failed(Texts.get("files.extract.empty")) }
            if (!work.renameTo(dest)) { work.deleteTree()
                return Result.Failed(Texts.get("files.extract.rename")) }
            Result.Done(dest, out.files, out.bytes)
        } catch (e: PasswordRequiredException) {
            work.deleteTree()
            Result.NeedsPassword
        } catch (e: Stop) {
            work.deleteTree()
            Result.Failed(e.message ?: "arrêté")
        } catch (e: Throwable) {
            work.deleteTree()
            // 7z with a wrong password fails while decoding: say so rather than « données corrompues ».
            if (kind == Kind.SEVEN_Z && password != null) Result.NeedsPassword
            else Result.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    /** Shown when a RAR comes and the RAR extension is not there. */
    val RAR_MISSING: String get() = Texts.get("files.extract.rarMissing")

    private fun external(reader: External, volumes: List<File>, dest: File, password: CharArray?, limits: Limits, cancelled: () -> Boolean, progress: (Long) -> Unit): Result {
        val work = File(dest.parentFile, "." + dest.name + ".extraction")
        work.deleteTree()
        if (!work.mkdirs()) return Result.Failed(Texts.get("files.extract.mkdir", dest.name))
        val out = Writer(work, limits, volumes.sumOf { it.length() }, cancelled, progress)
        val sink = ExternalSink(out)
        return try {
            when (val o = reader.extract(volumes, password, sink, cancelled, progress)) {
                ExternalOutcome.Ok -> {
                    sink.finish()
                    if (out.files == 0) { work.deleteTree()
                        return Result.Failed(Texts.get("files.extract.empty")) }
                    out.flushed()
                    if (!work.renameTo(dest)) { work.deleteTree()
                        return Result.Failed(Texts.get("files.extract.rename")) }
                    Result.Done(dest, out.files, out.bytes)
                }

                ExternalOutcome.NeedsPassword -> { work.deleteTree()
                    Result.NeedsPassword }

                is ExternalOutcome.Failed -> { work.deleteTree()
                    Result.Failed(o.reason) }
            }
        } catch (e: Stop) {
            work.deleteTree()
            Result.Failed(e.message ?: "arrêté")
        } catch (e: Throwable) {
            work.deleteTree()
            Result.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    /** Writes entries inside [root] only, counting files and bytes against the limits. */
    internal class Writer(val root: File, val limits: Limits, val sizeIn: Long, val cancelled: () -> Boolean, val progress: (Long) -> Unit) {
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

        /** Really on the storage: the archive may go to the trash next (DG-71). */
        private fun flush(o: java.io.FileOutputStream) {
            runCatching { o.fd.sync() }.onFailure { throw Stop(Texts.get("files.extract.noSpace")) }
        }

        /** [flush] for what an [External] reader wrote. */
        fun flushed() = root.walkTopDown().filter { it.isFile }.forEach { f ->
            if (cancelled()) throw Stop(Texts.get("files.extract.cancelled"))
            java.io.FileOutputStream(f, true).use(::flush)
        }

        /** An empty file for an entry an [External] reader writes, and what it may write there. */
        fun external(name: String): Target? {
            if (cancelled()) throw Stop(Texts.get("files.extract.cancelled"))
            if (++entries > limits.maxEntries) throw Stop(Texts.get("files.extract.tooMany"))
            val f = target(name) ?: return null
            if (f.isDirectory) return null
            f.parentFile?.mkdirs()
            if (!f.exists() && !runCatching { f.createNewFile() }.getOrDefault(false)) return null
            val ratioCap = maxOf(limits.ratioFloor, if (sizeIn > Long.MAX_VALUE / limits.maxRatio) Long.MAX_VALUE else sizeIn * limits.maxRatio)
            val budget = minOf(limits.maxBytes, ratioCap) - bytes
            if (budget <= 0) throw Stop(Texts.get("files.extract.noSpace"))
            return Target(f, budget)
        }

        /** The reader is done with [f]: count it, and check what it really wrote. */
        fun externalDone(f: File) {
            bytes += f.length()
            files++
            if (bytes > limits.maxBytes) throw Stop(Texts.get("files.extract.noSpace"))
            if (bytes > limits.ratioFloor && bytes > sizeIn * limits.maxRatio) throw Stop(Texts.get("files.extract.bomb"))
            progress(bytes)
        }

        fun file(name: String, input: InputStream) {
            if (++entries > limits.maxEntries) throw Stop(Texts.get("files.extract.tooMany"))
            val f = target(name) ?: return
            f.parentFile?.mkdirs()
            f.outputStream().use { o ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    if (cancelled()) throw Stop(Texts.get("files.extract.cancelled"))
                    val n = input.read(buf); if (n < 0) break
                    bytes += n
                    if (bytes > limits.maxBytes) throw Stop(Texts.get("files.extract.noSpace"))
                    if (bytes > limits.ratioFloor && bytes > sizeIn * limits.maxRatio) throw Stop(Texts.get("files.extract.bomb"))
                    o.write(buf, 0, n)
                    progress(bytes)
                }
                flush(o)
            }
            files++
        }
    }

    private fun unzip(f: File, out: Writer) {
        ZipFile.builder().setFile(f).get().use { z ->
            for (e in z.entries) {
                if (e.isDirectory) { out.dir(e.name); continue }
                if (e.isUnixSymlink) continue
                if (e.generalPurposeBit.usesEncryption()) throw Stop(Texts.get("files.extract.zipPassword"))
                if (!z.canReadEntryData(e)) throw Stop(Texts.get("files.extract.zipMethod", (e as ZipArchiveEntry).method))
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
