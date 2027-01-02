package fr.lillite.partage.core.index

import fr.lillite.partage.core.Bencoding
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.GZIPOutputStream

/** RS-94, RS-95: every list format told by its bytes, read row after row, through nested archives. */
class DataSetFormatsTest {
    private fun h(n: Int) = "%040x".format(n)
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    private fun torrentFile(
        name: String,
        private: Boolean = false,
        files: List<Pair<String, Long>>? = null,
        v2Only: Boolean = false,
        announce: String = "udp://t.example:1337",
    ): Pair<ByteArray, String> {
        val info = linkedMapOf<String, Any>("name" to Bencoding.utf8(name), "piece length" to 16384L)
        if (!v2Only) info["pieces"] = ByteArray(20)
        if (v2Only) {
            info["meta version"] = 2L
            info["file tree"] = mapOf(name to mapOf("" to mapOf("length" to 1234L, "pieces root" to ByteArray(32))))
        }
        if (files == null) {
            if (!v2Only) info["length"] = 1234L
        } else {
            info["files"] = files.map { (p, l) -> mapOf("length" to l, "path" to p.split('/').map(Bencoding::utf8)) }
        }
        if (private) info["private"] = 1L
        val infoBytes = Bencoding.encode(info)
        val top = Bencoding.encode(mapOf("announce" to Bencoding.utf8(announce), "creation date" to 1_700_000_000L, "info" to Bencoding.Raw(infoBytes)))
        return top to hex(MessageDigest.getInstance("SHA-1").digest(infoBytes))
    }

    @Test fun rs94EachKindIsToldByItsBytes() {
        assertEquals(DataSetFormats.Kind.MAGNETS, DataSetFormats.detect("\n magnet:?xt=urn:btih:${h(1)}&dn=a\n".toByteArray()))
        assertEquals(DataSetFormats.Kind.TORRENT, DataSetFormats.detect(torrentFile("x").first))
        assertEquals(DataSetFormats.Kind.JSON, DataSetFormats.detect("""[{"info_hash":"${h(1)}"}]""".toByteArray()))
        assertEquals(DataSetFormats.Kind.JSON, DataSetFormats.detect("""{"infoHash":"${h(1)}","name":"a"}""".toByteArray()))
        assertEquals(DataSetFormats.Kind.RSS, DataSetFormats.detect("<?xml version=\"1.0\"?><rss><channel><item><infohash>x</infohash>".toByteArray()))
        assertEquals(DataSetFormats.Kind.PGDUMP, DataSetFormats.detect(listOf("--", "-- PostgreSQL database dump", "--", "").joinToString("\n").toByteArray()))
        assertNull(DataSetFormats.detect("bonjour\n".toByteArray()))
        assertNull(DataSetFormats.detect(ByteArray(64) { (it * 37).toByte() }))
    }

    @Test fun rs94MagnetLinesKeepNameSizeAndBothHashForms() {
        val b32 = "MFRGGZDFMZTWQ2LKNNWG23TPOBYXE43U"
        val text = listOf(
            "magnet:?xt=urn:btih:${h(7)}&dn=Big+Buck%20Bunny&xl=263420",
            "pas un lien",
            "magnet:?xt=urn:btih:$b32&dn=base32",
            "magnet:?xt=urn:btmh:1220${"ab".repeat(32)}&dn=v2 seul",
            "magnet:?xt=urn:btih:${h(8)}",
        ).joinToString("\n")
        val tally = DataSetFormats.Tally()
        val got = DataSetFormats.magnets(text.byteInputStream(), now = 5L, tally = tally).toList()
        // RS-114: the v2 hash alone is kept, counted apart
        assertEquals(listOf(h(7), IndexImport.hashOf(b32), "ab".repeat(32)), got.map { it.hash })
        assertEquals("v2 seul", got[2].name)
        assertEquals("« + » vaut une espace, comme pour libtorrent", "Big Buck Bunny", got[0].name)
        assertEquals(263420L, got[0].size)
        assertEquals(1, tally.v2Only)
        assertEquals("un lien sans nom", 1, tally.unreadable)
    }

