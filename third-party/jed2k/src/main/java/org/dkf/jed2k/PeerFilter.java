package org.dkf.jed2k;

import org.dkf.jed2k.protocol.Hash;

import java.net.InetAddress;

/**
 * Who we refuse to talk to: the IP filter (ipfilter.dat) and banned clients. The
 * application plugs it in (Session.peerFilter). Calls happen on the session thread
 * and must be quick (a lookup, no I/O).
 */
public interface PeerFilter {
    /** True to refuse any traffic with this address (incoming, outgoing, sources, servers). */
    boolean blocked(InetAddress address);

    /** True to drop a client once its user hash is known (banned users). */
    default boolean bannedUser(Hash userHash, InetAddress address) { return false; }
}
