package fr.lillite.partage.ed2k

import org.dkf.jed2k.kad.KadTuning

/**
 * RS-1 to RS-7, RS-34: what the eMule searches do to reach more files (the official client's own
 * rules, nothing past them). On by default only what the bench (MesuresRechercheEmuleTest, 23 Dec.
 * 2026, run 51288587006, 20 legal searches, 2 rounds) showed bringing at least 10 % more distinct
 * files: RS-1 (+58 %, files only the secondary servers had) and RS-4 (Kad found 0 to 30 files
 * before, about 5 600 with it: the direct step no longer waits on far nodes past the 40 s). The
 * others stay coded and switchable, off until a bench shows their 10 %: RS-6 +9 %, RS-2 +0.5 %,
 * RS-5 and RS-7 under 0.1 %, RS-3 and RS-34 not apart from the rest.
 */
data class SearchTuning(
    /** RS-1: the server search goes to every logged-in server (primary and secondary), each with its « Plus » pages. */
    val allServers: Boolean = true,
    /** RS-2: Kad looks up every word of the query (3 at most), not only the longest one. */
    val everyKeyword: Boolean = false,
    /** RS-3: KADEMLIA_FIND_VALUE_MORE when the 2 closest nodes are dead. */
    val findValueMore: Boolean = false,
    /** RS-4: the direct step of a Kad search within eMule's SEARCHTOLERANCE. */
    val directTolerance: Boolean = true,
    /** RS-5: a Kad search listens while answers still come (60 s at most) and keeps what came on time out. */
    val adaptiveWait: Boolean = false,
    /** RS-6: a Kad word is also looked up in its other spelling (accents or none), one variant per word. */
    val accentVariants: Boolean = false,
    /** RS-7: one more UDP send, 8 s later, to the servers that did not answer the global search. */
    val udpResend: Boolean = false,
    /** RS-34: a close Kad node that stayed mute is asked once more. */
    val retryMute: Boolean = false,
) {
    /** The switches of the Kad lookups themselves (jed2k), set before each search. */
    fun applyToKad() {
        KadTuning.findValueMore = findValueMore
        KadTuning.directTolerance = directTolerance
        KadTuning.retryMute = retryMute
    }

    companion object {
        /** The searches of before lot 3 (bench variant A). */
        val BEFORE = SearchTuning(false, false, false, false, false, false, false, false)

        /** Every addition of lot 3 on (bench variant B, and to try one again). */
        val ALL = SearchTuning(true, true, true, true, true, true, true, true)

        /** RS-2: Kad words looked up for one query, at most (each is one search on other nodes). */
        const val MAX_KAD_WORDS = 3

        /** RS-2, RS-6: Kad lookups for one page at most, words and spellings together (eMule makes 1). */
        const val MAX_KAD_PLANS = 4

        /**
         * RS-2: the words Kad looks up for [required] (the words every result holds), longest
         * first, [MAX_KAD_WORDS] at most; the longest alone when [every] is off, as before.
         */
        fun kadWords(required: String, every: Boolean): List<String> {
            val words = KadPublisher.words(required).sortedByDescending { it.toByteArray(Charsets.UTF_8).size }
            return if (every) words.take(MAX_KAD_WORDS) else words.take(1)
        }

        /**
         * RS-6: the other spelling of [word] Kad hashes apart (Kad keys are the lower-case UTF-8
         * word): without its accents when it has some, else the accented spelling [accented] knows
         * (from the names already seen), null when there is none or it is under 3 bytes.
         */
        fun accentVariant(word: String, accented: (String) -> String?): String? {
            val plain = java.text.Normalizer.normalize(word, java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
            val other = if (plain != word) plain else accented(word)
            return other?.lowercase()?.takeIf { it != word && it.toByteArray(Charsets.UTF_8).size >= 3 }
        }
    }
}

/**
 * RS-1, RS-2, RS-6, RS-7: files each addition brought that the search of before would not have
 * found (counted once per search), for the bench and the diagnostic.
 */
class SearchGains {
    /** RS-1: files only the secondary servers answered. */
    val secondaryServers = java.util.concurrent.atomic.AtomicLong()

    /** RS-2: files found only by the other words of the query. */
    val otherWords = java.util.concurrent.atomic.AtomicLong()

    /** RS-6: files found only by the other spelling of a word. */
    val otherSpellings = java.util.concurrent.atomic.AtomicLong()

    /** RS-5: files kept from Kad searches that ran out of time. */
    val lateAnswers = java.util.concurrent.atomic.AtomicLong()

    /** RS-7: servers that answered only the second UDP send. */
    val udpSecondSend = java.util.concurrent.atomic.AtomicLong()
}

/** RS-5: how long a Kad search that did not end in time is listened to on. */
object KadWait {
    /** Listened to up to this in all, from the search's start. */
    const val MAX_MS = 60_000L

    /** No answer for this long: the search is over. */
    const val QUIET_MS = 10_000L
    private const val STEP_MS = 1_000L

    /**
     * Waits for [done] while answers still come (the last one [lastAt] within [QUIET_MS]), never
     * past [MAX_MS] after [started]; null when it did not end: the caller keeps what came.
     */
    suspend fun <T> listenOn(done: kotlinx.coroutines.Deferred<T>, started: Long, lastAt: () -> Long, clock: () -> Long = System::currentTimeMillis): T? {
        while (clock() - started < MAX_MS && clock() - lastAt() < QUIET_MS) {
            kotlinx.coroutines.withTimeoutOrNull(STEP_MS) { done.await() }?.let { return it }
        }
        return null
    }
}
