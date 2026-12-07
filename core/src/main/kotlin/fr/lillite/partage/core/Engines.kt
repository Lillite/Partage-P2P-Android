package fr.lillite.partage.core

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** Anything that answers a title search: an eD2k server, Kad, a Torznab indexer… */
interface SearchSource {
    /** Stable identifier, also shown to the user. */
    val name: String
    val network: NetworkId

    /** Emits hits as they arrive and completes when this source has nothing more. */
    fun search(query: SearchQuery): Flow<SearchHit>
}

/** A network that downloads (and shares) files. */
interface TransferEngine {
    val network: NetworkId
    val status: StateFlow<EngineStatus>
    val transfers: StateFlow<List<TransferInfo>>

    fun start()
    fun stop()

    /** True when this engine can download [link]. */
    fun accepts(link: ParsedLink): Boolean

    /** Queues a download and returns its transfer id. */
    suspend fun add(link: ParsedLink): String

    fun pause(id: String)
    fun resume(id: String)
    fun remove(id: String, deleteFiles: Boolean)
}
