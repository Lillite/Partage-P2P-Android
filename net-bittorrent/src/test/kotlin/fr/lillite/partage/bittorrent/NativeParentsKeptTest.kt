package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.files.deleteTree
import org.junit.Assert.assertEquals
import org.junit.Test
import org.libtorrent4j.FileStorage
import org.libtorrent4j.SessionManager
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.Vectors
import org.libtorrent4j.swig.add_torrent_params
import org.libtorrent4j.swig.bdecode_node
import org.libtorrent4j.swig.byte_vector
import org.libtorrent4j.swig.error_code
import java.lang.ref.WeakReference
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.io.path.createTempDirectory

/**
 * DG-81: an object of libtorrent read inside another one keeps that other one. Java freed the decoded
 * .torrent while libtorrent still read its « info » part, and the app stopped (SIGSEGV).
 */
class NativeParentsKeptTest {
    private fun collected(ref: WeakReference<*>): Boolean {
        repeat(20) {
            System.gc()
            System.runFinalization()
            if (ref.get() == null) return true
            Thread.sleep(10)
        }
        return false
    }

    /** A .torrent of [n] small files: long enough to read for a collection to fall inside. */
    private fun torrent(n: Int): ByteArray {
        val files = (0 until n).joinToString("") { i ->
            val name = "fichier-$i.bin"
            "d6:lengthi16384e4:pathl${name.length}:${name}ee"
        }
        val head = "d4:infod5:filesl${files}e4:name5:essai12:piece lengthi16777216e6:pieces"
        val pieces = ByteArray(((n * 16384L + 16777215) / 16777216 * 20).toInt()) { 7 }
        return "$head${pieces.size}:".toByteArray() + pieces + "ee".toByteArray()
    }

    private fun decoded(): Triple<bdecode_node, WeakReference<bdecode_node>, WeakReference<byte_vector>> {
        val buffer = Vectors.bytes2byte_vector(torrent(3))
        val root = bdecode_node()
        assertEquals(0, bdecode_node.bdecode(buffer, root, error_code()))
        return Triple(root.dict_find_dict_ex("info"), WeakReference(root), WeakReference(buffer))
    }

    private fun readAPartOfADecodedTorrent(): Pair<WeakReference<bdecode_node>, WeakReference<byte_vector>> {
        val (info, root, buffer) = decoded()
        assertEquals(false, collected(root))
        assertEquals(false, collected(buffer))
        assertEquals("essai", info.dict_find_string_value_ex("name"))
        return root to buffer
    }

    @Test
    fun aPartOfADecodedTorrentKeepsTheWhole() {
        val (root, buffer) = readAPartOfADecodedTorrent()
        assertEquals("nothing is kept for ever", true, collected(root))
        assertEquals(true, collected(buffer))
    }

    /** Its own method: once it is left, nothing on the stack names these objects any more. */
    private fun readTheFileListOfADescription(): WeakReference<add_torrent_params> {
        val (fs, atp) = described()
        assertEquals(false, collected(atp))
        assertEquals(3, fs.numFiles())
        return atp
    }

    private fun described(): Pair<FileStorage, WeakReference<add_torrent_params>> {
        val atp = add_torrent_params()
        atp.set_ti(TorrentInfo(torrent(3)).swig())
        return TorrentInfo(atp.ti_ptr()).files() to WeakReference(atp)
    }

    @Test
    fun theFileListKeepsTheDescriptionItComesFrom() {
        assertEquals("nothing is kept for ever", true, collected(readTheFileListOfADescription()))
    }

    /** The bytes of a description are read after the last mention of it, as for a .torrent given back to the user. */
    @Test
    fun theBytesOfADescriptionStayReadable() {
        val (span, info) = TorrentInfo(torrent(3)).swig().let { it.get_info_section() to WeakReference(it) }
        val before = (0 until span.size().toInt()).map { span.at(it.toLong()) }
        assertEquals(false, collected(info))
        assertEquals(before, (0 until span.size().toInt()).map { span.at(it.toLong()) })
    }

    /** A torrent removed while its file list is read: the session frees its description, Java keeps its own share. */
    @Test
    fun theFileListOutlivesARemovedTorrent() {
        val dir = createTempDirectory("retire").toFile()
        val session = SessionManager()
        session.start()
        try {
            session.download(TorrentInfo(torrent(REMOVED)), dir)
            val added = session.swig().get_torrents()
            assertEquals(1, added.size)
            val h = TorrentHandle(added[0])
            val share = h.swig().torrent_file_shared()
            val (files, held) = FileStorage(share.get().layout()) to WeakReference(share)
            session.swig().remove_torrent(h.swig())
            val end = System.nanoTime() + 20_000_000_000
            while (h.isValid && System.nanoTime() < end) Thread.sleep(20)
            assertEquals("the torrent is gone", false, h.isValid)
            assertEquals("its share is held as long as the list is read", false, collected(held))
            (0 until REMOVED).forEach { assertEquals("fichier-$it.bin", files.fileName(it)) }
        } finally {
            session.stop()
            dir.deleteTree()
        }
    }

    /** The crash itself: big .torrent files decoded by several threads while Java collects without a pause. */
    @Test
    fun decodingHoldsWhileJavaCollects() {
        val bytes = torrent(FILES)
        // Compiled code forgets a variable after its last use, as the app's own code does; interpreted code does not.
        val small = torrent(1)
        repeat(WARM_UP) { TorrentInfo(small) }
        val over = AtomicBoolean()
        val gc = thread {
            while (!over.get()) {
                System.gc()
                System.runFinalization()
            }
        }
        val pool = Executors.newFixedThreadPool(READERS)
        try {
            // get(): a failure of a reader is a failure of the test
            List(READERS) { pool.submit { repeat(ROUNDS) { assertEquals(FILES, TorrentInfo(bytes).numFiles()) } } }.forEach { it.get() }
        } finally {
            over.set(true)
            pool.shutdownNow()
            gc.join()
        }
    }

    private companion object {
        const val REMOVED = 50_000
        const val WARM_UP = 30_000
        const val READERS = 4
        const val FILES = 150_000
        const val ROUNDS = 15
    }
}
