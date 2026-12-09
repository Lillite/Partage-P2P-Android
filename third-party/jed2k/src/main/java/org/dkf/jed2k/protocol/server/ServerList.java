package org.dkf.jed2k.protocol.server;

import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.protocol.*;

import java.nio.ByteBuffer;

import static org.dkf.jed2k.protocol.Unsigned.uint8;

public class ServerList extends Container<UInt8, Endpoint> implements Dispatchable {

    public ServerList() {
        super(uint8(), Endpoint.class);
    }

    // OP_SERVERLIST: a one-byte count, then IP (network order) and port of each server.
    // The generic Container reading is used; it used to be skipped, so the list was lost.

    @Override
    public void dispatch(Dispatcher dispatcher) throws JED2KException {
        dispatcher.onServerList(this);
    }
}
