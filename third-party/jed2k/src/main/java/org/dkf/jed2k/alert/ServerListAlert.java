package org.dkf.jed2k.alert;

import org.dkf.jed2k.protocol.Endpoint;

import java.util.List;

/** Servers announced by a server (OP_SERVERLIST), to merge into the user's list. */
public class ServerListAlert extends ServerAlert {
    public final List<Endpoint> servers;

    /** IPv6 servers from the optional block of eMule Qt's extension (may be empty). */
    public final List<org.dkf.jed2k.protocol.server.Ipv6Source> serversV6;

    public ServerListAlert(final String id, final List<Endpoint> servers) {
        this(id, servers, java.util.Collections.<org.dkf.jed2k.protocol.server.Ipv6Source>emptyList());
    }

    public ServerListAlert(final String id, final List<Endpoint> servers, final List<org.dkf.jed2k.protocol.server.Ipv6Source> serversV6) {
        super(id);
        this.servers = servers;
        this.serversV6 = serversV6;
    }
}
