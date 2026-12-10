package fr.lillite.partage.bittorrent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.LibTorrent
import org.libtorrent4j.Vectors
import org.libtorrent4j.swig.bdecode_node
import org.libtorrent4j.swig.error_code

/**
 * DHT ping answers (OPT-3). A timed-out request yields a default node: reading its size used to
 * crash the whole process in native code (seen by the monkey on the optimised build, API 37).
 */
class DhtAnswerTest {
    private fun decode(text: String): Pair<bdecode_node, Any> {
        LibTorrent.version()
        val buffer = Vectors.bytes2byte_vector(text.toByteArray())
        val node = bdecode_node()
        val ec = error_code()
        bdecode_node.bdecode(buffer, node, ec)
        assertTrue(ec.message(), ec.value() == 0)
        return node to buffer // The node points into the buffer: keep it alive.
    }

    @Test fun timeoutIsEmptyWithoutCrashing() {
        LibTorrent.version()
        assertTrue(isEmptyDhtAnswer(bdecode_node()))
    }

    @Test fun emptyDictionaryIsEmpty() {
        val (node, _) = decode("de")
        assertTrue(isEmptyDhtAnswer(node))
    }

    @Test fun notADictionaryIsEmpty() {
        val (node, _) = decode("li1ee")
        assertTrue(isEmptyDhtAnswer(node))
    }

    @Test fun realAnswerCounts() {
        val (node, keep) = decode("d1:rd2:id20:abcdefghij0123456789e1:t2:aa1:y1:re")
        assertFalse(isEmptyDhtAnswer(node))
        check(keep !== node)
    }
}
