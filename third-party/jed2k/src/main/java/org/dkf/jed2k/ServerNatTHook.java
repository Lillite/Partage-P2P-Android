package org.dkf.jed2k;

import org.dkf.jed2k.protocol.Hash;

/**
 * LowID to LowID NAT traversal through the server (ed2k-server's hole punch, Lugdunum's wake-up
 * packet): the server only introduces two clients behind NAT to each other; the application
 * does the rest (keepalives, punch, transport). Every call runs on the session thread.
 */
public interface ServerNatTHook {
    /** Our client UDP port (the Kad socket), 0 when no punch can be done: then nothing is announced. */
    int clientUdpPort();

    /** OP_IDCHANGE: our ID and the server's TCP flags; [longAnswer] the 24-byte form (our 0x1000 was read). */
    void onLogin(ServerConnection sc, int clientId, int tcpFlags, boolean longAnswer);

    /** OP_SERVERIDENT tags: the session's NAT-T token (ST_NATT_TOKEN 0xAC, or null) and ST_NATT_PROOF (0xA9). */
    void onServerIdent(ServerConnection sc, byte[] token, boolean proof);

    /** A NAT-T packet from the server: 0x37 (wake-up), 0x61 (both endpoints), 0x62 (failure). */
    void onServerPacket(ServerConnection sc, byte opcode, byte[] payload);

    /** Once a second while connected (keepalives, re-sent requests). */
    void onTick(ServerConnection sc, long now);

    void onClosed(ServerConnection sc);

    /** A LowID source of [file] logged on [sc] while we are LowID there too: true if a punch was asked. */
    boolean lowToLow(ServerConnection sc, int lowId, Hash file);

    /**
     * A LowID client logged on [server], where we are not logged in ([file]: what we want from it,
     * null when it is the one that waits in our upload queue): true if that server was asked to
     * introduce us.
     */
    default boolean foreignLowId(org.dkf.jed2k.protocol.Endpoint server, int lowId, Hash file) { return false; }

    /** A LowID client of our upload queue, logged on [sc] with us LowID there too: true if a punch was asked. */
    default boolean lowToLowUpload(ServerConnection sc, int lowId) { return false; }
}
