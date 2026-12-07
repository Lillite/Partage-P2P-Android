package fr.lillite.partage.core

/** A network a result or a transfer comes from. */
enum class NetworkId(val label: String) {
    BITTORRENT("BitTorrent"),
    ED2K("eD2k"),
    KAD("Kad"),
}

/**
 * Network-independent identity of a piece of content. Two results with the same
 * identity are the same file seen through different catalogues or networks.
 */
sealed interface ContentId {
    val key: String

    /** BitTorrent v1 info-hash, 40 lowercase hex characters. */
    data class BtInfoHash(val hex: String) : ContentId {
        init { require(HEX40.matches(hex)) { "Empreinte BitTorrent invalide" } }
        override val key get() = "btih:$hex"
    }

    /** eD2k MD4 root hash, 32 lowercase hex characters. */
    data class Ed2kHash(val hex: String) : ContentId {
        init { require(HEX32.matches(hex)) { "Empreinte eD2k invalide" } }
        override val key get() = "ed2k:$hex"
    }

    companion object {
        internal val HEX40 = Regex("[0-9a-f]{40}")
        internal val HEX32 = Regex("[0-9a-f]{32}")
    }
}

enum class Category { ALL, VIDEO, AUDIO, DOCUMENT, ARCHIVE, PROGRAM, IMAGE }

data class SearchQuery(
    val text: String,
    val category: Category = Category.ALL,
    val minSize: Long? = null,
    val maxSize: Long? = null,
    val extension: String? = null,
) {
    val terms: List<String> = normalize(text).split(' ').filter { it.isNotEmpty() }

    init { require(text.isNotBlank()) { "Recherche vide" } }
}

/**
 * One result. [link] is what a transfer engine accepts: a magnet, an ed2k link,
 * or an HTTP(S) URL of a .torrent file.
 */
data class SearchHit(
    val title: String,
    val size: Long,
    val link: String,
    val network: NetworkId,
    val origin: String,
    val id: ContentId? = null,
    val sources: Int = 0,
    val completeSources: Int = 0,
    val pageUrl: String? = null,
)

enum class TransferState { QUEUED, METADATA, CHECKING, DOWNLOADING, STALLED, SEEDING, PAUSED, FINISHED, ERROR }

data class TransferInfo(
    val id: String,
    val network: NetworkId,
    val name: String,
    val state: TransferState,
    val totalBytes: Long,
    val doneBytes: Long,
    val downRate: Long,
    val upRate: Long,
    val peers: Int,
    val seeds: Int,
    val etaSeconds: Long?,
    val error: String? = null,
) {
    val progress: Float get() = if (totalBytes <= 0) 0f else (doneBytes.toFloat() / totalBytes).coerceIn(0f, 1f)
}

/** Status line(s) an engine shows on the Networks screen. */
data class EngineStatus(
    val running: Boolean,
    val headline: String,
    val details: List<String> = emptyList(),
)

internal fun normalize(s: String): String =
    java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "")
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
        .trim()
