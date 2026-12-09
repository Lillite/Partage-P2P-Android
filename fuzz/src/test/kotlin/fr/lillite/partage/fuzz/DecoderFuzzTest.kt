package fr.lillite.partage.fuzz

import com.code_intelligence.jazzer.api.FuzzedDataProvider
import com.code_intelligence.jazzer.junit.FuzzTest
import fr.lillite.partage.core.Links
import fr.lillite.partage.core.SearchExpr
import org.dkf.jed2k.exception.JED2KException
import org.dkf.jed2k.protocol.PacketCombiner
import org.dkf.jed2k.protocol.PacketHeader
import org.dkf.jed2k.protocol.PacketKey
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Whatever a server, a client or a Kad node sends, decoding may fail with an error the engine
 * catches (it then drops the packet or the link), never with an Error (memory, stack) or a hang.
 * Jazzer mutates inputs to reach new code; a finding is saved under src/test/resources.
 */
class DecoderFuzzTest {
    private fun keys(combiner: Class<*>, field: String): List<PacketKey> {
        val f = combiner.getDeclaredField(field).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        return (f.get(null) as Map<PacketKey, *>).keys.sortedWith(compareBy({ it.protocol }, { it.packet }))
    }

    private val server = org.dkf.jed2k.protocol.server.PacketCombiner()
    private val serverKeys = keys(org.dkf.jed2k.protocol.server.PacketCombiner::class.java, "supportedPacketsServer")
    private val client = org.dkf.jed2k.protocol.client.PacketCombiner()
    private val clientKeys = keys(org.dkf.jed2k.protocol.client.PacketCombiner::class.java, "supportedPacketsClient")
    private val kad = org.dkf.jed2k.protocol.kad.PacketCombiner()
    private val kadKeys = keys(org.dkf.jed2k.protocol.kad.PacketCombiner::class.java, "supportedPacketsKad")

    private fun decode(combiner: PacketCombiner, keys: List<PacketKey>, data: FuzzedDataProvider) {
        val key = data.pickValue(keys)
        val payload = data.consumeRemainingAsBytes()
        val header = PacketHeader().apply { reset(key, payload.size + 1) } // the size counts the opcode
        val buffer = ByteBuffer.wrap(payload.copyOf(combiner.serviceSize(header))).order(ByteOrder.LITTLE_ENDIAN)
        try {
            combiner.unpack(header, buffer)
        } catch (_: JED2KException) {
        } catch (_: RuntimeException) {
            // Connection and the Kad tracker close the link or drop the datagram on these.
        }
    }

    @FuzzTest(maxDuration = "5m") fun serverPackets(data: FuzzedDataProvider) = decode(server, serverKeys, data)
    @FuzzTest(maxDuration = "5m") fun clientPackets(data: FuzzedDataProvider) = decode(client, clientKeys, data)
    @FuzzTest(maxDuration = "5m") fun kadPackets(data: FuzzedDataProvider) = decode(kad, kadKeys, data)

    /** Links come from web pages, other apps and the clipboard. */
    @FuzzTest(maxDuration = "5m")
    fun links(data: FuzzedDataProvider) {
        val prefix = data.pickValue(listOf("magnet:?", "ed2k://|file|", "ed2k://|server|", "ed2k://|serverlist|", "ed2k://|nodeslist|", ""))
        val parsed = Links.parse(prefix + data.consumeRemainingAsString())
        if (parsed is fr.lillite.partage.core.ParsedLink.Ed2kFile) {
            // A name from a link must never leave the download folder.
            check(!parsed.name.contains('/') && !parsed.name.contains('\\') && parsed.name != ".." && parsed.name != ".") { parsed.name }
        }
    }

    /** Advanced search expressions (AND, OR, NOT, brackets, quotes). */
    @FuzzTest(maxDuration = "5m")
    fun searchExpressions(data: FuzzedDataProvider) {
        val text = data.consumeString(4_000)
        try {
            SearchExpr.parse(text).matches(data.consumeRemainingAsString())
        } catch (_: IllegalArgumentException) {
        } catch (_: IllegalStateException) {
        }
    }
}
