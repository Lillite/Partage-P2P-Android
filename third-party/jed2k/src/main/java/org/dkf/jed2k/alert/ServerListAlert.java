package org.dkf.jed2k.alert;

import org.dkf.jed2k.protocol.Endpoint;

import java.util.List;

/** Servers announced by a server (OP_SERVERLIST), to merge into the user's list. */
public class ServerListAlert extends ServerAlert {
    public final List<Endpoint> servers;

    public ServerListAlert(final String id, final List<Endpoint> servers) {
        super(id);
        this.servers = servers;
    }
}