    @Test fun rs94TorrentFilesGiveTheirHashFilesAndDate() {
        val (one, hash1) = torrentFile("Film")
        val t1 = DataSetFormats.torrent(one.inputStream(), now = 2_000_000_000_000L).single()
        assertEquals(hash1, t1.hash)
        assertEquals(1234L, t1.size)
        assertEquals(1_700_000_000_000L, t1.seen)
        val (many, hash2) = torrentFile("Série", files = listOf("S01/e1.mkv" to 10L, "S01/e2.mkv" to 20L))
        val t2 = DataSetFormats.torrent(many.inputStream()).single()
        assertEquals(hash2, t2.hash)
        assertEquals(30L, t2.size)
        assertEquals(2, t2.files)
        assertEquals(listOf("S01/e1.mkv", "S01/e2.mkv"), t2.paths)
    }

    @Test fun rs94PrivateTorrentsStayOutAndV2OnlyOnesAreCounted() {
        val tally = DataSetFormats.Tally()
        assertTrue(DataSetFormats.torrent(torrentFile("privé", private = true).first.inputStream(), tally = tally).toList().isEmpty())
        val v2 = DataSetFormats.torrent(torrentFile("v2", v2Only = true).first.inputStream(), tally = tally).single()
        assertEquals("un seul fichier : son nom", listOf("v2"), v2.paths)
        assertEquals(1234L, v2.size)
        assertTrue(isV2Hash(v2.hash))
        // without « meta version » 2 and a file tree, a dictionary without pieces is no torrent
        val broken = Bencoding.encode(mapOf("info" to mapOf("name" to Bencoding.utf8("rien"), "piece length" to 16384L)))
        assertTrue(DataSetFormats.torrent(broken.inputStream(), tally = tally).toList().isEmpty())
        assertTrue(DataSetFormats.torrent("d4:infoi1ee".byteInputStream(), tally = tally).toList().isEmpty())
        assertEquals(1, tally.privates)
        assertEquals(1, tally.v2Only)
        assertEquals(2, tally.unreadable)
    }

    @Test fun rs104APrivateTrackersTorrentWithoutTheFlagStaysOutToo() {
        val tally = DataSetFormats.Tally()
        // a personal key in the announce: a private tracker's torrent, never asked to the DHT or the public trackers
        val keyed = torrentFile("Sans drapeau", announce = "https://tracker.example/announce?passkey=0123456789abcdef0123456789abcdef").first
        assertTrue(DataSetFormats.torrent(keyed.inputStream(), tally = tally).toList().isEmpty())
        assertEquals(1, tally.privates)
        assertEquals(1, DataSetFormats.torrent(torrentFile("Public").first.inputStream(), tally = DataSetFormats.Tally()).toList().size)
    }

    @Test fun rs94JsonLinesAndArraysOfBitmagnetAndApibay() {
        val lines = """{"infoHash":"${h(1)}","name":"Un","size":10,"publishedAt":"2024-05-01T10:00:00Z","contentType":"movie","source":"rarbg"}
{"infoHash":"${h(2)}","name":"Deux","size":20,"private":true}
{"infoHash":"court","name":"Trois"}
"""
        val tally = DataSetFormats.Tally()
        val a = DataSetFormats.json(lines.byteInputStream(), now = Long.MAX_VALUE, tally = tally).toList()
        assertEquals(listOf(h(1)), a.map { it.hash })
        assertEquals(java.time.Instant.parse("2024-05-01T10:00:00Z").toEpochMilli(), a[0].seen)
        assertEquals(1, tally.privates)
        assertEquals(1, tally.unreadable)
        val apibay = """[{"id":"1","name":"Quatre","info_hash":"${h(4).uppercase()}","leechers":"3","seeders":"9","num_files":"2","size":"4000","added":"1600000000"}]"""
        val b = DataSetFormats.json(apibay.byteInputStream(), now = Long.MAX_VALUE).single()
        assertEquals(h(4), b.hash)
        assertEquals(9, b.seeds)
        assertEquals(3, b.peers)
        assertEquals(4000L, b.size)
        assertEquals(1_600_000_000_000L, b.seen)
    }

