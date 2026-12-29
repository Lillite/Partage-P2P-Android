package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.files.decodeStored
import fr.lillite.partage.core.files.writeBytesAtomically
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** One file of a torrent for the cross-seed match: its path inside the torrent and its size; null for a padding file. */
data class SeedEntry(val path: String, val size: Long)

/**
 * LF-16: matching a candidate torrent against a finished one. Every file of the candidate must find
 * a file of the finished torrent of exactly the same size and of a close name (same extension, same
 * words); each file of the finished torrent serves once. libtorrent then checks every piece before a
 * single byte is shared, so a close name that is not the same file fails without harm.
 */
object CrossSeed {
    /** Share of the words two names must have in common to be taken for the same file. */
    private const val CLOSE_WORDS = 0.5

    /**
     * Candidate file index to the finished torrent's file index, or null when a file of the candidate
     * has no partner. Padding files (null entries) are left out on both sides.
     */
    fun match(owned: List<SeedEntry?>, candidate: List<SeedEntry?>): Map<Int, Int>? {
        if (candidate.none { it != null && it.size > 0 }) return null
        val used = HashSet<Int>()
        val out = HashMap<Int, Int>()
        // the files with fewest partners first, so that a common size does not take the only partner of another
        val order = candidate.indices.filter { candidate[it] != null }.sortedBy { i -> owned.count { it?.size == candidate[i]!!.size } }
        for (i in order) {
            val c = candidate[i]!!
            val j = owned.indices
                .filter { it !in used && owned[it]?.size == c.size && close(owned[it]!!.path, c.path) }
                .maxByOrNull { score(owned[it]!!.path, c.path) } ?: return null
            used += j
            out[i] = j
        }
        return out
    }

    /** Same extension and enough words in common (or the same name once normalized). */
    fun close(a: String, b: String): Boolean {
        if (extension(a) != extension(b)) return false
        return normalized(a) == normalized(b) || score(a, b) >= CLOSE_WORDS
    }

    /** Words in common over all the words of the two names (Jaccard), 1 for the same normalized name. */
    fun score(a: String, b: String): Double {
        if (normalized(a) == normalized(b)) return 1.0
        val wa = words(a)
        val wb = words(b)
        if (wa.isEmpty() || wb.isEmpty()) return 0.0
        return (wa intersect wb).size.toDouble() / (wa union wb).size
    }

    /**
     * Sizes said by a source are those of the whole torrent, sometimes rounded (« 1.4 GB »): a
     * candidate is fetched when within 1 % of the finished torrent; the files themselves then match exactly.
     */
    fun sizeFits(size: Long, total: Long): Boolean = size > 0 && total > 0 && kotlin.math.abs(size - total) * 100 <= total

    /** The words searched for a torrent's name: its separators turned into spaces, its extension dropped. */
    fun query(name: String): String = searchStem(name).split(SEPARATORS).filter { it.isNotBlank() }.joinToString(" ")

    private val SEPARATORS = Regex("[^\\p{L}\\p{N}]+")

    private fun base(path: String) = path.substringAfterLast('/').substringAfterLast('\\')
    private fun extension(path: String) = base(path).substringAfterLast('.', "").lowercase().takeIf { it.length in 1..5 }.orEmpty()

    /**
     * The name searched for: a year or a part number at the end (« Film.2024 », « .001 ») is not a
     * file type and stays. Files are still matched by their full extension ([close]: two parts of
     * one archive never pair).
     */
    private fun searchStem(name: String): String {
        val b = base(name)
        val ext = extension(name).takeIf { e -> e.any(Char::isLetter) }.orEmpty()
        return if (ext.isEmpty()) b else b.dropLast(ext.length + 1)
    }

    private fun stem(path: String): String {
        val b = base(path)
        val ext = extension(path)
        return if (ext.isEmpty()) b else b.dropLast(ext.length + 1)
    }
    private fun normalized(path: String) = stem(path).lowercase().replace(SEPARATORS, "")
    private fun words(path: String) = stem(path).lowercase().split(SEPARATORS).filter { it.isNotBlank() }.toSet()
}

/** What became of a candidate. */
enum class CrossSeedState { PROPOSED, ADDED, INCOMPLETE, IGNORED }

/** A torrent found with the same files as [ownedId]: kept in the list until added or ignored. */
@Serializable
data class CrossSeedProposal(
    /** Info hash of the candidate (v1, or the truncated v2 hash). */
    val id: String,
    val ownedId: String,
    val name: String,
    /** Search source it came from. */
    val origin: String,
    val size: Long,
    val state: CrossSeedState = CrossSeedState.PROPOSED,
    val at: Long = 0,
)

@Serializable
private data class CrossSeedSaved(val searched: Map<String, Long> = emptyMap(), val proposals: List<CrossSeedProposal> = emptyList())

/**
 * LF-16: the finished torrents already searched, and the candidates found, with their .torrent kept
 * next to the list (« cross-seed/ ») so that a proposal is added later without asking the source again.
 */
class CrossSeedStore(private val dir: File, private val clock: () -> Long = System::currentTimeMillis) {
    private val file = File(dir, "cross-seed.json")
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val lock = Any()
    private val state = MutableStateFlow(load())
    private val flow = MutableStateFlow(state.value.proposals)
    val proposals: StateFlow<List<CrossSeedProposal>> = flow.asStateFlow()

    /** When [ownedId] was last searched (epoch ms), 0 never. */
    fun searchedAt(ownedId: String): Long = state.value.searched[ownedId] ?: 0L

    fun searched(ownedId: String) = synchronized(lock) { save(state.value.copy(searched = state.value.searched + (ownedId to clock()))) }

    /** A candidate already known (any state): it is not fetched again. */
    fun known(id: String): Boolean = state.value.proposals.any { it.id == id }

    fun put(p: CrossSeedProposal, torrent: ByteArray?) = synchronized(lock) {
        torrent?.let { torrentFile(p.id).apply { parentFile?.mkdirs() }.writeBytesAtomically(it) }
        save(state.value.copy(proposals = state.value.proposals.filterNot { it.id == p.id } + p.copy(at = clock())))
    }

    /** A proposal added, found incomplete or ignored: its kept .torrent goes. */
    fun state(id: String, to: CrossSeedState) = synchronized(lock) {
        if (to != CrossSeedState.PROPOSED) torrentFile(id).delete()
        save(state.value.copy(proposals = state.value.proposals.map { if (it.id == id) it.copy(state = to, at = clock()) else it }))
    }

    fun torrent(id: String): ByteArray? = torrentFile(id).takeIf { it.isFile }?.readBytes()

    private fun torrentFile(id: String) = File(dir, "cross-seed/" + id.filter { it.isLetterOrDigit() } + ".torrent")

    private fun load(): CrossSeedSaved = runCatching {
        if (file.isFile) json.decodeStored(CrossSeedSaved.serializer(), file.readText(), file) else null
    }.getOrNull() ?: CrossSeedSaved()

    private fun save(v: CrossSeedSaved) {
        state.value = v
        flow.value = v.proposals
        runCatching { file.apply { parentFile?.mkdirs() }.writeBytesAtomically(json.encodeToString(v).toByteArray()) }
    }
}
