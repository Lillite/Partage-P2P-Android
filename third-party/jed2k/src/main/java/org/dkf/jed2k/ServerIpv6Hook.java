package org.dkf.jed2k;

import org.dkf.jed2k.protocol.Hash;
import org.dkf.jed2k.protocol.server.Ipv6Source;

import java.util.List;

/**
 * eMule Qt's IPv6 extension on the server link (docs/protocol/ipv6-spec.md §4): our IPv6 in the
 * login, IPv6 sources inside the source lists, the server's verdict on our address and the IPv6
 * callback (0x64 / 0x65 / 0x26). jed2k only speaks IPv4: the application dials IPv6 itself and
 * hands the connection over. Every call runs on the session thread.
 */
public interface ServerIpv6Hook {
    /** Our public IPv6 (16 bytes) for the login tag CT_MOD_IP_V6, or null: nothing announced. */
    byte[] loginAddress();

    /** IPv6 sources of [file] from [sc]'s source lists. */
    void onSources(ServerConnection sc, Hash file, List<Ipv6Source> sources);

    /**
     * OP_SERVERIDENT: ST_IPV6_STATUS and ST_IPV6_CALLBACK (-1 when absent), the server's own IPv6
     * (CT_MOD_SVR_IP_V6, or null) and our IPv6 as the server saw it (CT_MOD_YOUR_IP, or null).
     */
    void onIdent(ServerConnection sc, int status, int callback, byte[] serverIpv6, byte[] yourIpv6);

    /** OP_CALLBACKREQUESTED_IPV6 (0x26): a requester waits for our connection on its IPv6. */
    void onCallback(ServerConnection sc, Ipv6Source requester);

    /** OP_CALLBACK_FAIL with a target (5 bytes): [target] is 0 for the empty form. */
    void onCallbackFailed(ServerConnection sc, int target, int reason);

    /** A LowID source on [sc] while we are LowID too: true if an IPv6 callback (0x64) was asked. */
    boolean lowToLow(ServerConnection sc, int lowId, Hash file);

    /** Once a second while connected. */
    void onTick(ServerConnection sc, long now);

    void onClosed(ServerConnection sc);
}
