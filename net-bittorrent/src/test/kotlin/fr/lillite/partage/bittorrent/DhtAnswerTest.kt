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
    /** Decodes [text] and checks [isAnswer]; the node points into the buffer, kept alive until after the check. */
    private fun answer(text: String): Boolean {
        LibTorrent.version()
        val buffer = Vectors.bytes2byte_vector(text.toByteArray())
        val node = bdecode_node()
        val ec = error_code()
        bdecode_node.bdecode(buffer, node, ec)
        assertTrue(ec.message(), ec.value() == 0)
        val result = isAnswer(node)
        java.lang.ref.Reference.reachabilityFence(buffer)
        return result
    }

    @Test fun timeoutIsEmptyWithoutCrashing() {
        LibTorrent.version()
        assertFalse(isAnswer(bdecode_node()))
    }

    @Test fun emptyDictionaryIsEmpty() = assertFalse(answer("de"))

    @Test fun notADictionaryIsEmpty() = assertFalse(answer("li1ee"))

    @Test fun realAnswerCounts() = assertTrue(answer("d1:rd2:id20:abcdefghij0123456789e1:t2:aa1:y1:re"))
}
