package fr.lillite.partage.bittorrent

/**
 * CX-56: what came in from the Internet on BitTorrent's port right now, read on demand by
 * « Tester mes ports maintenant ». A connection we opened, a hole we punched (the peer did not
 * reach our port by itself), I2P and WebTorrent say nothing of the port.
 */
data class BtInbound(
    /** A peer is connected to us over TCP and opened the connection itself. */
    val tcp: Boolean,
    /** Same over µTP: our UDP port is reached. */
    val utp: Boolean,
    /** Queries DHT nodes sent us since the session started (get_peers, announce_peer): probable only. */
    val dhtQueries: Long,
) {
    companion object {
        /** peer_info::local_connection (libtorrent 2.1 peer_info.hpp): we opened the connection. */
        const val LOCAL_CONNECTION = 1 shl 5

        /** One peer's flags: null when it says nothing of our port, else true for µTP, false for TCP. */
        fun incomingUtp(flags: Int): Boolean? = when {
            flags and LOCAL_CONNECTION != 0 -> null
            flags and (PeerFlags.HOLEPUNCHED or PeerFlags.I2P or PeerFlags.RTC) != 0 -> null
            else -> flags and PeerFlags.UTP != 0
        }

        /** The libtorrent counters of the queries other DHT nodes send us. */
        val DHT_QUERY_METRICS = listOf("dht.dht_get_peers_in", "dht.dht_announce_peer_in")
    }
}
