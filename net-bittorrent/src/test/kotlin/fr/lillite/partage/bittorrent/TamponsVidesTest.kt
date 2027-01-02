package fr.lillite.partage.bittorrent

import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.libtorrent4j.LibTorrent
import org.libtorrent4j.Vectors
import org.libtorrent4j.swig.add_torrent_params
import org.libtorrent4j.swig.bdecode_node
import org.libtorrent4j.swig.error_code
import org.libtorrent4j.swig.libtorrent

/**
 * Empty buffers handed to the native bindings (fichier de reprise vide, réponse vide, .torrent
 * vide). The bindings took `&buffer[0]` of the vector, which is undefined on an empty vector: the
 * robot AddressSanitizer (contrôles de bornes de libstdc++) stopped the JVM there. They now pass
 * `buffer.data()`; each call must return an error, never crash.
 */
class TamponsVidesTest {
    private val vide get() = Vectors.bytes2byte_vector(ByteArray(0))

    @Test fun resumeDataVide() {
        LibTorrent.version()
        val ec = error_code()
        libtorrent.read_resume_data_ex(vide, ec)
        assertNotEquals(0, ec.value())
    }

    @Test fun bdecodeVide() {
        LibTorrent.version()
        val ec = error_code()
        val buffer = vide
        bdecode_node.bdecode(buffer, bdecode_node(), ec)
        assertNotEquals(0, ec.value())
        java.lang.ref.Reference.reachabilityFence(buffer)
    }

    @Test fun torrentVide() {
        LibTorrent.version()
        val ec = error_code()
        add_torrent_params.load_torrent_buffer(vide, ec)
        assertNotEquals(0, ec.value())
    }
}