    @Test fun rs94AcademicTorrentsRss() {
        val xml = """<?xml version="1.0" encoding="UTF-8"?><rss version="2.0"><channel><title>Academic Torrents</title>
<item><title><![CDATA[ImageNet & co]]></title><category>Dataset</category><infohash>${h(5)}</infohash><size>1000</size><pubDate>Tue, 03 Jun 2008 11:05:30 GMT</pubDate></item>
<item><title>Cours d&apos;été</title><infohash>${h(6)}</infohash><size>2000</size></item>
<item><title>sans empreinte</title></item>
</channel></rss>"""
        val tally = DataSetFormats.Tally()
        val got = DataSetFormats.rss(xml.byteInputStream(), now = Long.MAX_VALUE, tally = tally).toList()
        assertEquals(listOf("ImageNet & co", "Cours d'été"), got.map { it.name })
        assertEquals(java.time.Instant.parse("2008-06-03T11:05:30Z").toEpochMilli(), got[0].seen)
        assertEquals(2000L, got[1].size)
        assertEquals(1, tally.unreadable)
    }

    @Test fun rs94PostgresTextDumpOfBitmagnet() {
        val dump = """--
-- PostgreSQL database dump
--
SET client_encoding = 'UTF8';
COPY public.torrents (info_hash, name, size, private, created_at, updated_at) FROM stdin;
\\x${h(9)}	Neuf\tavec tab	900	f	2023-01-02 03:04:05+00	2023-01-02 03:04:05+00
\\x${h(10)}	Privé	10	t	2023-01-02 03:04:05+00	\N
\.
COPY public.torrent_files (info_hash, index, path, size) FROM stdin;
\\x${h(9)}	0	a.mkv	900
\.
"""
        val tally = DataSetFormats.Tally()
        val got = DataSetFormats.pgDump(dump.byteInputStream(), now = Long.MAX_VALUE, tally = tally).toList()
        assertEquals(listOf(h(9)), got.map { it.hash })
        assertEquals("Neuf\tavec tab", got[0].name)
        assertEquals(900L, got[0].size)
        assertEquals(1, tally.privates)
        assertEquals("le bloc des fichiers, sans nom, est passé sans compter d'erreur", 0, tally.unreadable)
    }

    @Test fun rs94PirateBayCsvWithBase64HashesAndEnglishDates() {
        val raw = ByteArray(20) { (it + 1).toByte() }
        val csv = "#ADDED;HASH(B64);NAME;SIZE(BYTES)\n2008-Dec-17 08:12:18;${Base64.getEncoder().encodeToString(raw)};Un film;1234\n"
        val t = IndexImport.csv(csv.byteInputStream(), now = Long.MAX_VALUE).single()
        assertEquals(hex(raw), t.hash)
        assertEquals(1234L, t.size)
        assertEquals(java.time.Instant.parse("2008-12-17T08:12:18Z").toEpochMilli(), t.seen)
    }

