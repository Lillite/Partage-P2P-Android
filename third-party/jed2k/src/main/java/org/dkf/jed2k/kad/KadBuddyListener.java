package org.dkf.jed2k.kad;

import org.dkf.jed2k.protocol.kad.Kad2FindBuddyReq;
import org.dkf.jed2k.protocol.kad.Kad2FindBuddyRes;
import org.dkf.jed2k.protocol.kad.KadCallbackReq;

import java.net.InetSocketAddress;

/**
 * Buddy and callback packets, handled by the application (they involve TCP connections).
 * Called on the Kad thread: hand the work over to the session thread.
 */
public interface KadBuddyListener {
    /**
     * A firewalled client asks us to be its buddy. Return true to accept: we answer in
     * [answerInMs] (0 = now; later when it asked us for a firewall check moments ago).
     */
    boolean onFindBuddyRequest(Kad2FindBuddyReq req, InetSocketAddress from, long answerInMs);

    /** A node accepted to be our buddy: connect to it over TCP. */
    void onFindBuddyResponse(Kad2FindBuddyRes res, InetSocketAddress from);

    /** A downloader wants our firewalled buddy: pass it on over TCP (OP_CALLBACK). */
    void onCallbackRequest(KadCallbackReq req, InetSocketAddress from);

    /** An eMule client UDP packet (protocol 0xC5) that reached the Kad port. */
    default void onClientUdp(byte opcode, byte[] payload, InetSocketAddress from) {}
}
