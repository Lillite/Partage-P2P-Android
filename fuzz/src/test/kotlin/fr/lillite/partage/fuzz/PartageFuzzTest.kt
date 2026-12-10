package fr.lillite.partage.fuzz

import com.code_intelligence.jazzer.api.FuzzedDataProvider
import com.code_intelligence.jazzer.junit.FuzzTest
import fr.lillite.partage.core.SharedIndex
import fr.lillite.partage.core.chat.ChatCodec

/**
 * Partage P2P's own frames, read from other Partage clients or from anyone on the network:
 * chat (OP_PPCHAT) and the shared index (OP_SHAREDINDEX). The frames read in net-ed2k (an
 * Android library) are fuzzed by its FuzzTest. A malformed frame is dropped (null or an empty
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
}