    private fun gz(b: ByteArray) = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(b) } }.toByteArray()

    private fun tar(vararg files: Pair<String, ByteArray>) = ByteArrayOutputStream().also { o ->
        TarArchiveOutputStream(o).use { t ->
            files.forEach { (n, b) ->
                t.putArchiveEntry(TarArchiveEntry(n).apply { size = b.size.toLong() })
                t.write(b)
                t.closeArchiveEntry()
            }
        }
    }.toByteArray()

    private fun zip(vararg files: Pair<String, ByteArray>) = ByteArrayOutputStream().also { o ->
        ZipArchiveOutputStream(o).use { z ->
            files.forEach { (n, b) ->
                z.putArchiveEntry(ZipArchiveEntry(n))
                z.write(b)
                z.closeArchiveEntry()
            }
        }
    }.toByteArray()

    @Test fun rs95NestedArchivesAreReadAsStreamsEntryAfterEntry() {
        val csv = "infohash;name;size_bytes\n${h(11)};Onze;11\n".toByteArray()
        val (tor, hash) = torrentFile("Torrent zippé")
        val magnets = "magnet:?xt=urn:btih:${h(12)}&dn=Douze\n".toByteArray()
        val bz = ByteArrayOutputStream().also { o -> BZip2CompressorOutputStream(o).use { it.write(magnets) } }.toByteArray()
        val xz = ByteArrayOutputStream().also { o -> XZCompressorOutputStream(o).use { it.write(csv) } }.toByteArray()
        val archive = gz(tar("liste.csv" to csv, "torrents.zip" to zip("a.torrent" to tor), "liens.txt.bz2" to bz, "dossier/b.csv.xz" to xz))
        val seen = ArrayList<String>()
        val hashes = ArrayList<String>()
        for (e in DataSetArchive.entries(archive.inputStream())) {
            seen += e.path
            val head = e.head()
            val rows = if (IndexImport.detect(head) == IndexImport.Format.CSV) IndexImport.csv(e.input)
            else DataSetFormats.read(DataSetFormats.detect(head)!!, e.input)
            hashes += rows.map { it.hash }
        }
        assertEquals(listOf("liste.csv", "torrents.zip/a.torrent", "liens.txt.bz2", "dossier/b.csv.xz"), seen)
        assertEquals(listOf(h(11), hash, h(12), h(11)), hashes)
    }

    @Test fun rs95SevenZIsRefusedWithItsReason() {
        val sevenZ = byteArrayOf('7'.code.toByte(), 'z'.code.toByte(), 0xbc.toByte(), 0xaf.toByte(), 0x27, 0x1c, 0, 4)
        val e2 = runCatching { DataSetArchive.entries(sevenZ.inputStream()).toList() }.exceptionOrNull() as DataSetArchive.Unsupported
        assertEquals(DataSetArchive.Layer.SEVEN_Z, e2.layer)
        assertEquals("un fichier simple passe tel quel", listOf(""), DataSetArchive.entries("bonjour".byteInputStream()).map { it.path }.toList())
    }

    // An entry is read before the next one is asked for (first(), not single(): the zstd layer is closed once its files are all asked for).
    @Test fun rs98ZstdIsReadFrameAfterFrameEvenInsideATar() {
        assertTrue("décodeur chargé sur la machine de test", ZstdDecoder.available)
        val csv = listOf("infohash;name;size_bytes", "${h(31)};Un;1", "${h(32)};Deux;2").joinToString("\n") + "\n"
        val half = csv.length / 2
        // two frames, one after the other (as zstd writes when files are joined)
        val frames = com.github.luben.zstd.Zstd.compress(csv.take(half).toByteArray()) + com.github.luben.zstd.Zstd.compress(csv.drop(half).toByteArray())
        val read = DataSetArchive.entries(frames.inputStream()).first().input.readBytes().toString(Charsets.UTF_8)
        assertEquals(csv, read)
        // a .tar.zst of two lists
        val tar = java.io.ByteArrayOutputStream().also { b ->
            org.apache.commons.compress.archivers.tar.TarArchiveOutputStream(b).use { t ->
                listOf("a.csv" to csv, "b.txt" to "magnet:?xt=urn:btih:${h(33)}&dn=Trois\n").forEach { (name, text) ->
                    val bytes = text.toByteArray()
                    t.putArchiveEntry(org.apache.commons.compress.archivers.tar.TarArchiveEntry(name).apply { size = bytes.size.toLong() })
                    t.write(bytes)
                    t.closeArchiveEntry()
                }
            }
        }.toByteArray()
        val tarZst = com.github.luben.zstd.Zstd.compress(tar, 19)
        val hashes = DataSetArchive.entries(tarZst.inputStream()).map { e ->
            e.path to if (e.path.endsWith(".csv")) IndexImport.csv(e.input).map { it.hash }.toList() else DataSetFormats.magnets(e.input).map { it.hash }.toList()
        }.toList()
        assertEquals(listOf("a.csv" to listOf(h(31), h(32)), "b.txt" to listOf(h(33))), hashes)
    }

    @Test fun rs98AWindowBiggerThanThePhoneTakesIsRefusedWithItsReason() {
        val out = java.io.ByteArrayOutputStream()
        com.github.luben.zstd.ZstdOutputStream(out).use { z ->
            z.setLong(30)
            z.setWindowLog(30)
            // written in two flushed parts: libzstd cannot shrink the window to the content size
            z.write("infohash;name;size_bytes\n".toByteArray())
            z.flush()
            z.write("${h(34)};Long;1\n".toByteArray())
        }
        val failed = runCatching { DataSetArchive.entries(out.toByteArray().inputStream()).first().input.readBytes() }.exceptionOrNull()
        assertTrue("$failed", failed is DataSetArchive.Unsupported && failed.layer == DataSetArchive.Layer.ZSTD)
    }

    @Test fun rs98ACutZstdFileFailsInsteadOfGivingHalfALine() {
        // random hashes compress little: several blocks, cut in the middle of one
        val random = java.util.Random(7)
        val csv = "infohash;name;size_bytes\n" + (1..8_000).joinToString("") { "%016x%016x%08x;Nom $it;$it\n".format(random.nextLong(), random.nextLong(), random.nextInt()) }
        val whole = com.github.luben.zstd.Zstd.compress(csv.toByteArray())
        assertTrue("plusieurs blocs", whole.size > 200_000)
        val cut = whole.copyOf(whole.size / 2)
        val read = ArrayList<String>()
        val failed = runCatching { DataSetArchive.entries(cut.inputStream()).first().let { e -> IndexImport.csv(e.input).forEach { read += it.hash } } }.exceptionOrNull()
        assertTrue("coupé : une erreur, pas une fin silencieuse ($failed)", failed is java.io.IOException)
        assertTrue("le début était lu", read.isNotEmpty())
        assertTrue("aucune ligne coupée gardée", read.all { it.length == 40 })
    }

    @Test fun rs94CsvRowsMarkedPrivateStayOutAndBadRowsAreCounted() {
        val csv = listOf("info_hash,name,size,private", "${h(20)},Public,1,f", "${h(21)},Prive,1,t", "court,Mauvais,1,f", "").joinToString("\n")
        val tally = DataSetFormats.Tally()
        assertEquals(listOf(h(20)), IndexImport.csv(csv.byteInputStream(), tally = tally).map { it.hash }.toList())
        assertEquals(1, tally.privates)
        assertEquals(1, tally.unreadable)
    }

    @Test fun rs94WrappedJsonUpperCaseMonthsAndTrackerlessTorrents() {
        val wrapped = """{"torrents":[{"info_hash":"${h(22)}","name":"Dans un tableau"},{"info_hash":"${h(23)}","name":"Second"}]}"""
        assertEquals(listOf(h(22), h(23)), DataSetFormats.json(wrapped.byteInputStream(), now = Long.MAX_VALUE).map { it.hash }.toList())
        assertEquals(IndexImport.timeOf("2008-Dec-17 08:12:18"), IndexImport.timeOf("2008-DEC-17 08:12:18"))
        val comment = Bencoding.encode(linkedMapOf("comment" to Bencoding.utf8("x".repeat(5000)), "info" to mapOf("length" to 1L, "name" to Bencoding.utf8("sans tracker"), "piece length" to 16384L, "pieces" to ByteArray(20))))
        assertEquals("long commentaire, sans tracker : reconnu quand même", DataSetFormats.Kind.TORRENT, DataSetFormats.detect(comment.copyOf(DataSetArchive.HEAD_BYTES)))
    }

    @Test fun rs95ARefusedFileInsideAnArchiveLetsTheNextOnesThrough() {
        val sevenZ = byteArrayOf('7'.code.toByte(), 'z'.code.toByte(), 0xbc.toByte(), 0xaf.toByte(), 0x27, 0x1c, 0, 4)
        val csv = "infohash;name\n${h(24)};Après\n".toByteArray()
        val got = DataSetArchive.entries(gz(tar("a.7z" to sevenZ, "b.csv" to csv)).inputStream()).map { e ->
            e.path to (e.refused?.layer ?: IndexImport.csv(e.input).single().hash)
        }.toList()
        assertEquals(listOf("a.7z" to DataSetArchive.Layer.SEVEN_Z, "b.csv" to h(24)), got)
    }

    @Test fun rs95ConcatenatedGzipPaddingAndDepthAreHandled() {
        val a = "infohash;name\n${h(25)};Un\n".toByteArray()
        val b = "${h(26)};Deux\n".toByteArray()
        val padded = gz(a) + gz(b) + ByteArray(512)
        val trickle = object : java.io.FilterInputStream(padded.inputStream()) {
            override fun available() = 0
            override fun read(buf: ByteArray, off: Int, len: Int) = super.read(buf, off, minOf(len, 7))
        }
        val e = DataSetArchive.entries(trickle).single()
        assertEquals("deux membres lus, bourrage final toléré", listOf(h(25), h(26)), IndexImport.csv(e.input).map { it.hash }.toList())
        var nest = a
        repeat(8) { i -> nest = tar("n$i.tar" to nest) }
        val deep = DataSetArchive.entries(nest.inputStream()).single()
        assertEquals("une archive trop emboîtée s'arrête", DataSetArchive.Layer.TAR, deep.refused?.layer)
    }

    @Test fun rs114AV2OnlyTorrentIsKeptUnderItsSha256WithItsFileTree() {
        fun leaf(length: Long) = mapOf("" to mapOf("length" to length, "pieces root" to ByteArray(32)))

        // keys are written as ISO-8859-1 (byte for byte): a UTF-8 path is given as its bytes
        fun key(s: String) = String(s.toByteArray(Charsets.UTF_8), Charsets.ISO_8859_1)
        val tree = mapOf(
            "Saison 1" to mapOf(key("é1.mkv") to leaf(10L), key("é2.mkv") to leaf(20L)),
            "lisez-moi.txt" to leaf(3L),
        )
        val info = linkedMapOf<String, Any>(
            "file tree" to tree, "meta version" to 2L, "name" to Bencoding.utf8("Série v2"), "piece length" to 16384L,
        )
        val infoBytes = Bencoding.encode(info)
        val top = Bencoding.encode(mapOf("info" to Bencoding.Raw(infoBytes), "piece layers" to emptyMap<String, Any>()))
        val tally = DataSetFormats.Tally()
        val t = DataSetFormats.torrent(top.inputStream(), tally = tally).single()
        assertEquals(hex(MessageDigest.getInstance("SHA-256").digest(infoBytes)), t.hash)
        assertTrue(isV2Hash(t.hash))
        assertEquals(33L, t.size)
        assertEquals(3, t.files)
        assertEquals(setOf("Saison 1/é1.mkv", "Saison 1/é2.mkv", "lisez-moi.txt"), t.paths.toSet())
        assertEquals(1, tally.v2Only)
    }

    @Test fun rs114V2HashesAreReadInListsToo() {
        val v2 = "cd".repeat(32)
        assertEquals(v2, IndexImport.hashOf(v2.uppercase()))
        assertEquals(v2, IndexImport.hashOf("urn:btmh:1220$v2"))
        assertEquals(null, IndexImport.hashOf("0".repeat(64)))
        val hybrid = DataSetFormats.magnet("magnet:?xt=urn:btih:${h(3)}&xt=urn:btmh:1220$v2&dn=hybride")!!
        assertEquals("un hybride garde son v1", h(3), hybrid.hash)
        assertEquals("xt.1 lu comme xt", v2, DataSetFormats.magnet("magnet:?xt.1=urn:btmh:1220$v2&dn=numérotés")!!.hash)
        // behind btmh, exactly a SHA-256; behind btih, never one
        assertEquals(null, IndexImport.hashOf("urn:btmh:1220${h(4)}"))
        assertEquals(null, IndexImport.hashOf("urn:btmh:1220" + "A".repeat(32)))
        assertEquals(null, IndexImport.hashOf("urn:btih:$v2"))
        assertEquals(null, DataSetFormats.magnet("magnet:?xt=urn:btmh:1220${h(4)}&dn=tronqué"))
    }
}
