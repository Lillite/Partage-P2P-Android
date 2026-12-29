package fr.lillite.partage.bittorrent.social

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.decodeStored
import fr.lillite.partage.core.files.writeTextAtomically
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/** A review written on this phone: its record, put again in the DHTs before they forget it. */
@Serializable
data class MyReview(val torrentKey: String, val torrentId: String, val record: String, val publishedAt: Long = 0, val problem: String = "")

/** A member whose list of torrents is followed (LF-14): their directory key and the name given. */
@Serializable
data class TorrentFriend(
    val publicKey: String,
    val name: String,
    /** The review key the member gives on their list's first page (« a »), read with it; empty until then. */
    val reviewKey: String = "",
)

private val JSON = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/** A list kept in one JSON file, written whole on each change. */
open class JsonList<T>(private val file: File, item: KSerializer<T>) {
    private val serializer = ListSerializer(item)
    private val lock = Any()
    private val state = MutableStateFlow(runCatching { if (file.isFile) JSON.decodeStored(serializer, file.readText(), file) else null }.getOrNull().orEmpty())
    val list: StateFlow<List<T>> = state.asStateFlow()

    fun update(f: (List<T>) -> List<T>) = synchronized(lock) {
        val v = f(state.value)
        state.value = v
        runCatching { file.writeTextAtomically(JSON.encodeToString(serializer, v)) }.onFailure { Journal.w("BitTorrent", "${file.name} non enregistré", it) }
    }
}

/** LF-13: the reviews this phone wrote (« avis.json »). */
class MyReviews(file: File) : JsonList<MyReview>(file, MyReview.serializer()) {
    fun of(torrentKey: String): MyReview? = list.value.firstOrNull { it.torrentKey == torrentKey }
}

/** LF-14: the members whose torrents are followed (« amis-torrents.json »). */
class TorrentFriends(file: File) : JsonList<TorrentFriend>(file, TorrentFriend.serializer()) {
    fun add(f: TorrentFriend) = update { l -> l.filterNot { it.publicKey == f.publicKey } + f }

    fun remove(publicKey: String) = update { l -> l.filterNot { it.publicKey == publicKey } }

    companion object {
        private const val PREFIX = "partagep2p:torrents:"

        /** The text a member shares so that others follow their list. */
        fun link(publicKeyHex: String) = PREFIX + publicKeyHex

        /** The public key in a shared text (the link, or the 64 hexadecimal characters alone); null otherwise. */
        fun keyOf(text: String): String? {
            val t = text.trim().removePrefix(PREFIX).lowercase()
            return t.takeIf { it.length == 64 && fr.lillite.partage.bittorrent.mutable.Bep44.unhex(it) != null }
        }
    }
}
