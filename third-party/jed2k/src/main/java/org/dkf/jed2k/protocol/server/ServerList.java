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

    /** The optional IPv6 block (eMule Qt's extension): 16 address bytes and a port each. */
    public final java.util.List<Ipv6Source> ipv6 = new java.util.ArrayList<>();

    @Override
    public java.nio.ByteBuffer get(java.nio.ByteBuffer src) throws JED2KException {
        super.get(src);
        // a legacy server sends nothing after the IPv4 array, not even a zero byte
        if (src.remaining() >= 1) {
            final int n = src.get() & 0xFF;
            if (src.remaining() >= n * 18) {
                for (int i = 0; i < n; i++) {
                    final byte[] a = new byte[16];
                    src.get(a);
                    final int port = src.getShort() & 0xFFFF;
                    ipv6.add(new Ipv6Source(a, port, 0, null));
                }
            }
        }
        return src;
    }

    @Override
    public void dispatch(Dispatcher dispatcher) throws JED2KException {
        dispatcher.onServerList(this);
    }
}
