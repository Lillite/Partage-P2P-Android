package fr.lillite.partage.ed2k

import org.dkf.jed2k.PeerConnection

/** Files shared with some people only: who may get them (ED-94). Everything is open until the engine sets it. */
class UploadGate(
    /** May the client of this connection get this file (MD4 hex)? Null: its identity is still being checked. */
    val access: (PeerConnection, String) -> Boolean? = { _, _ -> true },
    /** The same for a user hash alone (waiting clients): never enough to send a restricted file. */
    val byUser: (String, String) -> Boolean = { _, _ -> true },
    val restricted: (String) -> Boolean = { false },
    /** Runs the request again once the identity check of the connection has ended. */
    val later: (PeerConnection, () -> Unit) -> Unit = { _, again -> again() },
) {
    /** [answer] when the client may get [md4]; [again] later while its identity is being checked; false when it may not. */
    inline fun check(c: PeerConnection, md4: String, noinline again: () -> Unit, answer: () -> Boolean): Boolean = when (access(c, md4)) {
        true -> answer()

        null -> {
            later(c, again)
            true
        }

        false -> false
    }

    /** A UDP question names a client by its address only: a restricted file must be the one it already waits for. */
    fun byUdp(user: String?, waitsFor: String?, md4: String): Boolean =
        !restricted(md4) || (user != null && waitsFor == md4 && byUser(user, md4))
}
