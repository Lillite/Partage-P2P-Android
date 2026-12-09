package fr.lillite.partage.core.chat

import fr.lillite.partage.core.Journal
import java.io.File
import java.text.Normalizer
import kotlin.math.exp
import kotlin.math.ln

/**
 * A spam filter that learns from the user (CF-12): each "spam" or "not spam" counts the words
 * of the message (a naive Bayes filter, as mail boxes use). It only judges once it has seen
 * [MIN_EACH] messages of each kind; before that it gives no opinion. Local only: nothing leaves
 * the phone.
 */
class SpamLearner(private val file: File) {
    private val spam = HashMap<String, Int>()
    private val ham = HashMap<String, Int>()
    @Volatile var spamMessages = 0
        private set
    @Volatile var hamMessages = 0
        private set

    init { load() }

    /** The user said [text] is spam ([isSpam]) or not. */
    @Synchronized fun learn(text: String, isSpam: Boolean) {
        val m = if (isSpam) spam else ham
        tokens(text).forEach { m[it] = (m[it] ?: 0) + 1 }
        if (isSpam) spamMessages++ else hamMessages++
        if (spam.size + ham.size > MAX_WORDS) prune()
        save()
    }

    /** Probability that [text] is spam, or null while the filter has not learned enough. */
    @Synchronized fun score(text: String): Double? {
        if (spamMessages < MIN_EACH || hamMessages < MIN_EACH) return null
        val words = tokens(text)
        if (words.isEmpty()) return null
        // log-odds with Laplace smoothing; the 15 most telling words decide, as Paul Graham's filter
        val prior = ln(spamMessages.toDouble() / hamMessages)
        val vocab = (spam.keys + ham.keys).size.toDouble()
        val sTotal = spam.values.sum() + vocab
        val hTotal = ham.values.sum() + vocab
        val evidence = words.map { w -> ln(((spam[w] ?: 0) + 1) / sTotal) - ln(((ham[w] ?: 0) + 1) / hTotal) }
            .sortedByDescending { kotlin.math.abs(it) }.take(15).sum()
        val logit = (prior + evidence).coerceIn(-50.0, 50.0)
        return 1 / (1 + exp(-logit))
    }

    @Synchronized fun reset() { spam.clear(); ham.clear(); spamMessages = 0; hamMessages = 0; save() }

    private fun prune() {
        listOf(spam, ham).forEach { m -> m.entries.removeIf { it.value <= 1 } }
    }

    private fun load() = runCatching {
        if (!file.isFile) return@runCatching
        file.readLines().forEachIndexed { i, l ->
            val p = l.split('\t')
            if (i == 0) { spamMessages = p.getOrNull(0)?.toIntOrNull() ?: 0; hamMessages = p.getOrNull(1)?.toIntOrNull() ?: 0; return@forEachIndexed }
            if (p.size < 3) return@forEachIndexed
            val n = p[2].toIntOrNull() ?: return@forEachIndexed
            if (p[0] == "s") spam[p[1]] = n else ham[p[1]] = n
        }
    }.onFailure { Journal.w("Messages", "Filtre appris illisible : ${it.message}") }

    private fun save() = runCatching {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(buildString {
            append(spamMessages).append('\t').append(hamMessages).append('\n')
            spam.forEach { (w, n) -> append("s\t").append(w).append('\t').append(n).append('\n') }
            ham.forEach { (w, n) -> append("h\t").append(w).append('\t').append(n).append('\n') }
        })
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    companion object {
        const val MIN_EACH = 5
        const val THRESHOLD = 0.9
        private const val MAX_WORDS = 20_000

        /** Words of a message, folded (accents, case, disguised letters) so tricks count as the word. */
        fun tokens(text: String): Set<String> {
            val t = SpamTraps.fold(text)
            val out = HashSet<String>()
            Regex("[\\p{L}\\p{N}$€]{2,30}").findAll(t).forEach { out += it.value }
            // links count by their domain
            Regex("(?:https?://|www\\.)([a-z0-9.-]+)").findAll(t).forEach { out += "lien:" + it.groupValues[1] }
            return out.take(200).toSet()
        }

        /** Lower case, without accents. */
        fun plain(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase()
    }
}
