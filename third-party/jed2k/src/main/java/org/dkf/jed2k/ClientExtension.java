package org.dkf.jed2k;

/**
 * eMule client-to-client extensions handled by the application (secure identification,
 * AICH answers…). Set on Session.clientExtension; every call happens on the session thread.
 */
public interface ClientExtension {
    /** Secure identification level we announce in the Hello (eMule: 3 = v1 and v2, 0 = none). */
    default int secureIdentLevel() { return 0; }

    /** Hello exchange done (either direction), before any file request is sent. */
    default void onHelloDone(PeerConnection c) {}

    /** A packet jed2k does not parse; [payload] is the packet body after the opcode. */
    default void onPacket(PeerConnection c, byte protocol, byte opcode, byte[] payload) {}

    default void onDisconnect(PeerConnection c) {}
}
