package fr.lillite.partage.fuzz

import com.code_intelligence.jazzer.api.FuzzedDataProvider
import com.code_intelligence.jazzer.junit.FuzzTest
import fr.lillite.partage.core.SharedIndex
import fr.lillite.partage.core.chat.ChatCodec
import fr.lillite.partage.ed2k.Directory
import fr.lillite.partage.ed2k.LanCast
import fr.lillite.partage.ed2k.Stun
import org.dkf.jed2k.protocol.kad.KadSearchEntry
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Partage P2P's own frames, read from other Partage clients or from anyone on the network:
 * chat (OP_PPCHAT), the shared index (OP_SHAREDINDEX), Wi-Fi announces (LanCast), STUN
 * answers and directory profiles found in Kad. A malformed frame is dropped (null or an empty
 * list), never an exception the caller does not catch, a hang or a huge allocation.
 */
class PartageFuzzTest {
    @FuzzTest(maxDuration = "5m")
    fun chatFrames(data: FuzzedDataProvider) {
        ChatCodec.decode(data.consumeRemainingAsBytes())
    }

    @FuzzTest(maxDuration = "5m")
    fun sharedIndex(data: FuzzedDataProvider) {
        val bytes = data.consumeRemainingAsBytes()
        SharedIndex.decodeAnswer(bytes)
        // Serving a request may answer only what the request allows (the limit it carries).
        val answer = SharedIndex.serve(bytes) { _, limit, _ -> List(limit.coerceIn(0, 2_000)) { SharedIndex.Entry("a".repeat(40), "x", 1, 1) } }
        if (answer != null) check(answer.size < 16 shl 20) { "réponse de ${answer.size} octets" }
    }

    @FuzzTest(maxDuration = "5m")
    fun lanAnnounces(data: FuzzedDataProvider) {
        LanCast.parse(data.consumeRemainingAsBytes())?.let { (hash, port) -> check(hash.size == 16 && port in 1..65535) }
    }

    @FuzzTest(maxDuration = "5m")
    fun stunAnswers(data: FuzzedDataProvider) {
        val tx = data.consumeBytes(12).copyOf(12)
        val p = data.consumeRemainingAsBytes()
        Stun.parse(p, p.size, tx)
    }

    @FuzzTest(maxDuration = "5m")
    fun directoryProfiles(data: FuzzedDataProvider) {
        val b = ByteBuffer.wrap(data.consumeRemainingAsBytes()).order(ByteOrder.LITTLE_ENDIAN)
        val entries = ArrayList<KadSearchEntry>()
        while (b.hasRemaining() && entries.size < 50) {
            val e = KadSearchEntry()
            try { e.get(b) } catch (_: Exception) { break }
            entries += e
        }
        Directory.parse(entries).forEach { check(it.port in 1..65535) }
    }
}
